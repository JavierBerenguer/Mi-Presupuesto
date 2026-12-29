package com.mipatrimonio.app.data.sync

import java.security.MessageDigest
import java.text.Normalizer
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CloudCipherTest {
    private val vectors = JSONObject(
        requireNotNull(javaClass.getResourceAsStream("/cifrado_vectores.json")).bufferedReader().use { it.readText() },
    )
    private val key = vectors.bytes("clave")
    private val codec = CloudCipher(key)

    @Test fun ordenesSoloCifranLasColumnasReservadasYRespetanOmisiones() {
        val table = "ordenes_permanentes"
        val fields = setOf(
            "tipo", "importe", "moneda", "descripcion", "comercio", "unidades", "comision", "retencion",
            "fecha_inicio", "periodo_cantidad", "periodo_unidad", "fecha_fin", "recordatorio", "recordatorio_dias",
            "generada_hasta",
        )
        assertEquals(fields, CloudCipher.columns.getValue(table))
        val row = JSONObject().put("id", "11111111-1111-1111-1111-111111111111").put("archivada", true)
        val clear = codec.decrypt(table, row, true)
        assertTrue(clear.getBoolean("archivada"))
        for (field in fields) {
            val expected = when (field) {
                "descripcion", "comercio" -> ""
                "recordatorio" -> "NO"
                else -> JSONObject.NULL
            }
            assertEquals(field, expected, clear.get(field))
        }
    }

    @Test fun valoresCompartidosEnAmbosSentidos() {
        eachVector("valores") { vector ->
            val table = vector.getString("tabla")
            val column = vector.getString("columna")
            val expected = vector.getString("json")
            val encrypted = Base64.getDecoder().decode(vector.getString("cifrado").removePrefix("v1."))
            assertArrayEquals(vector.bytes("iv"), encrypted.copyOf(12))
            val clear = codec.decrypt(table, vector.wireRow(), true)
            assertEquals(expected, CloudCipher.json(clear.get(column)))
            val source = vector.getJSONObject("fila").put(column, CloudCipher.parseJson(expected))
            val result = codec.encrypt(table, source)
            assertTrue(result.has(column) && result.isNull(column))
            assertFalse(source.has("cifrado"))
            assertEquals(1, result.getJSONObject("cifrado").length())
            assertNotEquals(vector.getString("cifrado"), result.getJSONObject("cifrado").getString(column))
            assertEquals(expected, CloudCipher.json(CloudCipher(key).decrypt(table, result, true).get(column)))
        }
    }

    @Test fun rechazaTodosLosVectoresAlterados() {
        eachVector("fallos") { vector ->
            rejected { codec.decrypt(vector.getString("tabla"), vector.wireRow(), false) }
        }
    }

    @Test fun contrasenaNormalizadaYSobre() {
        val inner = vectors.getJSONObject("interior")
        val password = Normalizer.normalize(inner.getString("contrasena"), Normalizer.Form.NFD)
        val envelope = inner.getString("sobre")
        assertArrayEquals(key, CloudCipher.openEnvelope(password, envelope))
        rejected { CloudCipher.openEnvelope(password + "x", envelope) }
    }

    @Test fun codigoDelMovil() {
        val device = vectors.getJSONObject("dispositivo")
        assertEquals(device.getString("codigo"), CloudCipher.deviceCode(device.getString("id"), device.bytes("publica_der")))
    }

    // El rescate solo se ofrece en el ordenador. Aquí se comprueba el vector compartido.
    @Test fun rescateDelOrdenador() {
        val rescue = vectors.getJSONObject("rescate")
        val code = rescue.getString("codigo").replace("-", "").replace(" ", "").uppercase()
        fun hmac(secret: ByteArray, input: ByteArray) = Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(secret, "HmacSHA256"))
            doFinal(input)
        }
        val prk = hmac(ByteArray(32), code.toByteArray())
        val aad = "mipatrimonio|v1|rescate"
        fun derive(use: String) = hmac(prk, "$aad|$use".toByteArray() + byteArrayOf(1))
        val proof = Base64.getUrlEncoder().withoutPadding().encodeToString(derive("prueba"))
        assertEquals(rescue.getString("prueba"), proof)
        val hash = MessageDigest.getInstance("SHA-256").digest(proof.toByteArray())
        assertEquals(rescue.getString("huella"), hash.joinToString("") { "%02x".format(it) })
        val bytes = Base64.getDecoder().decode(rescue.getString("sobre").removePrefix("v1."))
        assertArrayEquals(rescue.bytes("iv"), bytes.copyOf(12))
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(derive("clave"), "AES"), GCMParameterSpec(128, bytes.copyOf(12)))
        cipher.updateAAD(aad.toByteArray())
        assertArrayEquals(key, cipher.doFinal(bytes, 12, bytes.size - 12))
    }

    @Test fun conservaNulosExplicitosYCompletaSoloLosAusentes() {
        val row = JSONObject().put("id", "A").put("moneda", JSONObject.NULL)
        val wire = codec.encrypt("productos", row).put("nombre", "Local")
        val decoded = codec.decrypt("productos", wire, false)
        assertTrue(decoded.has("moneda") && decoded.isNull("moneda"))
        assertEquals(0, decoded.getJSONObject("extra").length())
        assertEquals("Local", decoded.getString("nombre"))
        rejected { codec.decrypt("productos", wire, true) }
        rejected { codec.decrypt("productos", wire.put("moneda", "EUR"), false) }
        rejected { codec.encrypt("productos", wire) }
        assertEquals("EUR", codec.decrypt("productos", JSONObject().put("cifrado", JSONObject.NULL), true).getString("moneda"))
    }

    @Test fun laColaMantieneElFormatoAnteriorYLasFraccionesGrandes() {
        val ordinary = JSONObject().put("id", "a").put("saldo", "15.00".toBigDecimal())
            .put("nombre", "Cuenta").put("historial", org.json.JSONArray())
        assertEquals(ordinary.toString(), CloudCipher.queueJson(ordinary))
        val exact = "987654321012345678.1234567890"
        val payload = CloudCipher.queueJson(ordinary.put("saldo", exact.toBigDecimal()))
        assertEquals(exact, (CloudCipher.parseJson(payload) as JSONObject).get("saldo").toString())
    }

    @Test fun fechasEnUtcYDecimalesAnidados() {
        val nested = """[987654321012345678.1234567890,{"a":1E-10}]"""
        val row = JSONObject().put("id", "A")
            .put("saldo_fecha", "2026-02-28")
            .put("redondeo_liquidado_en", "2026-03-01T00:01:02.123456+02:00")
            .put("historial", CloudCipher.parseJson(nested))
        val wire = codec.encrypt("cuentas_app", row).put("id", "a")
        val decoded = codec.decrypt("cuentas_app", wire, true)
        assertEquals("2026-02-28T00:00:00+00:00", decoded.getString("saldo_fecha"))
        assertEquals("2026-02-28T22:01:02.123456+00:00", decoded.getString("redondeo_liquidado_en"))
        assertEquals(nested, CloudCipher.json(decoded.get("historial")))
        rejected { codec.encrypt("cuentas_app", row.put("saldo", "NaN")) }
        rejected { CloudCipher.parseJson("[Infinity]") }
    }

    private fun eachVector(name: String, check: (JSONObject) -> Unit) {
        val array = vectors.getJSONArray(name)
        assertTrue(array.length() > 0)
        repeat(array.length()) { check(array.getJSONObject(it)) }
    }

    private fun JSONObject.wireRow() = JSONObject(getJSONObject("fila").toString())
        .put("cifrado", JSONObject().put(getString("columna"), getString("cifrado")))

    private fun JSONObject.bytes(name: String) = Base64.getDecoder().decode(getString(name))

    private fun rejected(block: () -> Unit) {
        val error = runCatching(block).exceptionOrNull()
        assertTrue(error is IllegalArgumentException && error.message == null)
    }
}
