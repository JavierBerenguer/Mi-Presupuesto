package com.mipatrimonio.app.data.sync

import com.mipatrimonio.app.R
import java.security.SecureRandom
import java.time.OffsetDateTime
import java.util.Base64
import java.util.UUID
import org.json.JSONObject

enum class DeviceStep { REQUEST, WAIT, PASSWORD, REJECTED, EXPIRED, REVOKED, LOST, MISSING }

class DevicePrompt(val step: DeviceStep, val code: String = "", val until: Long = 0)

class CloudAccessException(val reason: Int = R.string.cloud_locked) : IllegalStateException()

private class UnexpectedEncryption : IllegalStateException()

/** Lo que necesita una petición para salir y abrir su respuesta sin retener el acceso mientras espera a la red. */
internal class CloudPass(
    val owner: String,
    val request: SyncHttpRequest,
    private val table: String,
    private val cipher: CloudCipher?,
    private val active: Boolean,
) {
    fun receive(response: SyncHttpResponse): SyncHttpResponse {
        val denied = response.status == 403 && (cipher != null || "DISPOSITIVO_NO_AUTORIZADO" in response.body)
        if (denied || (response.status == 409 && "TEXTO_EN_CLARO" in response.body)) throw UnexpectedEncryption()
        if (response.status !in 200..299) return if (cipher != null) response.copy(body = "") else response
        if (table !in CloudCipher.columns || response.body.isBlank()) return response
        if (cipher == null && "cifrado" !in response.body) return response
        return response.copy(body = transformRows(response.body) { row ->
            if (cipher != null) cipher.decrypt(table, row, active)
            else {
                if (!row.isNull("cifrado")) throw UnexpectedEncryption()
                row.apply { remove("cifrado") }
            }
        })
    }
}

