package com.mipatrimonio.app.data.sync

import java.math.BigDecimal
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

internal class InvestmentOutboxMergeTest : PortfolioSyncTest() {
    @Test fun corregirLaCompraEstimada() = purchase()
    @Test fun corregirLaCompraEstimadaCifrada() { encrypted(); purchase() }

    private fun purchase() = runBlocking {
        profile()
        seed("productos", """{"id":"web","perfil_id":"p","nombre":"Fondo","tipo":"fondo",
            "fuente":"yahoo","codigo":"ABC","moneda":"EUR"}""")
        fun seedPurchase(note: String) = seed("movimientos", """{
            "id":"m","perfil_id":"p","producto_id":"web","fecha":"$day","tipo":"compra",
            "unidades":5,"importe":100,"origen":"notificacion",
            "extra":{"aviso":"$note","unidadesEstimadas":true,"precioEstimacion":20}
        }""")
        seedPurchase("original")
        connect()
        sync.editarMovimientoInversion("m", day, 10000, BigDecimal("5.000"), null, null, "Nota")
        assertEquals(OutboxResult.SENT, sync.processNextOutbox())
        val previous = read("movimientos", "m")
        assertEquals("Nota", previous.getString("nota"))
        assertTrue(ESTIMATED_UNITS.all(previous.getJSONObject("extra")::has))

        sync.editarMovimientoInversion("m", day, 10000, BigDecimal("6.25"), null, null, "Nota")
        var attempts = 0
        transport = SyncTransport { request ->
            if (request.method == "PATCH" && attempts++ == 0) seedPurchase("actualizado")
            server.handle(request)
        }
        assertEquals(OutboxResult.SENT, sync.processNextOutbox())
        assertEquals(2, attempts)
        val saved = read("movimientos", "m")
        assertEquals(0, saved.getString("unidades").toBigDecimal().compareTo(BigDecimal("6.25")))
        val extra = saved.getJSONObject("extra")
        assertEquals("actualizado", extra.getString("aviso"))
        assertFalse(ESTIMATED_UNITS.any(extra::has))
        assertTrue(dao.outboxFor("movimientos").isEmpty())
    }

    @Test fun conservarDatosWeb() = product()
    @Test fun conservarDatosWebCifrados() { encrypted(); product() }

    private fun product() = runBlocking {
        profile()
        fun seedProduct(value: String) = seed("productos", """{
            "id":"web","perfil_id":"p","nombre":"Fondo","tipo":"fondo","fuente":"manual",
            "moneda":"EUR","extra":{"gestora":"Anterior","web":{"campo":"$value"}}
        }""")
        seedProduct("original")
        connect()
        sync.portfolioEditor.saveProduct("web", fund.copy(gestora = null))
        seedProduct("cambio simultáneo")
        assertEquals(OutboxResult.SENT, sync.processNextOutbox())
        val saved = read("productos", "web")
        assertEquals(fund.nombre, saved.getString("nombre"))
        for (extra in listOf(saved.getJSONObject("extra"), JSONObject(requireNotNull(dao.producto("web")?.extra)))) {
            assertFalse(extra.has("gestora"))
            assertEquals("cambio simultáneo", extra.getJSONObject("web").getString("campo"))
        }
        assertTrue(dao.outboxFor("productos").isEmpty())
    }
}
