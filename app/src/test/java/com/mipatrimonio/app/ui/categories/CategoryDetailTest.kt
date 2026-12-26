package com.mipatrimonio.app.ui.categories

import com.mipatrimonio.app.domain.calc.CategoryBreakdownNode
import com.mipatrimonio.app.domain.calc.CategoryMonthlyAmounts
import com.mipatrimonio.app.domain.model.Category
import com.mipatrimonio.app.domain.model.TransactionType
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
}
