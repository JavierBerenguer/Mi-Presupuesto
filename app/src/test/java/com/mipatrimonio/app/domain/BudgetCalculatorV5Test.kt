package com.mipatrimonio.app.domain

import com.mipatrimonio.app.domain.TestData.account
import com.mipatrimonio.app.domain.TestData.category
import com.mipatrimonio.app.domain.TestData.tx
import com.mipatrimonio.app.domain.calc.BudgetCalculator
import com.mipatrimonio.app.domain.calc.BudgetLevel
import com.mipatrimonio.app.domain.calc.InvestmentCashFlow
import com.mipatrimonio.app.domain.calc.InvestmentStats
import com.mipatrimonio.app.domain.model.Budget
import com.mipatrimonio.app.domain.model.BudgetCategoryRule
import com.mipatrimonio.app.domain.model.BudgetPeriod
import com.mipatrimonio.app.domain.model.InvestmentKind
import com.mipatrimonio.app.domain.model.TransactionType.GASTO
import com.mipatrimonio.app.domain.model.TransactionType.INGRESO
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BudgetCalculatorV5Test {
    @Test fun `neto negativo y global excluye grupos a favor`() {
        val transactions = listOf(
            tx(GASTO, 20, category = "parent"),
            tx(INGRESO, 30, category = "child"),
            tx(GASTO, 5, category = "other"),
        )
        val selected = budget(rules = listOf(BudgetCategoryRule("parent", true)))
        val negative = BudgetCalculator.status(selected, transactions, categories, date(), today())
        assertEquals(-10L, negative.spentMinor)
        assertEquals(0, negative.percentage)
        assertEquals(-10L, negative.included.sumOf { if (it.type == GASTO) it.amountMinor else -it.amountMinor })
        val global = budget()
        val globalStatus = BudgetCalculator.status(global, transactions, categories, date(), today())
        assertEquals(5L, globalStatus.spentMinor)
        assertEquals(listOf(5L), globalStatus.included.map { it.amountMinor })
    }

    @Test fun `global excluye inversiones sin categoria salvo comision`() {
        val flows = listOf(
            InvestmentCashFlow("buy", "a1", date(), InvestmentKind.COMPRA, 20),
            InvestmentCashFlow("sell", "a1", date(), InvestmentKind.VENTA, 5),
            InvestmentCashFlow("dividend", "a1", date(), InvestmentKind.DIVIDENDO, 3),
            InvestmentCashFlow("fee", "a1", date(), InvestmentKind.COMISION, 2),
        )
        val transactions = InvestmentStats.budgetTransactions(flows, emptyList())
        val global = budget()
        val globalStatus = BudgetCalculator.status(global, transactions, emptyList(), date(), today())
        assertEquals(2L, globalStatus.spentMinor)
        assertEquals(listOf("inversion:fee"), globalStatus.included.map { it.id })
    }

    @Test fun `global cuenta un apunte normal en categoria reservada`() {
        val reserved = category("buy").copy(investmentKind = InvestmentKind.COMPRA)
        val transaction = tx(GASTO, 100_00, category = "buy")
        val result = BudgetCalculator.status(budget(), listOf(transaction), listOf(reserved), date(), today())
        assertEquals(100_00L, result.spentMinor)
        assertEquals(listOf(transaction), result.included)
    }

    @Test fun `un importe que queda en cero por la parte de la cuenta no aparece ni se cuenta`() {
        val shared = account("shared").copy(shareBasisPoints = 4_000)
        val expense = tx(GASTO, 5, category = "parent")
        val prepared = BudgetCalculator.prepareTransactions(
            listOf(tx(GASTO, 1, account = "shared", category = "parent"), expense), listOf(account("a1"), shared), emptyList(), categories,
        )
        listOf(budget(), budget(rules = listOf(BudgetCategoryRule("parent", false)))).forEach { budget ->
            val result = BudgetCalculator.status(budget, prepared, categories, date(), today())
            assertEquals(5L, result.spentMinor)
            assertEquals(listOf(expense.id), result.included.map { it.id })
        }
        val foreign = tx(GASTO, 1, account = "shared", currency = "USD")
        val foreignOnly = BudgetCalculator.prepareTransactions(listOf(foreign), listOf(shared), emptyList(), categories)
        assertEquals(0, BudgetCalculator.status(budget(), foreignOnly, categories, date(), today()).excludedCount)
    }

    @Test fun `categoria inexistente forma grupo propio y no se mezcla con lo que no tiene categoria`() {
        val transactions = listOf(
            tx(INGRESO, 30, category = "missing"), tx(GASTO, 7), tx(INGRESO, 2), tx(GASTO, 10, category = "other"),
        )
        assertEquals(15L, BudgetCalculator.status(budget(), transactions, categories, date(), today()).spentMinor)
    }

    @Test fun `ingreso futuro no resta e ingreso en otra divisa se cuenta como excluido`() {
        val selected = budget(rules = listOf(BudgetCategoryRule("parent", true)))
        val transactions = listOf(
            tx(GASTO, 20, category = "parent"),
            tx(INGRESO, 5, category = "parent", date = LocalDate.of(2026, 3, 20)),
            tx(INGRESO, 5, category = "parent", currency = "USD"),
        )
        val result = BudgetCalculator.status(selected, transactions, categories, date(), LocalDate.of(2026, 3, 15))
        assertEquals(20L, result.spentMinor)
        assertEquals(1, result.excludedCount)
    }

    private val categories = listOf(
        category("parent"), category("child", parentId = "parent"), category("other"),
    )

    @Test fun `reglas distinguen padre directo todas las subcategorias y subcategoria suelta`() {
        val transactions = listOf(
            tx(GASTO, 10, category = "parent"), tx(GASTO, 20, category = "child"), tx(GASTO, 40, category = "other"),
        )
        assertEquals(10, BudgetCalculator.status(budget(rules = listOf(BudgetCategoryRule("parent", false))), transactions, categories, date(), today()).spentMinor)
        assertEquals(30, BudgetCalculator.status(budget(rules = listOf(BudgetCategoryRule("parent", true))), transactions, categories, date(), today()).spentMinor)
        assertEquals(20, BudgetCalculator.status(budget(rules = listOf(BudgetCategoryRule("child", false))), transactions, categories, date(), today()).spentMinor)
        assertEquals(70, BudgetCalculator.status(budget(), transactions, categories, date(), today()).spentMinor)
    }

    @Test fun `semanal cruza mes y fin anterior deja de aplicar`() {
        val weekly = budget(period = BudgetPeriod.SEMANAL, start = LocalDate.of(2026, 1, 29))
        assertEquals(LocalDate.of(2026, 1, 29), BudgetCalculator.windowFor(weekly, LocalDate.of(2026, 2, 1))?.start)
        assertEquals(LocalDate.of(2026, 2, 4), BudgetCalculator.windowFor(weekly, LocalDate.of(2026, 2, 1))?.endInclusive)
        assertNull(BudgetCalculator.windowFor(weekly.copy(endDate = LocalDate.of(2026, 1, 31)), LocalDate.of(2026, 2, 1)))
        val history = BudgetCalculator.recentWindows(weekly, LocalDate.of(2026, 3, 10))
        assertEquals(6, history.size)
        assertEquals(LocalDate.of(2026, 3, 5), history.first().start)
        assertEquals(LocalDate.of(2026, 1, 29), history.last().start)
    }

    @Test fun `anclaje en dia 31 se recupera tras febrero y cambia de anio`() {
        val monthly = budget(start = LocalDate.of(2025, 12, 31))
        assertEquals(LocalDate.of(2026, 1, 31), BudgetCalculator.windowFor(monthly, LocalDate.of(2026, 2, 1))?.start)
        assertEquals(LocalDate.of(2026, 3, 31), BudgetCalculator.windowFor(monthly, LocalDate.of(2026, 4, 1))?.start)
    }

    @Test fun `unico usa rango inclusivo y exige fin`() {
        val unique = budget(period = BudgetPeriod.UNICO, start = date(), end = date().plusDays(2))
        val result = BudgetCalculator.status(
            unique, listOf(tx(GASTO, 25, date = date().plusDays(2))), categories, date(), date().plusDays(2),
        )
        assertEquals(25, result.spentMinor)
        assertTrue(result.applies)
    }

    @Test fun `umbral exacto redondeo superado y divisa distinta`() {
        val budget = budget(limit = 3, threshold = 67)
        val exact = BudgetCalculator.status(budget, listOf(tx(GASTO, 2)), categories, date(), today())
        assertEquals(67, exact.percentage)
        assertEquals(BudgetLevel.AVISO, exact.level)
        val over = BudgetCalculator.status(
            budget, listOf(tx(GASTO, 4), tx(GASTO, 99, currency = "USD")), categories, date(), today(),
        )
        assertEquals(BudgetLevel.SUPERADO, over.level)
        assertEquals(-1, over.remainingMinor)
        assertEquals(1, over.excludedCount)
    }

    @Test fun `categoria archivada sigue computando por id`() {
        val archived = categories.first().copy(archived = true)
        val result = BudgetCalculator.status(
            budget(rules = listOf(BudgetCategoryRule("parent", true))),
            listOf(tx(GASTO, 10, category = "child")), listOf(archived, categories[1]), date(), today(),
        )
        assertEquals(10, result.spentMinor)
    }

    @Test fun `orden reciente primero sin reagrupar las categorias del mismo dia`() {
        val first = tx(GASTO, 10, category = "parent").copy(id = "a", date = date())
        val second = first.copy(id = "b", categoryId = "other")
        val third = first.copy(id = "c")
        val fee = first.copy(id = "fee", date = date().plusDays(1), investmentKind = InvestmentKind.COMISION)
        val rules = listOf(BudgetCategoryRule("parent", true), BudgetCategoryRule("other", false))
        for (candidate in listOf(budget(), budget(rules = rules))) {
            val result = BudgetCalculator.status(candidate, listOf(first, second, third, fee), categories, date(), today())
            assertEquals(listOf(fee, first, second, third), result.included)
        }
    }

    private fun date() = LocalDate.of(2026, 3, 1)
    private fun today() = LocalDate.of(2026, 3, 31)
    private fun budget(
        period: BudgetPeriod = BudgetPeriod.MENSUAL,
        start: LocalDate = date(),
        end: LocalDate? = null,
        limit: Long = 100,
        threshold: Int = 90,
        rules: List<BudgetCategoryRule> = emptyList(),
    ) = Budget("b", "Casa", limit, "EUR", period, start, end, threshold, rules, false)
}
