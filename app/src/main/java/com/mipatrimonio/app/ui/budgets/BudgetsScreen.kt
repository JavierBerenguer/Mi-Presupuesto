package com.mipatrimonio.app.ui.budgets

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.PieChart
import androidx.compose.material3.Button
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.activity.compose.BackHandler
import com.mipatrimonio.app.R
import com.mipatrimonio.app.domain.calc.BudgetCalculator
import com.mipatrimonio.app.domain.calc.BudgetStatus
import com.mipatrimonio.app.domain.model.Budget
import com.mipatrimonio.app.domain.model.BudgetPeriod
import com.mipatrimonio.app.domain.model.Category
import com.mipatrimonio.app.domain.model.MoneyMath
import com.mipatrimonio.app.domain.model.TransactionType
import com.mipatrimonio.app.domain.model.Transaction
import com.mipatrimonio.app.ui.common.label
import com.mipatrimonio.app.ui.common.AmountField
import com.mipatrimonio.app.ui.common.ConfirmDialog
import com.mipatrimonio.app.ui.common.CategoryIconBadge
import com.mipatrimonio.app.ui.common.DateField
import com.mipatrimonio.app.ui.common.DropdownField
import com.mipatrimonio.app.ui.common.EmptyState
import com.mipatrimonio.app.ui.common.LoadingBox
import com.mipatrimonio.app.ui.common.appViewModel
import com.mipatrimonio.app.ui.common.formatDate
import com.mipatrimonio.app.ui.components.ProgressBar
import com.mipatrimonio.app.ui.components.AmountText
import com.mipatrimonio.app.ui.components.AmountKind
import com.mipatrimonio.app.ui.components.SectionCard
import com.mipatrimonio.app.ui.movements.categoryPath
import java.time.YearMonth

private enum class BudgetPage { List, Form, Categories, Detail }

@Composable
fun BudgetsScreen(
    viewModel: BudgetsViewModel = appViewModel { c -> BudgetsViewModel(c.ledger, c.settings, sync = c.sync) },
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var page by rememberSaveable { mutableStateOf(BudgetPage.List) }
    var detailId by rememberSaveable { mutableStateOf<String?>(null) }
    if (state.loading) return LoadingBox()
    val back: () -> Unit = {
        page = if (page == BudgetPage.Categories) BudgetPage.Form else BudgetPage.List
    }
    BackHandler(enabled = page != BudgetPage.List, onBack = back)
    val draft = viewModel.draft
    val savedRules = state.budgets.find { it.id == draft?.id }?.categoryRules.orEmpty()
    val offered = remember(state.categories, savedRules) {
        offeredBudgetCategories(state.categories, savedRules)
    }
    when (page) {
        BudgetPage.List -> BudgetList(
            state = state,
            onPrevious = viewModel::previousMonth,
            onNext = viewModel::nextMonth,
            onNew = { viewModel.startDraft(null); page = BudgetPage.Form },
            onOpen = { detailId = it.id; page = BudgetPage.Detail },
        )
        BudgetPage.Form -> draft?.let {
            BudgetForm(
                draft = draft,
                onDraftChange = viewModel::updateDraft,
                categories = offered,
                onBack = back,
                onCategories = { viewModel.startCategories(); page = BudgetPage.Categories },
                onSave = { result -> viewModel.save(draft, result) },
            )
        } ?: run { page = BudgetPage.List }
        BudgetPage.Categories -> draft?.let {
            BudgetCategoryPicker(
                categories = state.categories,
                rules = viewModel.pendingRules,
                offered = offered,
                onRulesChange = viewModel::updatePendingRules,
                onBack = back,
                onDone = { viewModel.applyCategories(); page = BudgetPage.Form },
            )
        } ?: run { page = BudgetPage.List }
        BudgetPage.Detail -> state.budgets.find { it.id == detailId }?.let { budget ->
            val copyName = stringResource(R.string.pres_copy_name, budget.name)
            BudgetDetail(
                budget = budget,
                state = state,
                onBack = back,
                onEdit = { viewModel.startDraft(budget); page = BudgetPage.Form },
                onDuplicate = { viewModel.startDraft(budget, copyName); page = BudgetPage.Form },
                onArchive = { viewModel.setArchived(budget, true); page = BudgetPage.List },
                onDelete = { viewModel.delete(budget); page = BudgetPage.List },
            )
        } ?: run { page = BudgetPage.List }
    }
}

