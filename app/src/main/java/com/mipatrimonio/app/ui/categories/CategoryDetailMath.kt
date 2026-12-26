package com.mipatrimonio.app.ui.categories

import com.mipatrimonio.app.domain.calc.CategoryBreakdownNode
import com.mipatrimonio.app.domain.model.Category
import com.mipatrimonio.app.domain.model.MoneyMath
import com.mipatrimonio.app.domain.model.TransactionType

/** Subcategorías con importe. La categoría `null` es lo anotado directamente en la principal. */
internal fun detailSubcategories(node: CategoryBreakdownNode, type: TransactionType): List<Pair<Category?, Long>> {
    val children = node.children.map { it.row(type) }.filter { it.amount > 0L }
    if (children.isEmpty()) return emptyList()
    val direct = node.row(type, direct = true).takeIf { it.amount > 0L }
    return (children + listOfNotNull(direct))
        .sortedByAmount { if (it === direct) "" else it.node.category?.name.orEmpty() }
        .map { row -> row.node.category.takeUnless { row === direct } to row.amount }
}

internal fun categoryMonthlyAverage(values: List<Long>, currency: String): Long {
    if (values.isEmpty()) return 0L
    val total = values.sumOf { MoneyMath.toDecimal(it, currency) }
    return MoneyMath.toMinor(total.divide(values.size.toBigDecimal(), MoneyMath.CONTEXT), currency)
}