internal class CloudAccess(
    private val vault: DeviceVault,
    private val now: () -> Long,
    private val execute: suspend (SyncHttpRequest) -> SyncHttpResponse,
) {
    var prompt: DevicePrompt? = null
        private set
    var cipher: CloudCipher? = null
        private set
    var active = false
        private set
    private var expires = 0L
    private var account = ""
    private var envelope: String? = null

    fun invalidate() {
        expires = 0
        cipher = null
        prompt = null
        envelope = null
    }

    fun clear() {
        invalidate()
        vault.clear()
    }

    private suspend fun rpc(name: String, data: JSONObject = JSONObject()): SyncHttpResponse {
        val response = execute(SyncHttpRequest("POST", "/rest/v1/rpc/$name", body = data.toString()))
        return when (response.status) {
            in 200..299 -> response
            401 -> throw SyncSessionExpiredException()
            429 -> throw CloudAccessException(R.string.cloud_too_many)
            403 -> throw CloudAccessException(R.string.cloud_revoked)
            else -> throw CloudAccessException(R.string.cloud_check_failed)
        }
    }

    fun verifyAccount(owner: String): JSONObject? {
        val saved = vault.record.read()?.let { JSONObject(it) } ?: return null
        if (saved.getString("owner") != owner) throw CloudAccessException(R.string.cloud_other_account)
        return saved
    }

    suspend fun check(owner: String, force: Boolean = false) {
        if (!force && owner == account && now() < expires) return
        invalidate()
        val record = verifyAccount(owner)
        account = owner
        val known = vault.seen(owner) || record != null
        val status = try {
            JSONObject(rpc("cifrado_estado").body)
        } catch (error: java.io.IOException) {
            if (known) throw error
            expires = now() + 15_000
            return
        }
        if (!status.has("estado")) throw CloudAccessException(R.string.cloud_check_failed)
        if (status.isNull("estado")) {
            if (!status.getBoolean("autorizado")) throw CloudAccessException()
            if (known) prompt = DevicePrompt(DeviceStep.MISSING)
        } else {
            vault.mark(owner)
            if (status.optInt("version") != 1 || status.getString("estado") !in setOf("activo", "cifrando")) {
                throw CloudAccessException(R.string.cloud_check_failed)
            }
            active = status.getString("estado") == "activo"
            prompt = resolve(status, record)
        }
        expires = now() + 60_000
    }

    private suspend fun resolve(status: JSONObject, record: JSONObject?): DevicePrompt? {
        val device = status.optJSONObject("dispositivo")
        val id = record?.getString("id")
        if (device == null || device.optString("id") != id) {
            if (status.getBoolean("autorizado")) return DevicePrompt(DeviceStep.LOST)
            if (record == null) return DevicePrompt(DeviceStep.REQUEST)
            try {
                rpc("dispositivo_reanudar", JSONObject().put("p_id", id).put("p_secreto", record.getString("secret")))
            } catch (e: CloudAccessException) {
                if (e.reason == R.string.cloud_revoked) {
                    return DevicePrompt(if (record.has("key")) DeviceStep.REVOKED else DeviceStep.REQUEST)
                }
                throw e
            }
            if (record.has("key")) return unlock(record)
            val refreshed = JSONObject(rpc("cifrado_estado").body)
            val bound = refreshed.getJSONObject("dispositivo")
            if (!refreshed.getBoolean("autorizado") || bound.getString("id") != id) throw CloudAccessException()
            envelope = bound.getString("sobre")
            return DevicePrompt(DeviceStep.PASSWORD)
        }
        if (record == null) return DevicePrompt(DeviceStep.LOST)
        return when (device.getString("estado")) {
            "pendiente" -> {
                val until = OffsetDateTime.parse(device.getString("caduca_en")).toInstant().toEpochMilli()
                if (until <= now()) DevicePrompt(DeviceStep.EXPIRED)
                else DevicePrompt(DeviceStep.WAIT, record.getString("code"), until)
            }
            "rechazado" -> DevicePrompt(DeviceStep.REJECTED)
            "retirado" -> DevicePrompt(DeviceStep.REVOKED)
            "autorizado" -> {
                if (!status.getBoolean("autorizado")) throw CloudAccessException()
                if (record.has("key")) unlock(record)
                else {
                    envelope = device.getString("sobre")
                    DevicePrompt(DeviceStep.PASSWORD)
                }
            }
            else -> throw CloudAccessException(R.string.cloud_check_failed)
        }
    }

    private fun unlock(record: JSONObject): DevicePrompt? {
        cipher = CloudCipher(Base64.getDecoder().decode(record.getString("key")))
        return null
    }

    suspend fun request(owner: String, name: String) {
        check(owner, force = true)
        if (prompt?.step !in setOf(DeviceStep.REQUEST, DeviceStep.REJECTED, DeviceStep.EXPIRED, DeviceStep.REVOKED)) {
            throw CloudAccessException()
        }
        invalidate()
        val id = UUID.randomUUID().toString()
        val secret = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(SecureRandom()::nextBytes))
        val der = vault.generate()
        vault.retry.clear()
        vault.record.write(JSONObject().put("owner", owner).put("id", id).put("secret", secret)
            .put("code", CloudCipher.deviceCode(id, der)).toString())
        rpc("dispositivo_pedir", JSONObject().put("p_id", id).put("p_nombre", name)
            .put("p_clave_publica", Base64.getEncoder().encodeToString(der)).put("p_secreto_huella", digestText(secret)))
        check(owner, force = true)
    }

    suspend fun open(owner: String, password: String) {
        check(owner, force = true)
        val record = verifyAccount(owner) ?: throw CloudAccessException()
        val outer = envelope ?: throw CloudAccessException()
        val inner = try { vault.unwrap(outer) } catch (_: Exception) {
            prompt = DevicePrompt(DeviceStep.LOST)
            throw CloudAccessException(R.string.cloud_lost)
        }
        val key = try { CloudCipher.openEnvelope(password, inner) } catch (_: Exception) {
            throw CloudAccessException(R.string.cloud_password_wrong)
        }
        try {
            vault.record.write(record.put("key", Base64.getEncoder().encodeToString(key)).toString())
        } finally { key.fill(0) }
        invalidate()
    }

    /** Solo tras confirmarlo el usuario: la nube por sí sola no puede devolver el móvil al envío en claro. */
    suspend fun acceptRemoval(owner: String) {
        check(owner, force = true)
        if (prompt?.step != DeviceStep.MISSING) return
        clear()
        vault.unmark(owner)
    }

    fun ensureReady() {
        if (prompt != null) throw CloudAccessException()
    }

    /** La nube está cifrada y este móvil no contaba con ello: se vuelve a comprobar antes de enviar nada más. */
    fun block(owner: String) {
        if (owner == account) invalidate()
        vault.mark(owner)
    }

    suspend fun admit(owner: String, request: SyncHttpRequest, outboxId: Long?): CloudPass {
        check(owner)
        ensureReady()
        val table = request.pathAndQuery.removePrefix("/rest/v1/").substringBefore('?')
        return CloudPass(owner, prepare(table, request, outboxId), table, cipher, active)
    }

    private fun prepare(table: String, request: SyncHttpRequest, outboxId: Long?): SyncHttpRequest {
        val codec = cipher ?: return request
        if (table !in CloudCipher.columns) return request
        val path = encryptedPath(table, request.pathAndQuery)
        val body = request.body ?: return request.copy(pathAndQuery = path)
        val queue = (outboxId != null || table in setOf("movimientos", "cuentas_app", "saldos_cuenta")) && body.trimStart().startsWith("{")
        if (!queue) return request.copy(pathAndQuery = path, body = transformRows(body) { codec.encrypt(table, it) })

        // Una cuenta puede adelantarse a un saldo o movimiento pendiente de reintento.
        val tag = digestText("$account|$outboxId|$path|$body")
        val pending = JSONObject(vault.retry.read() ?: "{}")
        val previous = pending.optJSONObject(table)
        val encrypted = if (previous != null && previous.getString("tag") == tag) {
            previous.getString("body")
        } else {
            val wire = transformRows(body) { codec.encrypt(table, it) }
            pending.put(table, JSONObject().put("tag", tag).put("body", wire))
            vault.retry.write(pending.toString())
            wire
        }
        return request.copy(pathAndQuery = path, body = encrypted)
    }

    private fun encryptedPath(table: String, path: String): String {
        if ('?' !in path) return path
        val fields = CloudCipher.columns.getValue(table)
        val query = path.substringAfter('?').split('&').joinToString("&") { part ->
            val field = java.net.URLDecoder.decode(part.substringBefore('='), "UTF-8")
            val value = part.substringAfter('=')
            if (field == "select" && value != "*") {
                val names = value.split(',').map { it.removeSuffix("::text") }
                "select=" + (names + CloudCipher.identifiers(table) + "cifrado").distinct().joinToString(",")
            } else {
                if (field.substringBefore("->") in fields ||
                    (field == "order" && value.split(',').any { it.substringBefore('.') in fields })) {
                    throw CloudAccessException(R.string.cloud_check_failed)
                }
                part
            }
        }
        return path.substringBefore('?') + "?" + query
    }
}

private fun transformRows(body: String, transform: (JSONObject) -> JSONObject): String {
    val parsed = CloudCipher.parseJson(body)
    if (parsed is JSONObject) return CloudCipher.json(transform(parsed))
    val rows = parsed as org.json.JSONArray
    for (i in 0 until rows.length()) rows.put(i, transform(rows.getJSONObject(i)))
    return CloudCipher.json(rows)
}

/** Ejecuta [block] sin que un fallo al cifrar o descifrar revele ni un dato en su mensaje. */
internal suspend fun <T> cloudErrors(blocked: suspend () -> Unit = {}, block: suspend () -> T): T = try {
    block()
} catch (e: kotlin.coroutines.cancellation.CancellationException) { throw e
} catch (e: SyncSessionExpiredException) { throw e
} catch (e: SyncConnectionException) { throw e
} catch (e: CloudAccessException) { throw e
} catch (_: UnexpectedEncryption) {
    blocked()
    throw CloudAccessException()
} catch (_: Exception) { throw CloudAccessException(R.string.cloud_check_failed) }
