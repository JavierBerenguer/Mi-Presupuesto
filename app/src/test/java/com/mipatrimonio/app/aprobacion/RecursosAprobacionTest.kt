package com.mipatrimonio.app.aprobacion

import com.mipatrimonio.app.data.sync.PortfolioSummaryParser
import com.mipatrimonio.app.data.sync.PortfolioSummaryResult
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RecursosAprobacionTest {
    @get:Rule
    val temporal = TemporaryFolder()

    @Test
    fun `los recursos compartidos conservan sus hashes`() {
        assertEquals(SHA_ESCENARIO, sha256(recursoBytes("aprobacion/escenario.json")))
        assertEquals(SHA_RESUMEN_WEB, sha256(recursoBytes(RUTA_RESUMEN_WEB)))
    }

    @Test
    fun `el resumen aprobado de la web se convierte al modelo real`() {
        val contenido = recursoBytes(RUTA_RESUMEN_WEB).toString(StandardCharsets.UTF_8)
        val resultado = PortfolioSummaryParser.parse(contenido)

        assertTrue(resultado is PortfolioSummaryResult.Success)
        val resumen = (resultado as PortfolioSummaryResult.Success).summary
        assertEquals("2026-12-15T00:00:00", resumen.generated)
        assertEquals("EUR", resumen.currency)
        assertEquals(99_061L, resumen.total.valueMinor)
        assertEquals(5, resumen.products.size)
        assertEquals("2026-01-01", resumen.history?.first()?.date.toString())
        assertEquals("2026-12-15", resumen.history?.last()?.date.toString())
    }

    @Test
    fun `canonicaliza claves números y valores no finitos`() {
        val valor = mapOf(
            "z" to -0.0,
            "a" to listOf(1.23456789, Double.NaN, "línea\nnueva"),
        )

        assertEquals(
            """
            {
              "a": [
                1.234568,
                null,
                "línea\nnueva"
              ],
              "z": 0
            }

            """.trimIndent() + "\n",
            Aprobar.textoJson(valor),
        )
    }

    @Test
    fun `regenera compara informa diferencias y limpia el recibido`() {
        val carpeta = temporal.newFolder("aprobados").toPath()
        val recibido = carpeta.resolve("muestra.recibido.json")
        Files.writeString(recibido, "obsoleto")

        Aprobar.verificar("muestra", mapOf("valor" to 1), carpeta, regenerar = true)
        assertTrue(Files.exists(carpeta.resolve("muestra.aprobado.json")))
        assertFalse(Files.exists(recibido))

        val error = runCatching {
            Aprobar.verificar("muestra", mapOf("valor" to 2), carpeta, regenerar = false)
        }.exceptionOrNull()
        assertTrue(error is AssertionError)
        assertTrue(error?.message.orEmpty().contains("Primera diferencia en la línea 2"))
        assertTrue(Files.exists(recibido))

        Aprobar.verificar("muestra", mapOf("valor" to 1), carpeta, regenerar = false)
        assertFalse(Files.exists(recibido))
    }

    @Test
    fun `si falta el aprobado conserva el resultado recibido`() {
        val carpeta = temporal.newFolder("sin_aprobado").toPath()

        val error = runCatching {
            Aprobar.verificar("nuevo", emptyMap<String, Any?>(), carpeta, regenerar = false)
        }.exceptionOrNull()

        assertTrue(error is AssertionError)
        assertTrue(error?.message.orEmpty().contains("Falta nuevo.aprobado.json"))
        assertTrue(Files.exists(carpeta.resolve("nuevo.recibido.json")))
    }

    private fun recursoBytes(ruta: String): ByteArray = requireNotNull(
        javaClass.classLoader?.getResourceAsStream(ruta),
    ) { "No se encontró el recurso $ruta" }.use { it.readBytes() }

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes)
        .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }

    private companion object {
        const val RUTA_RESUMEN_WEB = "aprobacion/aprobados/web_resumen_cartera.aprobado.json"
        const val SHA_ESCENARIO = "f857a04f7b91c2f1f9f06bed58a134b7dd54450fe3adfe7cc0bc332e2a65a1d2"
        const val SHA_RESUMEN_WEB = "d12a6efb86ae30a49dea000316ceea92150ebf95cb5cb56104ee7d46a5bd9bdb"
    }
}
