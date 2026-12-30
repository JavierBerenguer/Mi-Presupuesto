package com.mipatrimonio.app.data.sync

import com.mipatrimonio.app.R
import com.mipatrimonio.app.data.db.SyncMovimientoEntity
import com.mipatrimonio.app.data.db.SyncCierreEntity
import com.mipatrimonio.app.data.db.SyncProductoEntity
import java.math.BigDecimal
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class PeriodicPurchasesTest {
    private val today = LocalDate.of(2024, 5, 31)
    private val request = PeriodicRequest("f", "100,01", "31", LocalDate.parse("2024-02-29"), today)
    private val product = SyncProductoEntity("f", "p", "Mi fondo", null, "fondo", "EUR", null, null, "", "yahoo")
    private val prices = PortfolioMarket(listOf(product), emptyList(), listOf(
        SyncCierreEntity("f", "2024-02-22", "3"),
        SyncCierreEntity("f", "2024-03-28", "23.4567894"),
        SyncCierreEntity("f", "2024-04-22", "4"),
        SyncCierreEntity("f", "2024-06-01", "9"),
    ))

    @Test fun febreroSemanaSantaYPreciosFueraDelMargen() {
        val plan = periodicPlan(request, product, emptyList(), prices, today)
        assertEquals(10001L, plan.amountMinor)
        assertEquals(2, plan.newCount)
        assertEquals(listOf(
            PeriodicLine(LocalDate.parse("2024-02-29"), BigDecimal("3.000000"), LocalDate.parse("2024-02-22"),
                BigDecimal("33.336667"), PeriodicStatus.NEW),
            PeriodicLine(LocalDate.parse("2024-03-31"), BigDecimal("23.456789"), LocalDate.parse("2024-03-28"),
                BigDecimal("4.263584"), PeriodicStatus.NEW),
            PeriodicLine(LocalDate.parse("2024-04-30"), null, null, null, PeriodicStatus.NO_PRICE),
            PeriodicLine(today, null, null, null, PeriodicStatus.NO_PRICE),
        ), plan.lines)
        val rows = plan.newMovements("p", "at")
        assertEquals(2, rows.size)
        val first = rows.first()
        assertEquals(SyncMovimientoEntity(
            first.id, "p", "f", LocalDate.parse("2024-02-29").toEpochDay(), "compra", "33.336667",
            10001L, null, null, "importacion", "Aportación periódica (estimada con el cierre del 22/02/2024)",
            null, "at", extra = """{"__rumbo_ausentes":["origen"]}""",
        ), first)
        assertEquals("4.263584", rows.last().unidades)
        assertEquals("Aportación periódica (estimada con el cierre del 28/03/2024)", rows.last().nota)
    }

    @Test fun fechasInclusivasYLimiteDeCincuentaAnos() {
        val feb = LocalDate.parse("2023-02-28")
        assertEquals(listOf(feb), request.copy(from = feb, until = feb).periodicDates(today))
        assertEquals(600, request.copy(from = LocalDate.parse("1974-06-01")).periodicDates(today).size)
        val error = assertThrows(PeriodicError::class.java) {
            request.copy(from = LocalDate.parse("1974-05-31")).periodicDates(today)
        }
        assertEquals(R.string.periodic_limit, error.resource)
        assertEquals(listOf(601), error.args)
    }

    @Test fun erroresDeLaPeticion() {
        val cases = listOf(
            request.copy(productId = "") to R.string.periodic_invalid_product,
            request.copy(until = today.plusDays(1)) to R.string.periodic_future,
            request.copy(until = request.from.minusDays(1)) to R.string.periodic_reversed,
            request.copy(from = today.withDayOfMonth(1), until = today.minusDays(1)) to R.string.periodic_empty,
            request.copy(day = "1,5") to R.string.periodic_day_range,
            request.copy(day = "32") to R.string.periodic_day_range,
            request.copy(amount = "-1") to R.string.periodic_positive_amount,
            request.copy(amount = "0") to R.string.periodic_positive_amount,
            request.copy(amount = "9999999999999999999") to R.string.periodic_amount_range,
            request to R.string.periodic_no_series,
        )
        for ((input, code) in cases) {
            val error = assertThrows(PeriodicError::class.java) {
                periodicPlan(input, product, emptyList(), prices.copy(closes = emptyList()), today)
            }
            assertEquals(input.toString(), code, error.resource)
        }
    }

    @Test fun validaFechasYProductosAntesDeGuardar() {
        val old = LocalDate.of(1949, 12, 31)
        assertThrows(IllegalArgumentException::class.java) {
            periodicPlan(request.copy(from = old, until = old), product, emptyList(), prices, today)
        }
        val manual = product.copy(fuente = null)
        assertTrue(periodicPlan(request, manual, emptyList(), prices, today).manual)
        assertThrows(PeriodicError::class.java) {
            periodicPlan(request, manual.copy(tipo = "private_equity"), emptyList(), prices, today)
        }
        val coin = product.copy(fuente = "coingecko")
        assertTrue(periodicPlan(request.copy(from = today.minusYears(2)), coin, emptyList(), prices, today).limitedHistory)
        assertFalse(periodicPlan(request, coin, emptyList(), prices, today).limitedHistory)
    }

    @Test fun cincoDiasYDosPorCientoConMinimoDeUnEuroInclusivos() {
        val last = request.copy(from = today, amount = "100")
        val row = periodicPlan(last, product.copy(fuente = "manual"), emptyList(), prices, today)
            .newMovements("p", "").single()
        fun duplicate(movement: SyncMovimientoEntity, amount: String = "100") =
            periodicPlan(last.copy(amount = amount), product, listOf(movement), prices, today)
                .lines.single().status == PeriodicStatus.DUPLICATE
        assertTrue(duplicate(row.copy(fecha = row.fecha - 5, importeMinor = 9800)))
        assertTrue(duplicate(row.copy(fecha = row.fecha + 5, importeMinor = 10200)))
        assertFalse(duplicate(row.copy(fecha = row.fecha - 6)))
        assertFalse(duplicate(row.copy(importeMinor = 10201)))
        assertTrue(duplicate(row.copy(importeMinor = 1100), "10"))
        assertFalse(duplicate(row.copy(importeMinor = 1101), "10"))
        assertFalse(duplicate(row.copy(deletedAt = "at")))
        assertFalse(duplicate(row.copy(tipo = "venta")))
        assertFalse(duplicate(row.copy(productoId = "otro")))
    }
}
