package com.mipatrimonio.app.ui.portfolio

import com.mipatrimonio.app.data.db.SyncMovimientoEntity
import com.mipatrimonio.app.data.db.SyncProductoEntity
import com.mipatrimonio.app.data.db.SyncValoracionEntity
import java.time.LocalDate
import java.time.YearMonth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MonthlyReturnsTest {
    private val january = YearMonth.of(2026, 1)
    private val december = january.minusMonths(1)
    private val february = january.plusMonths(1)
    private val months = listOf(december, january, february)
    private val product = SyncProductoEntity("p", "local", "F", null, "private_equity", "EUR", null, null, "")
    private val purchase = SyncMovimientoEntity(
        "c", "local", "p", december.atDay(10).toEpochDay(), "compra", "10", 10000, null, null, "manual", null, null, "",
    )

    @Test fun empiezaPorElUltimoYAvanzaDesdeElUltimoAnotado() {
        assertNull(proposedMonth(emptyList(), emptySet(), null))
        assertEquals(february, proposedMonth(months, emptySet(), null))
        assertEquals(january, proposedMonth(months, setOf(december), null))
        assertEquals(february, proposedMonth(months, months.toSet(), null))
    }

    @Test fun proponeElAnteriorYSiYaExisteElSiguiente() {
        assertEquals(december, proposedMonth(months, setOf(january), january))
        assertEquals(february, proposedMonth(months, setOf(december, january), january))
        assertEquals(january, proposedMonth(months, setOf(february), february))
    }

    @Test fun soloMesesTerminadosConUnidadesYRecuperaElTotalSinPorcentaje() {
        val history = ReturnHistory(
            product, listOf(purchase, purchase.copy(id = "s", tipo = "venta", fecha = february.atDay(1).toEpochDay())),
            listOf(SyncValoracionEntity("v", "local", "p", "2025-12-31", 123456)), LocalDate.of(2026, 3, 5),
        )
        assertEquals(listOf(december, january), history.months)
        assertEquals(listOf(2026, 2025), history.years)
        assertEquals(december, history.monthInYear(january, 2025))
        assertEquals(listOf(december), history.byYear[2025])
        assertEquals(ReturnDraft(december, "", "1234.56"), history.draft(december))
        val preview = history.preview(ReturnDraft(january, "1", "1234.56"))
        assertEquals(123456L, preview.total)
        assertEquals(12346L, preview.unit)
        assertEquals(124691L, preview.estimate)
    }

    @Test fun excluyeMesEnCursoYComprasSinUnidades() {
        val today = january.atDay(20)
        assertEquals(listOf(december), ReturnHistory(product, listOf(purchase), emptyList(), today).months)
        val missing = purchase.copy(unidades = "")
        val history = ReturnHistory(product, listOf(missing), emptyList(), today)
        assertEquals(missing, history.missing)
        assertEquals(emptyList<YearMonth>(), history.months)
    }
}
