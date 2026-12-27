package com.mipatrimonio.app.ui.categories

import com.mipatrimonio.app.domain.calc.CategoryBreakdownNode
import com.mipatrimonio.app.domain.model.Category
import com.mipatrimonio.app.domain.model.MoneyMath
import com.mipatrimonio.app.domain.model.Transaction
import com.mipatrimonio.app.domain.model.TransactionType
import java.time.YearMonth

/** Subcategorías con importe en el mes [monthIndex]. La categoría `null` es lo anotado directamente en la principal. */
internal fun detailSubcategories(
    node: CategoryBreakdownNode,
    type: TransactionType,
    monthIndex: Int = node.months.lastIndex,
): List<Pair<Category?, Long>> {
    val children = node.children.map { it.row(type, monthIndex = monthIndex) }.filter { it.amount > 0L }
    if (children.isEmpty()) return emptyList()
    val direct = node.row(type, direct = true, monthIndex = monthIndex).takeIf { it.amount > 0L }
    return (children + listOfNotNull(direct))
        .sortedByAmount { if (it === direct) "" else it.node.category?.name.orEmpty() }
        .map { row -> row.node.category.takeUnless { row === direct } to row.amount }
}

internal fun detailEntries(node: CategoryBreakdownNode, type: TransactionType, month: YearMonth): List<Transaction> =
    node.transactions.filter { it.type == type && YearMonth.from(it.date) == month }

internal fun categoryMonthlyAverage(values: List<Long>, currency: String): Long {
    if (values.isEmpty()) return 0L
    val total = values.sumOf { MoneyMath.toDecimal(it, currency) }
    return MoneyMath.toMinor(total.divide(values.size.toBigDecimal(), MoneyMath.CONTEXT), currency)
}
