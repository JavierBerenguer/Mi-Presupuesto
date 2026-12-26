package com.mipatrimonio.app.ui.categories

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mipatrimonio.app.R
import com.mipatrimonio.app.domain.model.Category
import com.mipatrimonio.app.domain.model.TransactionType
import com.mipatrimonio.app.ui.budgets.MonthPicker
import com.mipatrimonio.app.ui.common.CategoryIconBadge
import com.mipatrimonio.app.ui.common.LoadingBox
import com.mipatrimonio.app.ui.common.MoneyColors
import com.mipatrimonio.app.ui.common.appViewModel
import com.mipatrimonio.app.ui.common.charts.DonutChart
import com.mipatrimonio.app.ui.common.charts.DonutSlice
import com.mipatrimonio.app.ui.common.monthName
import com.mipatrimonio.app.ui.components.RoundHeaderButton
import com.mipatrimonio.app.ui.components.SectionCard
import com.mipatrimonio.app.ui.components.SegmentedControl
import java.time.YearMonth
import java.time.format.TextStyle
import kotlin.math.abs

@Composable
fun CategoryBreakdownScreen(
    onManage: () -> Unit,
    onOpenCategory: (String, YearMonth, TransactionType) -> Unit,
    viewModel: CategoriesBreakdownViewModel = appViewModel { c -> CategoriesBreakdownViewModel(c.ledger, c.settings, c.sync) },
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val ready = state
    if (ready == null) {
        LoadingBox()
    } else {
        CategoryBreakdownContent(ready, onManage, onOpenCategory, viewModel::previousMonth, viewModel::nextMonth)
    }
}

@Composable
internal fun CategoryBreakdownContent(
    state: CategoriesBreakdownState,
    onManage: () -> Unit,
    onOpenCategory: (String, YearMonth, TransactionType) -> Unit,
    onPrevious: () -> Unit = {},
    onNext: () -> Unit = {},
) {
    var income by rememberSaveable { mutableStateOf(false) }
    val type = if (income) TransactionType.INGRESO else TransactionType.GASTO
    val month = state.breakdown.months.last()
    val totals = state.breakdown.totals.last()
    Column(
        Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 88.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.nav_categorias), Modifier.weight(1f).semantics { heading() },
                style = MaterialTheme.typography.headlineLarge,
            )
            RoundHeaderButton(onManage) { Icon(Icons.Default.Edit, stringResource(R.string.categories_manage_action)) }
        }
        MonthPicker(month, onPrevious, onNext)
        val expensesLabel = stringResource(R.string.ini_expenses)
        val incomeLabel = stringResource(R.string.ini_income)
        SegmentedControl(listOf(expensesLabel, incomeLabel), if (income) 1 else 0, { income = it == 1 })
        SectionCard {
            BreakdownCard(state, type, if (income) incomeLabel else expensesLabel) { id -> onOpenCategory(id, month, type) }
        }
        if (totals.excludedCount > 0) {
            Text(
                stringResource(R.string.ini_month_excluded, totals.excludedCount),
                style = MaterialTheme.typography.bodySmall, color = MoneyColors.warning,
            )
        }
    }
}

@Composable
private fun BreakdownCard(
    state: CategoriesBreakdownState,
    type: TransactionType,
    typeLabel: String,
    onOpen: (String) -> Unit,
) {
    val breakdown = state.breakdown
    val uncategorized = stringResource(R.string.categories_uncategorized)
    val (active, resting, total, previous, driver) = remember(breakdown, type, uncategorized) {
        breakdown.monthRows(type, uncategorized)
    }
    val format = categoryAmountFormat(state)
    val empty = stringResource(if (type == TransactionType.GASTO) R.string.categories_no_expenses else R.string.categories_no_income)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val stack = maxWidth < 300.dp || LocalDensity.current.fontScale >= 1.2f
        Column {
            CategorySummary(
                active, total, previous, driver, type, typeLabel, breakdown.months.last(), format, empty, stack,
            )
            val maximum = active.firstOrNull()?.amount ?: 0L
            active.forEach { row ->
                key(row.node.category?.id) {
                    HorizontalDivider()
                    CategoryBranch(row, total, maximum, type, state.categories, stack, format, onOpen)
                }
            }
            if (resting.isNotEmpty()) {
                var open by rememberSaveable(type) { mutableStateOf(false) }
                HorizontalDivider()
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .clickable(role = Role.Button, onClick = { open = !open }),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val label = if (type == TransactionType.GASTO) R.string.categories_zero_expenses else R.string.categories_zero_income
                    Text(stringResource(label, resting.size), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    Icon(expansionIcon(open), null)
                }
                if (open) resting.forEach { row ->
                    key(row.node.category?.id) {
                        CategoryBranch(row, total, maximum, type, state.categories, stack, format, onOpen)
                    }
                }
            }
        }
    }
}

