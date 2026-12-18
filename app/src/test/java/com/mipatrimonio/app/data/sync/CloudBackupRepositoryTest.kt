package com.mipatrimonio.app.data.sync

import java.util.Base64
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CloudBackupRepositoryTest {
    @Test fun `sube ruta cabeceras y Base64 exactos`() = runTest {
        var captured: SyncHttpRequest? = null
        val repository = repository(userId = "usuario con/espacio") { request ->
            captured = request
            SyncHttpResponse(200, "{}")
        }
        val original = byteArrayOf(0, 1, 0x80.toByte(), 0xFF.toByte())

        repository.upload(original)

        val request = requireNotNull(captured)
        assertEquals("POST", request.method)
        assertEquals(
            "/storage/v1/object/importaciones/usuario%20con%2Fespacio/copia-movil.mipatrimonio.b64",
            request.pathAndQuery,
        )
        assertEquals(
            mapOf("x-upsert" to "true", "Content-Type" to "text/plain", "Cache-Control" to "no-cache"),
            request.headers,
        )
        assertArrayEquals(original, Base64.getDecoder().decode(requireNotNull(request.body)))
        assertFalse(request.body.orEmpty().contains('\n'))
    }

    @Test fun `descarga conserva bytes no UTF8`() = runTest {
        val original = byteArrayOf(0, 0x80.toByte(), 0xFF.toByte(), 10)
        val repository = repository { request ->
            assertEquals("GET", request.method)
            SyncHttpResponse(200, Base64.getEncoder().encodeToString(original))
        }

        assertArrayEquals(original, repository.download())
    }

    @Test fun `descarga 400 y 404 significan que no hay copia`() = runTest {
        for (status in listOf(400, 404)) {
            val error = runCatching { repository { SyncHttpResponse(status, "") }.download() }.exceptionOrNull()
            assertTrue(error is CloudBackupMissingException)
        }
    }

    @Test fun `Base64 no valido significa copia danada`() = runTest {
        val error = runCatching { repository { SyncHttpResponse(200, "%%%") }.download() }.exceptionOrNull()

        assertTrue(error is CloudBackupDamagedException)
    }

    @Test fun `401 significa sesion caducada`() = runTest {
        val error = runCatching { repository { SyncHttpResponse(401, "") }.download() }.exceptionOrNull()

        assertTrue(error is SyncSessionExpiredException)
    }

    @Test fun `error de storage conserva solo el codigo HTTP`() = runTest {
        val error = runCatching {
            repository { SyncHttpResponse(403, "ruta e identificador sensibles") }.upload(byteArrayOf(1))
        }.exceptionOrNull() as CloudBackupStorageException

        assertEquals(403, error.statusCode)
        assertTrue(error.message.orEmpty().contains("código 403"))
        assertFalse(error.message.orEmpty().contains("sensibles"))
    }

    @Test fun `estado presente usa fecha de actualizacion`() = runTest {
        val repository = repository { request ->
            assertEquals("user-1/", JSONObject(request.body.orEmpty()).getString("prefix"))
            SyncHttpResponse(
                200,
                """[{"name":"copia-movil.mipatrimonio.b64","created_at":"antes","updated_at":"2026-12-18T10:15:00Z"}]""",
            )
        }

        assertEquals(CloudBackupStatus.Present("2026-12-18T10:15:00Z"), repository.status())
    }

    @Test fun `estado ignora carpetas de perfil y neverless`() = runTest {
        val repository = repository {
            SyncHttpResponse(200, """[{"name":"perfil-1"},{"name":"neverless.csv"}]""")
        }

        assertEquals(CloudBackupStatus.Missing, repository.status())
    }

    @Test fun `sin sesion devuelve estado sin red`() = runTest {
        val repository = CloudBackupRepository(sessionProvider = { null })

        assertEquals(CloudBackupStatus.NoSession, repository.status())
    }

    @Test fun `en el limite sube y por encima no hace peticion`() = runTest {
        var calls = 0
        val repository = repository {
            calls++
            SyncHttpResponse(200, "{}")
        }
        val atLimit = ByteArray(CLOUD_BACKUP_MAX_BYTES / 4 * 3)
        val aboveLimit = ByteArray(atLimit.size + 1)

        repository.upload(atLimit)
        val error = runCatching { repository.upload(aboveLimit) }.exceptionOrNull()

        assertEquals(1, calls)
        assertTrue(error is CloudBackupTooLargeException)
    }

    private fun repository(
        userId: String = "user-1",
        remote: suspend (SyncHttpRequest) -> SyncHttpResponse,
    ) = CloudBackupRepository(sessionProvider = { RemoteStorageSession(userId, remote) })
}