@Composable
private fun BudgetList(
    state: BudgetsUiState,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onNew: () -> Unit,
    onOpen: (Budget) -> Unit,
) {
    val globals = state.statuses.filter { it.budget.categoryRules.isEmpty() }
    val categorized = sortStatuses(state.statuses.filter { it.budget.categoryRules.isNotEmpty() }) { "" }
    Box(Modifier.fillMaxSize().statusBarsPadding()) {
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Text(stringResource(R.string.pres_title), style = MaterialTheme.typography.headlineLarge)
                MonthPicker(state.selectedMonth.toString(), onPrevious, onNext)
            }
            if (globals.isNotEmpty()) {
                item { Text(stringResource(R.string.pres_global_summary), style = MaterialTheme.typography.titleMedium) }
                items(globals, key = { it.budget.id }) { BudgetCard(it, state, onOpen) }
            }
            if (categorized.isNotEmpty()) {
                item { Text(stringResource(R.string.pres_by_category), style = MaterialTheme.typography.titleMedium) }
                items(categorized, key = { it.budget.id }) { BudgetCard(it, state, onOpen) }
            }
            if (state.statuses.isEmpty()) {
                item {
                    EmptyState(
                        Icons.Default.PieChart,
                        stringResource(R.string.pres_empty_detailed),
                        actionLabel = stringResource(R.string.pres_create),
                        onAction = onNew,
                    )
                }
            }
        }
        FloatingActionButton(onNew, Modifier.align(Alignment.BottomEnd).padding(16.dp)) {
            Icon(Icons.Default.Add, stringResource(R.string.pres_create))
        }
    }
}

@Composable
private fun MonthPicker(label: String, previous: () -> Unit, next: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        TextButton(previous) { Text(stringResource(R.string.pres_previous_month)) }
        Text(formatDate(YearMonth.parse(label).atDay(1)), style = MaterialTheme.typography.titleMedium)
        TextButton(next) { Text(stringResource(R.string.pres_next_month)) }
    }
}

@Composable
private fun BudgetCard(status: BudgetStatus, state: BudgetsUiState, onOpen: (Budget) -> Unit) {
    val budget = status.budget
    val warning = usesExpenseWarning(status)
    val amount = if (state.hideAmounts) stringResource(R.string.common_hidden_amount)
    else MoneyMath.format(kotlin.math.abs(status.remainingMinor), budget.currency)
    SectionCard(Modifier.clickable { onOpen(budget) }) {
        Text(budget.name, style = MaterialTheme.typography.titleLarge)
        Text(periodLabel(budget.period))
        Text(stringResource(R.string.pres_date_range, formatDate(budget.startDate), budget.endDate?.let(::formatDate) ?: stringResource(R.string.pres_no_end)))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            budget.categoryRules.take(4).mapNotNull { rule -> state.categories.find { it.id == rule.categoryId } }.forEach {
                CategoryIconBadge(it, state.categories, size = 28.dp)
            }
            Text(categorySummary(budget, state.categories), modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (budget.categoryRules.isEmpty()) Text(stringResource(R.string.pres_all_categories_hint), style = MaterialTheme.typography.bodySmall)
        ProgressBar((status.percentage.coerceAtMost(100) / 100f), progressColor = if (warning) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(stringResource(if (status.remainingMinor < 0) R.string.pres_over_by else R.string.pres_left, amount), color = if (warning) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
            Text(stringResource(R.string.pres_percent_short, status.percentage))
        }
        if (warning) Text(stringResource(R.string.pres_threshold_reached, budget.alertThresholdPct), color = MaterialTheme.colorScheme.error)
        if (status.spentMinor < 0L) Text(stringResource(R.string.pres_net_negative))
        if (status.excludedCount > 0) Text(pluralStringResource(R.plurals.pres_excluded, status.excludedCount, status.excludedCount))
    }
}

@Composable
private fun BudgetForm(
    draft: BudgetDraft,
    onDraftChange: (BudgetDraft) -> Unit,
    categories: List<Category>,
    onBack: () -> Unit,
    onCategories: () -> Unit,
    onSave: ((BudgetSaveResult) -> Unit) -> Unit,
) {
    var error by rememberSaveable { mutableStateOf<Int?>(null) }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        PageHeader(stringResource(if (draft.id == null) R.string.pres_new else R.string.pres_edit), onBack)
        LazyColumn(
            Modifier.weight(1f),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { OutlinedTextField(draft.name, { onDraftChange(draft.copy(name = it)) }, label = { Text(stringResource(R.string.pres_name)) }, modifier = Modifier.fillMaxWidth(), singleLine = true) }
            item { AmountField(stringResource(R.string.pres_amount), draft.amount, { onDraftChange(draft.copy(amount = it)) }, suffix = draft.currency) }
            item { DropdownField(stringResource(R.string.pres_periodicity), BudgetPeriod.entries, draft.period, { periodLabel(it) }, { it?.let { p -> onDraftChange(draft.copy(period = p)) } }) }
            item { DateField(stringResource(R.string.pres_from), draft.startDate, { onDraftChange(draft.copy(startDate = it)) }) }
            item {
                Column {
                    draft.endDate?.let { date -> DateField(stringResource(R.string.pres_until), date, { onDraftChange(draft.copy(endDate = it)) }) }
                    TextButton({ onDraftChange(draft.copy(endDate = draft.endDate?.let { null } ?: draft.startDate)) }) {
                        Text(stringResource(if (draft.endDate == null) R.string.pres_add_end else R.string.pres_remove_end))
                    }
                }
            }
            item {
                SectionCard(Modifier.clickable(onClick = onCategories)) {
                    Text(stringResource(R.string.pres_categories), style = MaterialTheme.typography.labelLarge)
                    if (draft.needsCategories) {
                        Text(stringResource(R.string.pres_categories_unavailable), color = MaterialTheme.colorScheme.error)
                    } else {
                        Text(budgetSelectionLabel(categories, draft.categoryRules))
                    }
                }
            }
            item { Text(stringResource(R.string.pres_income_explanation), style = MaterialTheme.typography.bodySmall) }
            item {
                OutlinedTextField(
                    draft.alertThresholdPct.toString(),
                    { value -> value.toIntOrNull()?.let { onDraftChange(draft.copy(alertThresholdPct = it)) } },
                    label = { Text(stringResource(R.string.pres_alert_at)) }, suffix = { Text(stringResource(R.string.pres_percent_symbol)) },
                    modifier = Modifier.fillMaxWidth(), singleLine = true,
                )
            }
            error?.let { item { Text(stringResource(it), color = MaterialTheme.colorScheme.error) } }
        }
        Button(
            enabled = !draft.needsCategories,
            onClick = {
                onSave { result ->
                    error = result.errorResource()
                    if (result == BudgetSaveResult.Success) onBack()
                }
            },
            modifier = Modifier.fillMaxWidth().padding(16.dp).heightIn(min = 48.dp),
        ) { Text(stringResource(R.string.common_save)) }
    }
}

@Composable
private fun BudgetDetail(
    budget: Budget,
    state: BudgetsUiState,
    onBack: () -> Unit,
    onEdit: () -> Unit,
    onDuplicate: () -> Unit,
    onArchive: () -> Unit,
    onDelete: () -> Unit,
) {
    var confirmArchive by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val current = BudgetCalculator.status(
        budget, state.transactions, state.categories, state.selectedMonth.atDay(1), state.today,
    )
    val history = BudgetCalculator.recentWindows(budget, current.range.endInclusive, 6).map { range ->
        BudgetCalculator.statusForRange(budget, state.transactions, state.categories, range, state.today)
    }
    val matching = current.included
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        PageHeader(budget.name, onBack)
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 88.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item { BudgetCard(current, state) {} }
            item { Text(stringResource(R.string.pres_history), style = MaterialTheme.typography.titleMedium) }
            items(history) { status ->
                SectionCard {
                    Text(stringResource(R.string.pres_window, formatDate(status.range.start), formatDate(status.range.endInclusive)))
                    ProgressBar(status.percentage.coerceAtMost(100) / 100f, progressColor = if (usesExpenseWarning(status)) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
                    Text(stringResource(R.string.pres_amount_of, displayAmount(status.spentMinor, budget.currency, state.hideAmounts), displayAmount(budget.limitMinor, budget.currency, state.hideAmounts)))
                }
            }
            item { Text(stringResource(R.string.pres_computed_transactions), style = MaterialTheme.typography.titleMedium) }
            if (matching.isEmpty()) item { Text(stringResource(R.string.pres_no_transactions)) }
            items(matching, key = { it.id }) { transaction ->
                IncludedMovementRow(transaction, state.categories, state.hideAmounts)
            }
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onEdit) { Text(stringResource(R.string.common_edit)) }
                    TextButton(onDuplicate) { Text(stringResource(R.string.pres_duplicate)) }
                    TextButton({ confirmArchive = true }) { Text(stringResource(R.string.pres_archive)) }
                    TextButton({ confirmDelete = true }) { Text(stringResource(R.string.common_delete)) }
                }
            }
        }
    }
    if (confirmArchive) ConfirmDialog(
        stringResource(R.string.pres_archive_title), stringResource(R.string.pres_archive_text, budget.name),
        onArchive, { confirmArchive = false }, stringResource(R.string.pres_archive),
    )
    if (confirmDelete) ConfirmDialog(
        stringResource(R.string.pres_delete_title), stringResource(R.string.pres_delete_text, budget.name),
        onDelete, { confirmDelete = false },
    )
}

@Composable
private fun IncludedMovementRow(transaction: Transaction, categories: List<Category>, hideAmounts: Boolean) {
    val category = categories.find { it.id == transaction.categoryId }
    val expense = transaction.type == TransactionType.GASTO
    SectionCard {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            CategoryIconBadge(category, categories, size = 36.dp)
            Column(Modifier.weight(1f)) {
                Text(movementTitle(transaction), maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    category?.let { categoryPath(it, categories) } ?: stringResource(R.string.pres_no_category),
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(formatDate(transaction.date), style = MaterialTheme.typography.bodySmall)
            }
            if (hideAmounts) {
                Text(stringResource(R.string.common_hidden_amount))
            } else {
                AmountText(
                    transaction.amountMinor, transaction.currency,
                    if (expense) AmountKind.EXPENSE else AmountKind.INCOME,
                    style = MaterialTheme.typography.titleSmall,
                )
            }
        }
    }
}

@Composable
private fun movementTitle(transaction: Transaction): String {
    val kind = transaction.investmentKind ?: return transaction.description
        .ifBlank { transaction.merchant }
        .ifBlank { stringResource(if (transaction.type == TransactionType.GASTO) R.string.pres_expense else R.string.pres_income) }
    val operation = kind.label()
    return if (transaction.description.isBlank()) operation
    else stringResource(R.string.mov_investment_title, operation, transaction.description)
}

@Composable
private fun PageHeader(title: String, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.common_back)) }
        Text(title, style = MaterialTheme.typography.headlineSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun periodLabel(period: BudgetPeriod): String = stringResource(
    when (period) {
        BudgetPeriod.SEMANAL -> R.string.pres_period_weekly
        BudgetPeriod.MENSUAL -> R.string.pres_period_monthly
        BudgetPeriod.TRIMESTRAL -> R.string.pres_period_quarterly
        BudgetPeriod.SEMESTRAL -> R.string.pres_period_half_yearly
        BudgetPeriod.ANUAL -> R.string.pres_period_yearly
        BudgetPeriod.UNICO -> R.string.pres_period_once
    },
)

@Composable
private fun categorySummary(budget: Budget, categories: List<Category>): String {
    if (budget.categoryRules.isEmpty()) return stringResource(R.string.pres_all_categories)
    val byId = categories.associateBy(Category::id)
    val archivedLabel = stringResource(R.string.pres_archived_category)
    val allSuffix = stringResource(R.string.pres_all_suffix)
    return budget.categoryRules.joinToString { rule ->
        val name = byId[rule.categoryId]?.name ?: archivedLabel
        if (rule.includeSubcategories && categories.any { it.parentId == rule.categoryId }) "$name $allSuffix" else name
    }
}

@Composable
private fun displayAmount(minor: Long, currency: String, hidden: Boolean): String =
    if (hidden) stringResource(R.string.common_hidden_amount) else MoneyMath.format(minor, currency)

private fun BudgetSaveResult.errorResource(): Int? = when (this) {
    BudgetSaveResult.Success -> null
    BudgetSaveResult.InvalidName -> R.string.pres_error_name
    BudgetSaveResult.InvalidLimit -> R.string.pres_error_limit
    BudgetSaveResult.InvalidDates -> R.string.pres_error_dates
    BudgetSaveResult.MissingUniqueEnd -> R.string.pres_error_unique_end
    BudgetSaveResult.InvalidThreshold -> R.string.pres_error_threshold
    BudgetSaveResult.MissingCategories -> R.string.pres_categories_unavailable
    BudgetSaveResult.ArchivedCategory -> R.string.pres_error_archived
    BudgetSaveResult.Duplicate -> R.string.pres_error_duplicate
    is BudgetSaveResult.Failure -> R.string.pres_error_save
}
