package com.mipatrimonio.app.ui.categories

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mipatrimonio.app.R
import com.mipatrimonio.app.domain.calc.CategoryBreakdownNode
import com.mipatrimonio.app.domain.calc.CategoryBreakdownResult
import com.mipatrimonio.app.domain.calc.PeriodTotals
import com.mipatrimonio.app.domain.model.Category
import com.mipatrimonio.app.domain.model.MoneyMath
import com.mipatrimonio.app.domain.model.TransactionType
import com.mipatrimonio.app.ui.theme.extras
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.Collator
import java.util.Locale
import kotlin.math.abs

internal data class CategoryRow(
    val node: CategoryBreakdownNode,
    val amount: Long,
    val previous: Long,
)

internal data class CategoryMonthRows(
    val active: List<CategoryRow>,
    val resting: List<CategoryRow>,
    val total: Long,
    val previous: Long,
    val largestChange: CategoryRow?,
)

internal fun CategoryBreakdownResult.monthRows(type: TransactionType, uncategorized: String): CategoryMonthRows {
    val rows = roots.map { it.row(type) }
    val total = totals.last().amount(type)
    val previous = totals[totals.lastIndex - 1].amount(type)
    return CategoryMonthRows(
        active = rows.filter { it.amount > 0L }.sortedByAmount { it.node.category?.name ?: uncategorized },
        resting = rows.filter { it.amount == 0L && it.node.category?.archived == false },
        total = total,
        previous = previous,
        largestChange = if (total == previous) null else rows.maxByOrNull { abs(Math.subtractExact(it.amount, it.previous)) },
    )
}

/** Solo las que tienen importe este mes o lo tenían el anterior: una categoría puede tener veinte subcategorías. */
internal fun CategoryBreakdownNode.childRows(type: TransactionType): List<CategoryRow> =
    children.map { it.row(type) }.filter { it.amount > 0L || it.previous > 0L }

/** [monthIndex]: posición en [CategoryBreakdownNode.months]; el primero no tiene mes anterior con el que compararse. */
internal fun CategoryBreakdownNode.row(
    type: TransactionType,
    direct: Boolean = false,
    monthIndex: Int = months.lastIndex,
): CategoryRow {
    fun amount(index: Int): Long = months.getOrNull(index)?.let { if (direct) it.directMinor(type) else it.totalMinor(type) } ?: 0L
    return CategoryRow(this, amount(monthIndex), amount(monthIndex - 1))
}

internal val categoryLocale: Locale = Locale.forLanguageTag("es-ES")

internal fun List<CategoryRow>.sortedByAmount(name: (CategoryRow) -> String): List<CategoryRow> {
    val collator = Collator.getInstance(categoryLocale)
    return sortedWith(compareByDescending(CategoryRow::amount).thenComparator { a, b -> collator.compare(name(a), name(b)) })
}

private fun PeriodTotals.amount(type: TransactionType): Long =
    if (type == TransactionType.GASTO) expenseMinor else incomeMinor

@Composable
internal fun categoryName(category: Category?): String =
    category?.name ?: stringResource(R.string.categories_uncategorized)

internal fun categoryColor(category: Category?): Color =
    category?.let { Color(it.colorArgb) } ?: Color(0xFF8D99AE)

@Composable
internal fun categoryAmountFormat(state: CategoriesBreakdownState): (Long) -> String {
    val hidden = stringResource(R.string.common_hidden_amount)
    return { if (state.hideAmounts) hidden else MoneyMath.format(it, state.baseCurrency) }
}

internal fun categoryPercentage(amount: Long, total: Long): String {
    val percentage = if (total <= 0L) BigDecimal.ZERO else
        BigDecimal.valueOf(amount).movePointRight(2).divide(BigDecimal.valueOf(total), 1, RoundingMode.HALF_UP)
    return MoneyMath.formatNumber(percentage, 1, 1, RoundingMode.HALF_UP)
}

@Composable
internal fun CategoryAmountBar(amount: Long, maximum: Long, color: Color, modifier: Modifier = Modifier) {
    val fraction = if (maximum <= 0L) 0f else BigDecimal.valueOf(amount)
        .divide(BigDecimal.valueOf(maximum), MoneyMath.CONTEXT).toFloat().coerceIn(0f, 1f)
    Box(modifier.fillMaxWidth().height(5.dp).clip(CircleShape).background(MaterialTheme.extras.track)) {
        Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().background(color, CircleShape))
    }
}
