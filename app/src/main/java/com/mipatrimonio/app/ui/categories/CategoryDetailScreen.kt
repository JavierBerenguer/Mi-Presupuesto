package com.mipatrimonio.app.ui.categories

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mipatrimonio.app.R
import com.mipatrimonio.app.domain.calc.CategoryBreakdownNode
import com.mipatrimonio.app.domain.model.Category
import com.mipatrimonio.app.domain.model.Transaction
import com.mipatrimonio.app.domain.model.TransactionType
import com.mipatrimonio.app.ui.common.CategoryIconBadge
import com.mipatrimonio.app.ui.common.LoadingBox
import com.mipatrimonio.app.ui.common.appViewModel
import com.mipatrimonio.app.ui.common.charts.ChartPoint
import com.mipatrimonio.app.ui.common.charts.SimpleBarChart
import com.mipatrimonio.app.ui.common.formatDate
import com.mipatrimonio.app.ui.common.monthLabel
import com.mipatrimonio.app.ui.components.SectionCard
import com.mipatrimonio.app.ui.movements.investmentEntryTitle
import com.mipatrimonio.app.ui.movements.movementCategoryLabel
import com.mipatrimonio.app.ui.movements.movementEntryTitle
import com.mipatrimonio.app.ui.settings.CategoriesViewModel
import com.mipatrimonio.app.ui.settings.CategoryFormDialog
import java.time.YearMonth
import java.time.format.TextStyle

internal const val UNCATEGORIZED_CATEGORY_ID = "sin-categoria"

@Composable
internal fun CategoryDetailScreen(
    categoryId: String,
    month: YearMonth,
    type: TransactionType,
    onBack: () -> Unit,
    onOpenCategory: (String, YearMonth) -> Unit,
    onOpenEntry: (String) -> Unit,
    onOpenInvestment: (String) -> Unit,
    initialSelection: YearMonth = month,
    editViewModel: CategoriesViewModel = appViewModel { c -> CategoriesViewModel(c.ledger) },
    viewModel: CategoriesBreakdownViewModel = appViewModel { c ->
        CategoriesBreakdownViewModel(c.ledger, c.settings, c.sync, initialMonth = month)
    },
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val editState by editViewModel.uiState.collectAsStateWithLifecycle()
    val ready = state
    if (ready == null) {
        LoadingBox()
        return
    }

    val node = ready.breakdown.find(categoryId.takeUnless { it == UNCATEGORIZED_CATEGORY_ID })
    if (node == null) {
        LaunchedEffect(categoryId) { onBack() }
        return
    }

    var editing by rememberSaveable(categoryId) { mutableStateOf(false) }
    var selected by rememberSaveable(categoryId) { mutableStateOf(initialSelection) }
    CategoryDetailContent(
        state = ready,
        node = node,
        type = type,
        selected = selected,
        onSelectMonth = { selected = it },
        onEdit = {
            editViewModel.clearFormError()
            editing = true
        },
        onOpenCategory = { onOpenCategory(it, selected) },
        onOpenEntry = onOpenEntry,
        onOpenInvestment = onOpenInvestment,
    )
    val category = node.category
    if (editing && category != null && !category.archived) {
        CategoryFormDialog(
            category = category,
            categories = ready.categories,
            error = editState.formError,
            onDismiss = {
                editViewModel.clearFormError()
                editing = false
            },
            onSave = { name, parentId, color, icon ->
                editViewModel.saveCategory(category, name, parentId, color, icon) { editing = false }
            },
        )
    }
}

