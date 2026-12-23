package com.mipatrimonio.app.domain

import com.mipatrimonio.app.domain.calc.InvestmentCashFlow
import com.mipatrimonio.app.domain.calc.InvestmentAmounts
import com.mipatrimonio.app.domain.calc.InvestmentStats
import com.mipatrimonio.app.domain.model.Category
import com.mipatrimonio.app.domain.model.InvestmentKind
import com.mipatrimonio.app.domain.model.TransactionSource
import com.mipatrimonio.app.domain.model.TransactionType
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class InvestmentStatsTest {
    private val date = LocalDate.of(2026, 3, 10)

    @Test fun `proyecta dividendo y comision con categoria e id y omite compra y venta`() {
        val categories = listOf(
            Category("div", "Dividendo", null, 0, false, investmentKind = InvestmentKind.DIVIDENDO),
            Category("fee", "Comisión", null, 0, false, investmentKind = InvestmentKind.COMISION),
        )
        val projected = InvestmentStats.statTransactions(
            InvestmentKind.entries.map { flow(it.name, it) }, categories,
        )
        assertEquals(listOf("inversion:DIVIDENDO", "inversion:COMISION"), projected.map { it.id })
        assertEquals(listOf(TransactionType.INGRESO, TransactionType.GASTO), projected.map { it.type })
        assertEquals(listOf("div", "fee"), projected.map { it.categoryId })
        assertEquals(listOf(TransactionSource.RECURRENTE, TransactionSource.RECURRENTE), projected.map { it.source })
        assertEquals(listOf("EUR", "EUR"), projected.map { it.currency })
    }

    @Test fun `proyecta sin categoria marcada`() {
        assertNull(InvestmentStats.statTransactions(listOf(flow("d", InvestmentKind.DIVIDENDO)), emptyList()).single().categoryId)
    }

    @Test fun `desglose filtra por rango y cuenta sin compensar compras y ventas`() {
        val flows = listOf(
            flow("buy", InvestmentKind.COMPRA, 500), flow("sell", InvestmentKind.VENTA, 200),
            flow("div", InvestmentKind.DIVIDENDO, 20), flow("fee", InvestmentKind.COMISION, 1),
            flow("other-account", InvestmentKind.COMPRA, 900, account = "b"),
            flow("other-account-sale", InvestmentKind.VENTA, 800, account = "b"),
            flow("other-date", InvestmentKind.COMPRA, 800, date = date.minusMonths(1)),
        )
        assertEquals(InvestmentAmounts(500, 200, 20), InvestmentStats.breakdownMinor(flows, date..date, setOf("a")))
        assertEquals(300L, InvestmentStats.netInvestedMinor(flows, date..date, setOf("a")))
    }

    @Test fun `solo compras solo ventas y solo dividendos quedan separados`() {
        val buys = listOf(flow("buy", InvestmentKind.COMPRA, 500))
        val sales = listOf(flow("sell", InvestmentKind.VENTA, 200))
        val dividends = listOf(flow("div", InvestmentKind.DIVIDENDO, 20))
        assertEquals(InvestmentAmounts(investedMinor = 500), InvestmentStats.breakdownMinor(buys, date..date, setOf("a")))
        assertEquals(InvestmentAmounts(withdrawnMinor = 200), InvestmentStats.breakdownMinor(sales, date..date, setOf("a")))
        assertEquals(-200L, InvestmentStats.netInvestedMinor(sales, date..date, setOf("a")))
        assertEquals(InvestmentAmounts(returnsMinor = 20), InvestmentStats.breakdownMinor(dividends, date..date, setOf("a")))
    }

    @Test fun `reinversion de dividendo cuenta rendimiento y compra`() {
        val flows = listOf(flow("div", InvestmentKind.DIVIDENDO, 100), flow("buy", InvestmentKind.COMPRA, 100))
        assertEquals(InvestmentAmounts(investedMinor = 100, returnsMinor = 100), InvestmentStats.breakdownMinor(flows, date..date, setOf("a")))
    }

    @Test fun `rango incluye extremos y sin flujos elegibles devuelve cero`() {
        val flows = listOf(
            flow("start", InvestmentKind.COMPRA, 100, date = date.minusDays(1)),
            flow("end", InvestmentKind.VENTA, 50, date = date),
            flow("later", InvestmentKind.DIVIDENDO, 10, date = date.plusDays(1)),
        )
        assertEquals(InvestmentAmounts(100, 50), InvestmentStats.breakdownMinor(flows, date.minusDays(1)..date, setOf("a")))
        assertEquals(InvestmentAmounts(), InvestmentStats.breakdownMinor(flows, date..date, emptySet()))
        assertEquals(InvestmentAmounts(), InvestmentStats.breakdownMinor(emptyList(), date..date, setOf("a")))
    }

    @Test fun `las sumas no desbordan silenciosamente`() {
        val flows = listOf(flow("one", InvestmentKind.COMPRA, Long.MAX_VALUE), flow("two", InvestmentKind.COMPRA, 1))
        org.junit.Assert.assertThrows(ArithmeticException::class.java) {
            InvestmentStats.breakdownMinor(flows, date..date, setOf("a"))
        }
    }

    private fun flow(id: String, kind: InvestmentKind, amount: Long = 100, account: String = "a", date: LocalDate = this.date) =
        InvestmentCashFlow(id, account, date, kind, amount)
}