@Composable
private fun CategorySummary(
    active: List<CategoryRow>,
    total: Long,
    previous: Long,
    driver: CategoryRow?,
    type: TransactionType,
    typeLabel: String,
    month: YearMonth,
    format: (Long) -> String,
    empty: String,
    stack: Boolean,
) {
    val previousMonth = month.minusMonths(1).month.getDisplayName(TextStyle.FULL, categoryLocale)
    val notes: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(monthName(month), style = MaterialTheme.typography.titleLarge)
            CategoryChange(total, previous, type, format, previousMonth)
            driver?.let {
                Text(
                    stringResource(R.string.categories_change_driver, categoryName(it.node.category)),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
    val chart: @Composable (Modifier) -> Unit = { modifier ->
        DonutChart(
            slices = active.map { DonutSlice(categoryName(it.node.category), it.amount, categoryColor(it.node.category)) },
            centerLabel = typeLabel,
            formatValue = format,
            description = typeLabel,
            emptyText = empty,
            modifier = modifier,
            showLegend = false,
            centerValue = format(total),
            diameter = if (stack) 184.dp else 132.dp,
            selectable = false,
        )
    }
    val padding = Modifier.fillMaxWidth().padding(bottom = 16.dp)
    when {
        total == 0L -> Column(padding, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(empty, style = MaterialTheme.typography.bodyMedium)
            notes(Modifier)
        }
        stack -> Column(padding, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            chart(Modifier.fillMaxWidth())
            notes(Modifier)
        }
        else -> Row(padding, horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            chart(Modifier.width(132.dp))
            notes(Modifier.weight(1f))
        }
    }
}

@Composable
private fun CategoryBranch(
    row: CategoryRow,
    total: Long,
    maximum: Long,
    type: TransactionType,
    categories: List<Category>,
    stack: Boolean,
    format: (Long) -> String,
    onOpen: (String) -> Unit,
) {
    val name = categoryName(row.node.category)
    val id = row.node.category?.id ?: UNCATEGORIZED_CATEGORY_ID
    val children = remember(row.node, type) { row.node.childRows(type) }
    var open by rememberSaveable(id) { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        BreakdownRow(name, row, total, maximum, type, format, stack, Modifier.weight(1f), {
            CategoryIconBadge(row.node.category, categories, size = 34.dp)
        }) { onOpen(id) }
        if (children.isNotEmpty()) {
            IconButton(onClick = { open = !open }, modifier = Modifier.size(48.dp)) {
                val label = if (open) R.string.categories_collapse else R.string.categories_expand
                Icon(expansionIcon(open), stringResource(label, name))
            }
        } else {
            // Sin flecha se deja su hueco: todas las barras miden lo mismo y se pueden comparar.
            Spacer(Modifier.width(48.dp))
        }
    }
    if (open && children.isNotEmpty()) {
        val directLabel = stringResource(R.string.categories_direct)
        val direct = row.node.row(type, direct = true).takeIf { it.amount > 0L }
        val parts = (children + listOfNotNull(direct)).sortedByAmount {
            if (it === direct) directLabel else it.node.category?.name.orEmpty()
        }
        val partMaximum = parts.first().amount
        Column(Modifier.fillMaxWidth().padding(start = 42.dp, end = 48.dp, bottom = 6.dp)) {
            parts.forEach { part ->
                val isDirect = part === direct
                val category = part.node.category
                val partName = if (isDirect) directLabel else categoryName(category)
                val openPart = if (isDirect || category == null) null else ({ onOpen(category.id) })
                BreakdownRow(partName, part, row.amount, partMaximum, type, format, stack, onOpen = openPart)
            }
        }
    }
}

@Composable
private fun BreakdownRow(
    name: String,
    row: CategoryRow,
    total: Long,
    maximum: Long,
    type: TransactionType,
    format: (Long) -> String,
    stack: Boolean,
    modifier: Modifier = Modifier,
    badge: (@Composable () -> Unit)? = null,
    onOpen: (() -> Unit)? = null,
) {
    val action = if (onOpen == null) Modifier else Modifier.clickable(role = Role.Button, onClick = onOpen)
    Row(
        modifier.then(action).heightIn(min = 48.dp).padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        badge?.invoke()
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (stack) {
                Text(name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(format(row.amount), style = MaterialTheme.typography.titleSmall)
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(name, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(format(row.amount), style = MaterialTheme.typography.titleSmall)
                }
            }
            CategoryAmountBar(row.amount, maximum, categoryColor(row.node.category))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                CategoryChange(row.amount, row.previous, type, format, modifier = Modifier.weight(1f))
                Text(
                    stringResource(R.string.categories_percentage, categoryPercentage(row.amount, total)),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun CategoryChange(
    amount: Long,
    previous: Long,
    type: TransactionType,
    format: (Long) -> String,
    previousMonth: String? = null,
    modifier: Modifier = Modifier,
) {
    val difference = Math.subtractExact(amount, previous)
    val rising = difference > 0L
    val neutral = difference == 0L || previous == 0L
    val label = when {
        difference == 0L -> stringResource(R.string.categories_change_equal)
        previous == 0L -> stringResource(R.string.categories_change_new)
        else -> {
            val value = format(abs(difference))
            if (previousMonth == null) {
                stringResource(if (rising) R.string.categories_change_up else R.string.categories_change_down, value)
            } else {
                stringResource(
                    if (rising) R.string.categories_change_month_up else R.string.categories_change_month_down, value, previousMonth,
                )
            }
        }
    }
    val color = when {
        neutral -> MaterialTheme.colorScheme.onSurfaceVariant
        rising == (type == TransactionType.GASTO) -> MoneyColors.negative
        else -> MoneyColors.positive
    }
    Text(label, modifier, style = MaterialTheme.typography.bodySmall, color = color)
}

private fun expansionIcon(open: Boolean) = if (open) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown
