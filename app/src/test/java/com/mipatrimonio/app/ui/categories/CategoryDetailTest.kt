package com.mipatrimonio.app.ui.categories

import com.mipatrimonio.app.domain.calc.CategoryBreakdown
import com.mipatrimonio.app.domain.calc.CategoryBreakdownNode
import com.mipatrimonio.app.domain.calc.CategoryMonthlyAmounts
import com.mipatrimonio.app.domain.model.Category
import com.mipatrimonio.app.domain.model.Transaction
import com.mipatrimonio.app.domain.model.TransactionSource
import com.mipatrimonio.app.domain.model.TransactionType
import java.time.LocalDate
import java.time.YearMonth
import org.junit.Assert.assertEquals
import org.junit.Test

class CategoryDetailTest {
    @Test
    fun meanIncludesMonthsWithoutAmountsAndUsesMoneyRounding() {
        assertEquals(0L, categoryMonthlyAverage(emptyList(), "EUR"))
        assertEquals(0L, categoryMonthlyAverage(listOf(1L, 0L), "EUR"))
        assertEquals(2L, categoryMonthlyAverage(listOf(3L, 0L), "EUR"))
        assertEquals(10L, categoryMonthlyAverage(listOf(120L) + List(11) { 0L }, "EUR"))
    }

    @Test
    fun meanCanRepresentMultipleMonthsAtTheLongLimit() {
        assertEquals(Long.MAX_VALUE, categoryMonthlyAverage(List(12) { Long.MAX_VALUE }, "EUR"))
    }

    @Test
    fun subcategoriesIncludeDirectAmountsSoTheyAddUpToTheCategory() {
        fun node(id: String, direct: Long, vararg children: CategoryBreakdownNode): CategoryBreakdownNode {
            val amounts = CategoryMonthlyAmounts(0L, direct, 0L, direct + children.sumOf { it.months.last().expenseMinor })
            return CategoryBreakdownNode(Category(id, id, null, 0L, false), children.toList(), listOf(amounts, amounts), emptyList())
        }
        val food = node("food", 1_000L, node("shop", 25_270L), node("empty", 0L), node("out", 7_750L))

        val rows = detailSubcategories(food, TransactionType.GASTO).map { (category, amount) -> category?.id to amount }

        assertEquals(listOf("shop" to 25_270L, "out" to 7_750L, null to 1_000L), rows)
        assertEquals(emptyList<Any>(), detailSubcategories(node("simple", 500L), TransactionType.GASTO))
    }

    @Test
    fun choosingAMonthShowsItsSubcategoriesAndEntries() {
        val categories = listOf(
            Category("food", "food", null, 0L, false), Category("shop", "shop", "food", 0L, false),
            Category("out", "out", "food", 0L, false),
        )
        fun entry(id: String, category: String, amount: Long, date: LocalDate, type: TransactionType = TransactionType.GASTO) =
            Transaction(id, type, amount, "EUR", date, "a", category, "", "", "", TransactionSource.MANUAL, 0L, 0L)
        val month = YearMonth.of(2026, 12)
        val food = requireNotNull(
            CategoryBreakdown.calculate(
                listOf(
                    entry("december", "shop", 900L, month.atDay(3)),
                    entry("october", "out", 400L, month.minusMonths(2).atDay(9)),
                    entry("october-direct", "food", 100L, month.minusMonths(2).atDay(8)),
                    entry("october-refund", "food", 50L, month.minusMonths(2).atDay(7), TransactionType.INGRESO),
                    entry("first", "shop", 200L, month.minusMonths(11).atDay(1)),
                ),
                categories, "EUR", month, month.atDay(27),
            ).find("food"),
        )
        fun subcategories(index: Int) =
            detailSubcategories(food, TransactionType.GASTO, index).map { (category, amount) -> category?.id to amount }
        fun entries(shown: YearMonth) = detailEntries(food, TransactionType.GASTO, shown).map { it.id }

        assertEquals(listOf("out" to 400L, null to 100L), subcategories(9))
        assertEquals(listOf("october", "october-direct"), entries(month.minusMonths(2)))
        assertEquals(listOf("shop" to 200L), subcategories(0))
        assertEquals(listOf("first"), entries(month.minusMonths(11)))
        assertEquals(listOf("december"), entries(month))
        assertEquals(emptyList<String>(), entries(month.minusMonths(1)))
    }
}
