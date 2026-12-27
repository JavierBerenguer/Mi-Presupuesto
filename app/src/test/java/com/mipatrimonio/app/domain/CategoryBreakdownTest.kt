package com.mipatrimonio.app.domain

import com.mipatrimonio.app.domain.TestData.account
import com.mipatrimonio.app.domain.TestData.category
import com.mipatrimonio.app.domain.TestData.tx
import com.mipatrimonio.app.domain.calc.CategoryBreakdown
import com.mipatrimonio.app.domain.calc.InvestmentCashFlow
import com.mipatrimonio.app.domain.calc.PeriodTotals
import com.mipatrimonio.app.domain.calc.StatsCalculator
import com.mipatrimonio.app.domain.calc.prepareStatisticsTransactions
import com.mipatrimonio.app.domain.model.InvestmentKind
import com.mipatrimonio.app.domain.model.TransactionType.GASTO
import com.mipatrimonio.app.domain.model.TransactionType.INGRESO
import com.mipatrimonio.app.domain.usecase.Period
import com.mipatrimonio.app.ui.home.buildHomeState
import java.time.LocalDate
import java.time.YearMonth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CategoryBreakdownTest {
    private val today = LocalDate.of(2026, 1, 15)
    private val month = YearMonth.from(today)
    private val previousMonth = month.minusMonths(1)

    @Test fun `coinciden los doce meses con las estadísticas y el mes elegido con Inicio`() {
        val accounts = listOf(account(), account("joint").copy(shareBasisPoints = 5_000))
        val categories = listOf(
            category("food"),
            category("groceries", "food"),
            category("refunds"),
            category("investments"),
            category("dividends", "investments").copy(investmentKind = InvestmentKind.DIVIDENDO),
            category("fees", "investments").copy(investmentKind = InvestmentKind.COMISION),
            category("archived-used").copy(archived = true),
            category("archived-empty").copy(archived = true),
        )
        val transactions = listOf(
            tx(GASTO, 10_001, today.minusDays(9), "joint", "groceries", id = "purchase"),
            tx(INGRESO, 3_001, today.minusDays(6), "joint", "refunds", id = "refund")
                .copy(groupParentId = "purchase"),
            tx(GASTO, 1_000, today.minusDays(11), category = "food", id = "direct"),
            tx(GASTO, 2_000, previousMonth.atDay(22), category = "groceries"),
            tx(INGRESO, 500, previousMonth.atDay(1), category = "food"),
            tx(GASTO, 800, today, category = "deleted"),
            tx(GASTO, 200, today, category = ""),
            tx(INGRESO, 900, today),
            tx(GASTO, 700, today, category = "archived-used"),
            tx(GASTO, 400, today.plusDays(1), category = "food"),
            tx(GASTO, 231, today, category = "food", currency = "USD"),
            tx(INGRESO, 100, previousMonth.atDay(1), currency = "USD"),
            tx(GASTO, 300, month.minusMonths(12).atDay(1), category = "food"),
        )
        val investmentFlows = listOf(
            InvestmentCashFlow("dividend", "joint", today, InvestmentKind.DIVIDENDO, 1_001),
            InvestmentCashFlow("fee", "joint", today, InvestmentKind.COMISION, 101),
            InvestmentCashFlow("purchase", "joint", today, InvestmentKind.COMPRA, 20_000),
        )
        val prepared = prepareStatisticsTransactions(transactions, accounts, investmentFlows, categories)
        val result = CategoryBreakdown.calculate(prepared, categories, "EUR", month, today)
        val home = buildHomeState(
            "EUR", accounts, transactions, emptyList(), categories, emptyList(), today, Period.MES,
            investmentCashFlows = investmentFlows,
        )

        assertEquals(12, result.months.size)
        assertEquals(month.minusMonths(11), result.months.first())
        assertEquals(previousMonth, result.months[result.months.lastIndex - 1])
        assertEquals(month, result.months.last())
        assertEquals(PeriodTotals(1_401, 6_251, 1), result.totals.last())
        assertEquals(PeriodTotals(500, 2_000, 1), result.totals[result.months.lastIndex - 1])
        assertEquals(home.monthTotals, result.totals.last())
        assertEquals(
            result.months.map { StatsCalculator.totals(prepared, "EUR", StatsCalculator.monthRange(it), today, categories) },
            result.totals,
        )

        val food = requireNotNull(result.find("food"))
        assertEquals(4_500L, food.months.last().totalMinor(GASTO))
        assertEquals(1_000L, food.months.last().directMinor(GASTO))
        assertEquals(2_000L, food.months[food.months.lastIndex - 1].totalMinor(GASTO))
        assertEquals("groceries", food.children.single().category?.id)
        val foodInMonth = food.transactions.filter { YearMonth.from(it.date) == month }
        assertEquals(listOf("purchase", "direct"), foodInMonth.map { it.id })
        assertEquals(listOf(3_500L, 1_000L), foodInMonth.map { it.amountMinor })
        assertEquals(
            listOf(previousMonth.atDay(22) to 2_000L, previousMonth.atDay(1) to 500L),
            food.transactions.drop(foodInMonth.size).map { it.date to it.amountMinor },
        )
        assertEquals(0L, result.find("refunds")?.months?.last()?.totalMinor(INGRESO))
        assertEquals(501L, result.find("investments")?.months?.last()?.totalMinor(INGRESO))
        assertEquals(51L, result.find("investments")?.months?.last()?.totalMinor(GASTO))
        assertEquals(listOf("inversion:fee"), result.find("fees")?.transactions?.map { it.id })
        assertEquals(700L, result.find("archived-used")?.months?.last()?.totalMinor(GASTO))
        assertEquals(0L, result.find("archived-empty")?.months?.last()?.totalMinor(GASTO))
        assertEquals(1_000L, result.find(null)?.months?.last()?.totalMinor(GASTO))
        assertEquals(900L, result.find(null)?.months?.last()?.totalMinor(INGRESO))
        assertNull(result.find("deleted"))
    }

    @Test fun `un grupo que cambia de tipo conserva categoría y fecha del principal`() {
        val parent = tx(GASTO, 30, today, category = "food", id = "parent")
        val refund = tx(INGRESO, 50, today.plusDays(1), category = "other", id = "refund")
            .copy(groupParentId = parent.id)
        val result = CategoryBreakdown.calculate(listOf(parent, refund), listOf(category("food")), "EUR", month, today)
        val food = requireNotNull(result.find("food"))

        assertEquals(PeriodTotals(20, 0, 0), result.totals.last())
        assertEquals(listOf(parent.copy(type = INGRESO, amountMinor = 20)), food.transactions)
        assertEquals(0L, food.months[food.months.lastIndex - 1].totalMinor(INGRESO))
    }

    @Test fun `una jerarquía cíclica u huérfana conserva cada categoría una sola vez`() {
        val categories = listOf(category("a", "b"), category("b", "a"), category("c", "missing"))
        val transactions = categories.map { tx(GASTO, 1, today, category = it.id) }
        val result = CategoryBreakdown.calculate(transactions, categories, "EUR", month, today)

        assertEquals(PeriodTotals(0, 3, 0), result.totals.last())
        assertEquals(listOf("c", "a", null), result.roots.map { it.category?.id })
        assertEquals(1L, result.find("b")?.months?.last()?.totalMinor(GASTO))
    }

    @Test fun `un mes sin movimientos conserva la serie y Sin categoría`() {
        val laterEntry = tx(GASTO, 300, today)
        val result = CategoryBreakdown.calculate(listOf(laterEntry), emptyList(), "EUR", previousMonth, today)
        val uncategorized = requireNotNull(result.find(null))

        assertEquals(previousMonth, result.months.last())
        assertEquals(List(12) { PeriodTotals(0, 0, 0) }, result.totals)
        assertEquals(listOf(uncategorized), result.roots)
        assertTrue(uncategorized.transactions.isEmpty())
    }

    @Test fun `las sumas por categoría detectan desbordamientos`() {
        val categories = listOf(category("root"), category("child", "root"))
        val transactions = listOf(
            tx(GASTO, Long.MAX_VALUE, today, category = "root"),
            tx(GASTO, 1, today, category = "child"),
        )

        assertThrows(ArithmeticException::class.java) {
            CategoryBreakdown.calculate(transactions, categories, "EUR", month, today)
        }
    }
}
