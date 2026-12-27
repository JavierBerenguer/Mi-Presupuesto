package com.mipatrimonio.app.data.sync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.util.Base64

data class SyncSession(val accessToken: String, val expiresAtMillis: Long, val email: String?) {
    override fun toString() = "SyncSession(email=$email, activa=true)"
}

class SyncAuthClient(private val transport: SyncTransport, private val store: SessionStore, private val now: () -> Long = System::currentTimeMillis) {
    internal constructor(transport: SyncTransport, store: SessionStore, vault: DeviceVault, now: () -> Long = System::currentTimeMillis) :
        this(transport, store, now) {
        cloud = CloudAccess(vault, now, ::send)
    }

    private var cloud: CloudAccess? = (store as? AndroidKeystoreSessionStore)?.let { CloudAccess(it.vault, now, ::send) }
    private val gate = Mutex()
    private val mutex = Mutex()
    @Volatile private var session: SyncSession? = null

    suspend fun signIn(email: String, password: String): SyncSession = gate.withLock {
        val response = transport.execute(SyncHttpRequest("POST", "/auth/v1/token?grant_type=password", body = JSONObject().put("email", email).put("password", password).toString()))
        if (response.status == 400 || response.status == 401) throw IllegalArgumentException("Las credenciales no son correctas")
        if (response.status >= 500) throw SyncConnectionException("El proyecto está pausado o no está accesible")
        require(response.status in 200..299) { "No se pudo iniciar sesión" }
        mutex.withLock {
            cloud?.verifyAccount(owner(subject(JSONObject(response.body).getString("access_token"))))
            cloud?.invalidate()
            accept(response.body, email)
        }
    }

    private suspend fun <T> guarded(block: suspend (CloudAccess?) -> T): T = gate.withLock {
        if (cloud == null) return@withLock block(null)
        withContext(Dispatchers.IO) { cloudErrors { block(cloud) } }
    }

    internal suspend fun devicePrompt(force: Boolean = true): DevicePrompt? = guarded {
        it?.check(owner(userId()), force)
        it?.prompt
    }

    internal suspend fun requestDevice(name: String) = guarded {
        requireNotNull(it).request(owner(userId()), name)
    }

    internal suspend fun unlockDevice(password: String) = guarded {
        requireNotNull(it).open(owner(userId()), password)
    }

    internal suspend fun acceptCloudRemoval() = guarded {
        requireNotNull(it).acceptRemoval(owner(userId()))
    }

    internal suspend fun isEncrypted(): Boolean = guarded {
        it?.check(owner(userId()))
        it?.ensureReady()
        it?.cipher != null
    }

    internal suspend fun cloudBackupKey(): ByteArray? = guarded {
        it?.check(owner(userId()), force = true)
        it?.ensureReady()
        it?.cipher?.key?.copyOf()
    }

    suspend fun authorized(request: SyncHttpRequest): SyncHttpResponse = authorizedRequest(request, null)

    internal suspend fun authorizedRequest(request: SyncHttpRequest, outboxId: Long?): SyncHttpResponse {
        // Se envía fuera del cerrojo: cerrar la sesión no espera a la red.
        val pass = guarded { it?.admit(owner(userId()), request, outboxId) } ?: return send(request)
        val response = send(pass.request, pass.owner)
        return withContext(Dispatchers.IO) {
            cloudErrors(blocked = { guarded { it?.block(pass.owner) } }) { pass.receive(response) }
        }
    }

    private suspend fun send(request: SyncHttpRequest): SyncHttpResponse = send(request, null)

    /** Con [account], la petición solo sale con la sesión de la cuenta para la que se preparó. */
    private suspend fun send(request: SyncHttpRequest, account: String?): SyncHttpResponse {
        fun checked(token: String) = token.also {
            if (account != null && owner(subject(it)) != account) throw SyncSessionExpiredException()
        }
        var current = checked(accessToken())
        var response = transport.execute(request.copy(accessToken = current))
        if (response.status == 401) {
            current = checked(refresh(force = true).accessToken)
            response = transport.execute(request.copy(accessToken = current))
        }
        if (response.status == 401) throw SyncSessionExpiredException()
        return response
    }

    suspend fun userId(): String = subject(accessToken())

    private fun owner(user: String): String =
        (transport as? SupabaseHttpTransport)?.let { "${it.projectHost}/$user" } ?: user

    private fun subject(token: String): String {
        return runCatching {
            val payload = token.split('.').getOrNull(1) ?: error("JWT incompleto")
            val padded = payload.padEnd((payload.length + 3) / 4 * 4, '=')
            JSONObject(String(Base64.getUrlDecoder().decode(padded), Charsets.UTF_8))
                .getString("sub")
                .takeIf(String::isNotBlank)
                ?: error("sub vacío")
        }.getOrElse { throw SyncSessionExpiredException() }
    }

    suspend fun hasSession(): Boolean = session != null || store.readRefreshToken() != null
    suspend fun signOut() = gate.withLock {
        mutex.withLock {
            session = null
            store.clear()
            cloud?.clear()
            Unit
        }
    }

    private suspend fun accessToken(): String {
        val value = session
        return if (value != null && value.expiresAtMillis > now() + 30_000) value.accessToken else refresh().accessToken
    }

    private suspend fun refresh(force: Boolean = false): SyncSession = mutex.withLock {
        val existing = session
        if (!force && existing != null && existing.expiresAtMillis > now() + 30_000) return existing
        val refresh = store.readRefreshToken() ?: throw SyncSessionExpiredException()
        val response = transport.execute(SyncHttpRequest("POST", "/auth/v1/token?grant_type=refresh_token", body = JSONObject().put("refresh_token", refresh).toString()))
        if (response.status !in 200..299) { session = null; store.clear(); throw SyncSessionExpiredException() }
        accept(response.body, existing?.email)
    }

    private suspend fun accept(body: String, fallbackEmail: String?): SyncSession {
        val json = JSONObject(body)
        val access = json.getString("access_token")
        store.writeRefreshToken(json.getString("refresh_token"))
        return SyncSession(access, now() + json.optLong("expires_in", 3600) * 1000, json.optJSONObject("user")?.optString("email") ?: fallbackEmail).also { session = it }
    }
}
