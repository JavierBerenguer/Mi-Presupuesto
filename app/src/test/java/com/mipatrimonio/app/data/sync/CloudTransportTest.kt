package com.mipatrimonio.app.data.sync

import java.util.Base64
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class CloudTransportTest {
    private val server = FakeSupabase()
    private val vault = FakeVault()
    private val key = ByteArray(32) { it.toByte() }
    private val read = SyncHttpRequest("GET", "/rest/v1/cuentas_app?select=nombre,saldo::text")
    private val write = SyncHttpRequest("POST", "/rest/v1/cuentas_app?on_conflict=id",
        body = """{"id":"a","nombre":"Cuenta privada","saldo":987654321012345678.1234567890}""")

    private fun connected(storage: FakeVault = vault): SyncAuthClient {
        server.encryption = "activo"
        server.device = JSONObject("""{"id":"m","estado":"autorizado"}""")
        storage.record.write(JSONObject().put("owner", server.userId).put("id", "m")
            .put("key", Base64.getEncoder().encodeToString(key)).toString())
        return server.client(storage)
    }

    @Test fun noReutilizaLaClaveNiLaColaEnOtraCuenta() = runTest {
        val client = connected()
        client.authorized(write)
        val other = FakeSupabase(userId = "other").client(vault)
        val error = runCatching { other.signIn("other@example.org", "test") }.exceptionOrNull()
        assertTrue(error is CloudAccessException)
        assertNotNull(vault.retry.read())
        client.signOut()
        assertNull(vault.retry.read())
        other.signIn("other@example.org", "test")
        assertFalse(other.isEncrypted())
    }

    @Test fun sinCifradoConservaPeticionInclusoSinRespuestaDeEstado() = runTest {
        server.stateUnavailable = true
        val client = server.client(vault)
        assertEquals(201, client.authorized(write).status)
        assertEquals(write.body, server.writes.single().body)
        repeat(3) { assertEquals(200, client.authorized(read).status) }
        assertEquals(1, server.stateChecks)
        val saved = server.rows("cuentas_app").getValue("a")
        assertTrue(saved.has("cifrado") && saved.isNull("cifrado"))
    }

    @Test fun reintentoTrasReinicioConservaCuerpoYActualizacionParcialConservaSaldo() = runTest {
        val client = connected()
        server.disconnectAfterWrite = true
        assertTrue(runCatching { client.authorized(write) }.exceptionOrNull() is SyncConnectionException)
        client.authorized(SyncHttpRequest("POST", "/rest/v1/saldos_cuenta", body = """{"id":"s","saldo":55}"""))
        val restarted = server.client(vault)
        assertEquals(201, restarted.authorized(write).status)
        assertEquals(server.writes.first().body, server.writes.last().body)
        assertFalse(requireNotNull(server.writes.first().body).contains("Cuenta privada"))
        restarted.authorized(write.copy(body = """{"id":"a","nombre":"Cambio"}"""))
        val saved = server.rows("cuentas_app").getValue("a")
        assertTrue(saved.isNull("saldo") && saved.isNull("nombre"))
        assertEquals(2, saved.getJSONObject("cifrado").length())
        val other = connected(FakeVault())
        val restored = (CloudCipher.parseJson(other.authorized(read).body) as JSONArray).getJSONObject(0)
        assertEquals("Cambio", restored.getString("nombre"))
        assertEquals("987654321012345678.1234567890", restored.get("saldo").toString())
        assertEquals(409, server.handle(write).status)
        server.encryption = "cifrando"
        server.handle(write.copy(body = """{"id":"a","nombre":"Visible"}"""))
        val partial = server.rows("cuentas_app").getValue("a").getJSONObject("cifrado")
        assertTrue(partial.has("saldo") && !partial.has("nombre"))
        server.handle(write.copy(body = """{"id":"a","cifrado":null}"""))
        assertTrue(server.rows("cuentas_app").getValue("a").isNull("cifrado"))
    }

    @Test fun libroMovimientosPreciosYSaldosViajanCifrados() = runTest {
        val client = connected()
        val bodies = mapOf(
            "apuntes" to """[{"id":"a","descripcion":"Privado","importe":10}]""",
            "saldos_cuenta" to """{"id":"s","saldo":79.42}""",
            "movimientos" to """{"id":"m","tipo":"compra","extra":{"neverlessId":"Privado"}}""",
            "productos" to """{"id":"p","codigo":"Privado","moneda":"EUR"}""",
            "precios" to """[{"producto_id":"p","fecha":"2026-10-25","precio":79.42,"fuente":"Privado"}]""",
            "proveedores_datos" to """[{"proveedor":"yahoo","clave":"Privado"}]""",
        )
        for ((table, body) in bodies) {
            val path = "/rest/v1/$table"
            assertEquals(201, client.authorized(SyncHttpRequest("POST", path, body = body)).status)
            val saved = server.rows(table).values.single()
            val original = if (body.startsWith("[")) JSONArray(body).getJSONObject(0) else JSONObject(body)
            val restored = JSONArray(client.authorized(SyncHttpRequest("GET", "$path?select=*")).body).getJSONObject(0)
            for (field in CloudCipher.columns.getValue(table).filter(original::has)) {
                assertTrue(saved.has(field) && saved.isNull(field))
                assertTrue(saved.getJSONObject("cifrado").getString(field).startsWith("v1."))
                assertEquals(original.get(field).toString(), restored.get(field).toString())
            }
        }
        assertEquals(1, server.stateChecks)
    }

    @Test fun estadoDesaparecidoSesionCaducadaYRetiradaBloqueanSinEscribir() = runTest {
        val client = connected()
        assertArrayEquals(key, client.cloudBackupKey())
        server.authorized = false
        assertEquals(403, server.handle(read).status)
        assertTrue(runCatching { client.authorized(read) }.exceptionOrNull() is CloudAccessException)
        server.device?.put("estado", "retirado")
        assertEquals(DeviceStep.REVOKED, client.devicePrompt()?.step)
        server.encryption = null
        assertEquals(DeviceStep.MISSING, client.devicePrompt()?.step)
        assertTrue(runCatching { client.authorized(write) }.exceptionOrNull() is CloudAccessException)
        assertTrue(server.writes.isEmpty())
        server.sessionExpired = true
        assertTrue(runCatching { server.client(vault).authorized(write) }.exceptionOrNull() is SyncSessionExpiredException)
        assertNotNull(vault.record.read())
        client.signOut()
        assertNull(vault.record.read())
    }

    @Test fun cerrarSesionNoEsperaALaPeticionEnCurso() = runTest {
        connected()
        lateinit var client: SyncAuthClient
        var closing = false
        client = server.client(vault, SyncTransport { request ->
            if (closing && request.pathAndQuery.startsWith("/rest/v1/cuentas_app")) client.signOut()
            server.handle(request)
        })
        client.authorized(write)
        closing = true
        assertEquals(200, client.authorized(read).status)
        assertNull(vault.record.read())
    }

    @Test fun soloElUsuarioPuedeDevolverElMovilAlEnvioSinCifrar() = runTest {
        val client = connected()
        assertTrue(client.isEncrypted())
        client.acceptCloudRemoval()
        assertNotNull(vault.record.read())
        server.encryption = null
        server.device = null
        assertEquals(DeviceStep.MISSING, client.devicePrompt()?.step)
        client.acceptCloudRemoval()
        assertNull(client.devicePrompt())
        assertEquals(201, client.authorized(write).status)
        assertEquals(write.body, server.writes.single().body)
    }

    @Test fun peticionYContrasenaSonNecesariasParaObtenerLaClave() = runTest {
        val vectors = JSONObject(requireNotNull(CloudTransportTest::class.java.getResourceAsStream("/cifrado_vectores.json"))
            .bufferedReader().use { it.readText() })
        val inner = vectors.getJSONObject("interior")
        server.encryption = "activo"
        server.authorized = false
        val client = server.client(vault)
        assertEquals(DeviceStep.REQUEST, client.devicePrompt()?.step)
        client.requestDevice("Móvil")
        val pending = requireNotNull(client.devicePrompt())
        assertEquals(DeviceStep.WAIT, pending.step)
        assertEquals(12, pending.code.length)
        val record = JSONObject(requireNotNull(vault.record.read()))
        assertEquals(digestText(record.getString("secret")), server.deviceDigest)
        assertTrue(runCatching { client.authorized(write) }.exceptionOrNull() is CloudAccessException)
        val device = requireNotNull(server.device)
        device.put("caduca_en", "1970-01-01T00:00:00Z")
        assertEquals(DeviceStep.EXPIRED, client.devicePrompt()?.step)
        device.put("estado", "rechazado")
        assertEquals(DeviceStep.REJECTED, client.devicePrompt()?.step)
        device.put("estado", "autorizado").put("sobre", inner.getString("sobre"))
        server.authorized = true
        assertEquals(DeviceStep.PASSWORD, client.devicePrompt()?.step)
        assertTrue(runCatching { client.unlockDevice("Contraseña incorrecta") }.exceptionOrNull() is CloudAccessException)
        assertTrue(runCatching { client.cloudBackupKey() }.exceptionOrNull() is CloudAccessException)
        client.unlockDevice(inner.getString("contrasena"))
        server.device = null
        server.authorized = false
        assertArrayEquals(Base64.getDecoder().decode(vectors.getString("clave")), client.cloudBackupKey())
        assertTrue(server.authorized)
        vault.record.clear()
        assertEquals(DeviceStep.LOST, client.devicePrompt()?.step)
    }
}
