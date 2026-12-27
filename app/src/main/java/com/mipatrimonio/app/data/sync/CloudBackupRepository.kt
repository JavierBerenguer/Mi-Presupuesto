package com.mipatrimonio.app.data.sync

import com.mipatrimonio.app.data.repository.SettingsRepository
import java.util.Base64
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject

const val CLOUD_BACKUP_MAX_BYTES: Int = 2 * 1024 * 1024

internal class RemoteStorageSession(
    val userId: String,
    val execute: suspend (SyncHttpRequest) -> SyncHttpResponse,
    val backupKey: suspend () -> ByteArray? = { null },
)

internal data class CloudBackupInfo(val status: CloudBackupStatus, val encrypted: Boolean, val userId: String?)

sealed interface CloudBackupStatus {
    data class Present(val uploadedAt: String?) : CloudBackupStatus
    data object Missing : CloudBackupStatus
    data object NoSession : CloudBackupStatus
}

class CloudBackupRepository internal constructor(
    private val sessionProvider: suspend () -> RemoteStorageSession?,
) {
    constructor(
        settings: SettingsRepository,
        authFactory: (String, String) -> SyncAuthClient,
    ) : this(
        sessionProvider = {
            val config = settings.settings.first()
            if (config.syncProjectUrl.isBlank() || config.syncPublishableKey.isBlank()) {
                null
            } else {
                val client = authFactory(config.syncProjectUrl, config.syncPublishableKey)
                if (!client.hasSession()) null else RemoteStorageSession(
                    client.userId(), client::authorized, client::cloudBackupKey,
                )
            }
        },
    )

    suspend fun status(): CloudBackupStatus = info().status

    internal suspend fun info(): CloudBackupInfo {
        val session = sessionProvider() ?: return CloudBackupInfo(CloudBackupStatus.NoSession, false, null)
        val encrypted = session.backupKey()?.also { it.fill(0) } != null
        return CloudBackupInfo(list(session), encrypted, session.userId)
    }

    private suspend fun list(session: RemoteStorageSession): CloudBackupStatus {
        val response = session.execute(
            SyncHttpRequest(
                method = "POST",
                pathAndQuery = "/storage/v1/object/list/importaciones",
                body = JSONObject().put("prefix", "${session.userId}/").toString(),
            ),
        )
        checkResponse(response)
        val objects = JSONArray(response.body)
        for (index in 0 until objects.length()) {
            val item = objects.getJSONObject(index)
            if (item.optString("name") == CLOUD_BACKUP_FILE_NAME) {
                val uploadedAt = item.optString("updated_at").takeIf(String::isNotBlank)
                    ?: item.optString("created_at").takeIf(String::isNotBlank)
                return CloudBackupStatus.Present(uploadedAt)
            }
        }
        return CloudBackupStatus.Missing
    }

    suspend fun upload(bytes: ByteArray) = uploadPrepared(null) { key ->
        if (key != null) throw CloudBackupDamagedException()
        bytes
    }

    internal suspend fun uploadPrepared(userId: String?, prepare: suspend (ByteArray?) -> ByteArray) {
        val session = sessionProvider() ?: throw CloudBackupNoSessionException()
        if (userId != null && userId != session.userId) throw CloudBackupNoSessionException()
        val key = session.backupKey()
        val bytes = try {
            prepare(key)
        } finally {
            key?.fill(0)
        }
        val encoded = Base64.getEncoder().encodeToString(bytes)
        if (encoded.length > CLOUD_BACKUP_MAX_BYTES) {
            throw CloudBackupTooLargeException()
        }
        val response = session.execute(
            SyncHttpRequest(
                method = "POST",
                pathAndQuery = cloudBackupObjectPath(session.userId),
                body = encoded,
                headers = mapOf(
                    "x-upsert" to "true",
                    "Content-Type" to "text/plain",
                    "Cache-Control" to "no-cache",
                ),
            ),
        )
        checkResponse(response)
    }

    suspend fun download(): ByteArray = downloadWithKey(null) { bytes, _ -> bytes }

    internal suspend fun <T> downloadWithKey(userId: String?, read: suspend (ByteArray, ByteArray?) -> T): T {
        val session = sessionProvider() ?: throw CloudBackupNoSessionException()
        if (userId != null && userId != session.userId) throw CloudBackupNoSessionException()
        val key = session.backupKey()
        return try {
            read(download(session), key)
        } finally {
            key?.fill(0)
        }
    }

    private suspend fun download(session: RemoteStorageSession): ByteArray {
        val response = session.execute(
            SyncHttpRequest(method = "GET", pathAndQuery = cloudBackupObjectPath(session.userId)),
        )
        if (response.status == 400 || response.status == 404) throw CloudBackupMissingException()
        checkResponse(response)
        if (response.body.toByteArray(Charsets.UTF_8).size > CLOUD_BACKUP_MAX_BYTES) {
            throw CloudBackupTooLargeException()
        }
        return try {
            Base64.getDecoder().decode(response.body)
        } catch (_: IllegalArgumentException) {
            throw CloudBackupDamagedException()
        }
    }

    private fun checkResponse(response: SyncHttpResponse) {
        if (response.status == 401) throw SyncSessionExpiredException()
        if (response.status !in 200..299) throw CloudBackupStorageException(response.status)
    }
}

class CloudBackupNoSessionException : IllegalStateException("No hay una sesión de sincronización activa")
class CloudBackupMissingException : IllegalStateException("No hay ninguna copia en la nube")
class CloudBackupTooLargeException : IllegalArgumentException("La copia supera el límite de 2 MB")
class CloudBackupDamagedException : IllegalArgumentException("La copia de la nube está dañada")
class CloudBackupStorageException(val statusCode: Int) : IllegalStateException(
    "No se pudo completar la operación con la copia en la nube (código $statusCode).",
)

private const val CLOUD_BACKUP_FILE_NAME = "copia-movil.mipatrimonio.b64"

internal fun cloudBackupObjectPath(userId: String): String =
    "/storage/v1/object/importaciones/${encodePathSegment(userId)}/$CLOUD_BACKUP_FILE_NAME"
