package com.mipatrimonio.app.data.sync

import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

internal class MonthlyReturnRulesTest : PortfolioSyncTest() {
    private val editor get() = sync.portfolioEditor
    private val pe = LocalProduct("Capital privado", "private_equity")
    private fun date(value: String) = LocalDate.parse("2025-$value")

    @Test fun cierresConComprasIntermediasYMenosTipografico() = runBlocking {
        val id = editor.saveProduct(product = pe)
        sync.crearCompra(id, date("04-10"), 10000, BigDecimal.ONE)
        sync.crearCompra(id, date("06-15"), 10000, BigDecimal.ONE)
        editor.saveReturn(id, "2025-05", "2,5 %", "102.50 €")
        editor.saveReturn(id, "2025-04", "1", "")
        editor.saveReturn(id, "2025-06", "−1", "")
        val before = editor.valuations.first()
        assertEquals(mapOf("2025-04-30" to 10000L, "2025-05-31" to 10250L, "2025-06-30" to 20295L),
            before.associate { it.fecha to it.valorMinor })
        assertEquals(BigDecimal("-1"), requireNotNull(dao.producto(id)).monthlyReturns()[YearMonth.of(2025, 6)])
        editor.saveReturn(id, "2025-06", "1", "210")
        val error = runCatching { editor.saveReturn(id, "2025-07", "1", "") }.exceptionOrNull()
        assertTrue(error?.message.orEmpty().contains("junio de 2025 no cuadra"))
        editor.deleteReturn(id, "2025-06")
        assertEquals(before.filterNot { it.fecha == "2025-06-30" }.toSet(), editor.valuations.first().toSet())
        assertEquals(setOf(YearMonth.of(2025, 4), YearMonth.of(2025, 5)), requireNotNull(dao.producto(id)).monthlyReturns().keys)
    }

    @Test fun noviembreRedondeaElDecimalExactoDeApollo() = runBlocking {
        val id = editor.saveProduct(product = pe)
        sync.crearCompra(id, date("05-01"), 10000, BigDecimal.ONE)
        editor.saveReturn(id, "2025-10", "1.45", "206")
        editor.saveReturn(id, "2025-11", "1,25", "")
        assertEquals(20858L, dao.valuationOn(LOCAL_PROFILE, id, "2025-11-30")?.let { dao.valuation(it)?.valorMinor })
    }

    @Test fun erroresNoCambianNingunaFila() = runBlocking {
        val id = editor.saveProduct(product = pe)
        val buy = sync.crearCompra(id, date("05-15"), 10000, BigDecimal.ONE)
        val original = dao.producto(id)
        suspend fun fails(expected: String, month: String = "2025-05", pct: String = "1", total: String = "100") {
            val error = runCatching { editor.saveReturn(id, month, pct, total) }.exceptionOrNull()
            assertTrue(error?.message, error is IllegalArgumentException && error.message.orEmpty().contains(expected))
            assertEquals(original, dao.producto(id))
            assertTrue(editor.valuations.first().isEmpty())
        }
        fails("no tenías unidades", "2025-04")
        fails("meses terminados", "2026-01")
        fails("mes y el año", "2025-13")
        fails("mayor que -100", pct = "−100")
        fails("mayor que 10000", pct = "10 001")
        fails("Falta el porcentaje", pct = "")
        fails("Escribe el total", total = "")
        fails("fuera de rango", total = "0.001")
        fails("fuera de rango", total = "1000000000001")
        fails("no es un número", total = "12..5")
        fails("no es un número", pct = "1e2")
        val row = requireNotNull(dao.movimiento(buy))
        dao.upsertMovimiento(row.copy(unidades = "0"))
        fails("compra del 15/05/2025")
        dao.upsertMovimiento(row.copy(tipo = "venta", unidades = "0"))
        fails("venta del 15/05/2025")
    }

    @Test fun sustituyeSueltosYPermiteBorrarSoloElValor() = runBlocking {
        val id = editor.saveProduct(product = pe)
        sync.crearCompra(id, date("05-01"), 10000, BigDecimal.ONE)
        for (day in listOf("05-20", "06-10", "07-31", "08-01")) {
            editor.saveValuation(null, id, date(day), 9600)
        }
        val key = editor.saveValuation(null, id, date("06-30"), 9500)
        editor.saveReturn(id, "2025-06", "1", "101")
        assertEquals(10100L, dao.valuation(key)?.valorMinor)
        assertEquals(setOf("2025-05-20", "2025-06-30", "2025-08-01"), editor.valuations.first().map { it.fecha }.toSet())
        editor.saveValuation(null, id, date("07-31"), 9000)
        editor.deleteReturn(id, "2025-07")
        assertNull(dao.valuationOn(LOCAL_PROFILE, id, "2025-07-31"))
        assertTrue(runCatching { editor.deleteReturn(id, "2025-07") }.isFailure)
    }

    @Test fun compraEstimadaLocalSoloPierdeLasMarcasAlCorregirUnidades() = runBlocking {
        val id = editor.saveProduct(product = pe)
        val key = sync.crearCompra(id, date("05-01"), 10000, BigDecimal.ONE)
        val row = requireNotNull(dao.movimiento(key))
        val extra = """{"unidadesEstimadas":true,"precioEstimacion":100,"otro":42}"""
        dao.upsertMovimiento(row.copy(extra = extra))
        sync.editarMovimientoInversion(key, date("05-01"), 10000, BigDecimal("1.0"), null, null, "Nota")
        assertEquals(extra, dao.movimiento(key)?.extra)
        sync.editarMovimientoInversion(key, date("05-01"), 10000, BigDecimal("2"), null, null, "Nota")
        val saved = JSONObject(requireNotNull(dao.movimiento(key)?.extra))
        assertEquals(42, saved.getInt("otro"))
        assertFalse(ESTIMATED_UNITS.any(saved::has))
    }

    @Test fun corteEntreProductoYValor() = interrupted()
    @Test fun corteEntreProductoYValorCifrado() { encrypted(); interrupted() }

    private fun interrupted() = runBlocking {
        profile()
        connect()
        val id = editor.saveProduct(product = pe)
        sync.crearCompra(id, date("05-01"), 10000, BigDecimal.ONE)
        assertEquals(OutboxResult.EMPTY, sync.processOutboxBatch())
        editor.saveReturn(id, "2025-05", "−0,99", "194,44")
        val key = editor.valuations.first().single().id
        assertEquals(OutboxResult.SENT, sync.processNextOutbox())
        assertEquals("-0.99", read("productos", id).getJSONObject("extra").getJSONObject("rendimientos").getString("2025-05"))
        transport = SyncTransport { throw SyncConnectionException("Sin red") }
        assertEquals(OutboxResult.RETRY, sync.processNextOutbox())
        assertEquals(key, dao.firstOutbox()?.filaId)
        assertEquals(19444L, dao.valuation(key)?.valorMinor)
        transport = SyncTransport { server.handle(it) }
        assertEquals(OutboxResult.EMPTY, sync.processOutboxBatch())
        val saved = read("valoraciones", key)
        assertEquals("2025-05-31", saved.getString("fecha"))
        assertEquals(19444L, saved.toValuation().valorMinor)
        assertEquals(1, server.rows("valoraciones").size)
    }
}