@Composable
internal fun CategoryDetailContent(
    state: CategoriesBreakdownState,
    node: CategoryBreakdownNode,
    type: TransactionType,
    selected: YearMonth = state.breakdown.months.last(),
    onSelectMonth: (YearMonth) -> Unit = {},
    onEdit: () -> Unit = {},
    onOpenCategory: (String) -> Unit = {},
    onOpenEntry: (String) -> Unit = {},
    onOpenInvestment: (String) -> Unit = {},
) {
    val months = state.breakdown.months
    val monthIndex = months.indexOf(selected).takeIf { it >= 0 } ?: months.lastIndex
    val month = months[monthIndex]
    val amount = node.months[monthIndex].totalMinor(type)
    val formatAmount = categoryAmountFormat(state)
    val subcategories = remember(node, type, monthIndex) { detailSubcategories(node, type, monthIndex) }
    val entries = remember(node, type, month) { detailEntries(node, type, month) }
    val categories = remember(state.categories) { state.categories.associateBy(Category::id) }
    val accounts = remember(state.accounts) { state.accounts.associateBy { it.id } }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 88.dp),
    ) {
        item {
            CategoryDetailHeader(
                category = node.category,
                categories = state.categories,
                amountInMonth = stringResource(R.string.categories_detail_amount, formatAmount(amount), fullMonthLabel(month)),
                onEdit = onEdit,
            )
        }
        item {
            CategoryHistory(
                node = node,
                type = type,
                months = months,
                selectedIndex = monthIndex,
                onSelectMonth = onSelectMonth,
                formatAmount = formatAmount,
                currency = state.baseCurrency,
            )
        }
        if (subcategories.isNotEmpty()) {
            item { DetailHeading(stringResource(R.string.categories_detail_subcategories)) }
            itemsIndexed(subcategories, key = { _, (category, _) -> "category:${category?.id}" }) { index, (category, subtotal) ->
                if (index != 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                DetailSubcategoryRow(category, node.category, subtotal, amount, formatAmount, onOpenCategory)
            }
        }
        item { DetailHeading(stringResource(R.string.categories_detail_entries, fullMonthLabel(month))) }
        if (entries.isEmpty()) {
            item {
                Text(
                    stringResource(R.string.mov_no_movements_month),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        itemsIndexed(entries, key = { _, entry -> "entry:${entry.id}" }) { index, entry ->
            if (index != 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            val investmentId = entry.takeIf { it.investmentKind != null }?.id?.removePrefix("inversion:")
            val investment = investmentId?.let(state.investmentMovements::get)
            val title = if (investment == null) {
                movementEntryTitle(entry, movementCategoryLabel(entry, categories))
            } else {
                val product = state.investmentProducts[investment.productoId]
                investmentEntryTitle(investment.tipo, product?.tipo, product?.nombre.orEmpty())
            }
            val account = accounts[entry.accountId]?.name ?: stringResource(R.string.mov_unknown_account)
            DetailEntryRow(entry, title, account, formatAmount(entry.amountMinor)) {
                if (investmentId == null) onOpenEntry(entry.id) else onOpenInvestment(investmentId)
            }
        }
    }
}

@Composable
private fun CategoryDetailHeader(
    category: Category?,
    categories: List<Category>,
    amountInMonth: String,
    onEdit: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            CategoryIconBadge(category, categories)
            Text(
                categoryName(category),
                modifier = Modifier.weight(1f).semantics { heading() },
                style = MaterialTheme.typography.headlineMedium,
            )
            if (category != null && !category.archived) {
                TextButton(onClick = onEdit, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.common_edit))
                }
            }
        }
        Text(amountInMonth, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun CategoryHistory(
    node: CategoryBreakdownNode,
    type: TransactionType,
    months: List<YearMonth>,
    selectedIndex: Int,
    onSelectMonth: (YearMonth) -> Unit,
    formatAmount: (Long) -> String,
    currency: String,
) {
    val values = remember(node, months, type) { node.months.map { it.totalMinor(type) } }
    val points = remember(months, values) {
        months.zip(values) { month, amount -> ChartPoint(monthLabel(month), amount) }
    }
    val average = remember(values, currency) { categoryMonthlyAverage(values, currency) }
    val valuePattern = stringResource(R.string.categories_chart_value)
    SectionCard {
        Text(
            stringResource(R.string.categories_detail_last_months),
            modifier = Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleLarge,
        )
        Text(
            stringResource(R.string.categories_detail_average, formatAmount(average)),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        SimpleBarChart(
            points = points,
            describeValue = { valuePattern.format(it.label, formatAmount(it.value)) },
            mean = average,
            highlightedIndex = selectedIndex,
            color = categoryColor(node.category),
            onSelect = { onSelectMonth(months[it]) },
        )
    }
}

@Composable
private fun DetailHeading(title: String) {
    Text(
        title,
        modifier = Modifier.padding(top = 24.dp, bottom = 8.dp).semantics { heading() },
        style = MaterialTheme.typography.titleLarge,
    )
}

@Composable
private fun DetailSubcategoryRow(
    category: Category?,
    parent: Category?,
    amount: Long,
    categoryTotal: Long,
    formatAmount: (Long) -> String,
    onOpenCategory: (String) -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .then(if (category == null) Modifier else Modifier.clickable(role = Role.Button) { onOpenCategory(category.id) })
            .padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        DetailAmountLine(category?.name ?: stringResource(R.string.categories_direct), formatAmount(amount))
        CategoryAmountBar(amount, categoryTotal, categoryColor(category ?: parent))
    }
}

@Composable
private fun DetailEntryRow(entry: Transaction, title: String, account: String, amount: String, onOpen: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClick = onOpen)
            .padding(vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(formatDate(entry.date), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
        DetailAmountLine(title, amount)
        Text(account, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun DetailAmountLine(title: String, amount: String) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val style = MaterialTheme.typography.titleSmall
        if (maxWidth < 280.dp || LocalDensity.current.fontScale >= 1.2f) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = style)
                Text(amount, style = style)
            }
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(title, modifier = Modifier.weight(1f), style = style)
                Text(amount, style = style)
            }
        }
    }
}

@Composable
private fun fullMonthLabel(month: YearMonth): String = stringResource(
    R.string.categories_detail_month,
    month.month.getDisplayName(TextStyle.FULL, categoryLocale),
    month.year,
)

