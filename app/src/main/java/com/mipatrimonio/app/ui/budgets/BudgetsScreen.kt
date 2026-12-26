package com.mipatrimonio.app.ui.budgets

import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.PieChart
import androidx.compose.material3.Button
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.activity.compose.BackHandler
import com.mipatrimonio.app.R
import com.mipatrimonio.app.domain.calc.BudgetCalculator
import com.mipatrimonio.app.domain.calc.BudgetStatus
import com.mipatrimonio.app.domain.calc.BudgetLevel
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
import com.mipatrimonio.app.ui.common.compactAmount
import com.mipatrimonio.app.ui.components.ProgressBar
import com.mipatrimonio.app.ui.components.AmountText
import com.mipatrimonio.app.ui.components.AmountKind
import com.mipatrimonio.app.ui.components.SectionCard
import com.mipatrimonio.app.ui.components.MainAmount
import com.mipatrimonio.app.ui.components.RoundHeaderButton
import com.mipatrimonio.app.ui.movements.categoryPath
import com.mipatrimonio.app.ui.theme.extras
import java.time.format.DateTimeFormatter
import java.time.YearMonth
import java.math.BigDecimal
import java.math.MathContext
import java.util.Locale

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
                hideAmounts = state.hideAmounts,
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
internal fun BudgetList(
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
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.pres_title), style = MaterialTheme.typography.headlineLarge)
                    MonthPicker(state.selectedMonth, onPrevious, onNext)
                }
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
        FloatingActionButton(
            onNew, Modifier.align(Alignment.BottomEnd).padding(16.dp).size(60.dp),
            shape = RoundedCornerShape(20.dp),
        ) {
            Icon(Icons.Default.Add, stringResource(R.string.pres_create))
        }
    }
}

@Composable
internal fun MonthPicker(
    month: YearMonth,
    previous: () -> Unit,
    next: () -> Unit,
    hasPrevious: Boolean = true,
    hasNext: Boolean = true,
) {
    val locale = Locale.forLanguageTag("es-ES")
    val label = month.format(DateTimeFormatter.ofPattern("MMMM yyyy", locale))
        .replaceFirstChar { it.titlecase(locale) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        RoundHeaderButton(previous, enabled = hasPrevious) { Icon(Icons.Default.KeyboardArrowLeft, stringResource(R.string.pres_previous_month)) }
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        RoundHeaderButton(next, enabled = hasNext) { Icon(Icons.Default.KeyboardArrowRight, stringResource(R.string.pres_next_month)) }
    }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun BudgetCard(status: BudgetStatus, state: BudgetsUiState, onOpen: (Budget) -> Unit) {
    val budget = status.budget
    SectionCard(Modifier.clickable { onOpen(budget) }) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(budget.name, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            if (!state.hideAmounts) Text(stringResource(R.string.pres_percent_short, status.percentage), color = budgetColor(status))
        }
        BudgetProgress(status, state.hideAmounts)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.pres_spent, displayAmount(status.spentMinor, budget.currency, state.hideAmounts)))
            Text(stringResource(R.string.pres_of_limit, displayAmount(budget.limitMinor, budget.currency, state.hideAmounts)), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        RemainingText(status, state.hideAmounts)
        BudgetMetadata(status, state)
    }
}

@Composable
private fun budgetColor(status: BudgetStatus) = when (status.level) {
    BudgetLevel.SUPERADO -> MaterialTheme.colorScheme.error
    BudgetLevel.AVISO -> MaterialTheme.extras.chartAccent
    BudgetLevel.NORMAL -> MaterialTheme.colorScheme.primary
}

@Composable
private fun BudgetProgress(status: BudgetStatus, hidden: Boolean) {
    if (!hidden) ProgressBar(status.percentage / 100f, progressColor = budgetColor(status))
}

@Composable
private fun RemainingText(status: BudgetStatus, hidden: Boolean) {
    val amount = displayAmount(kotlin.math.abs(status.remainingMinor), status.budget.currency, hidden)
    Text(stringResource(if (status.remainingMinor < 0) R.string.pres_over_by else R.string.pres_left, amount), color = budgetColor(status))
}

@Composable
private fun BudgetMetadata(status: BudgetStatus, state: BudgetsUiState, showPeriod: Boolean = true) {
    val budget = status.budget
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant
    val end = budget.endDate?.let(::formatDate) ?: stringResource(R.string.pres_no_end)
    Text(
        if (showPeriod) stringResource(R.string.pres_period_dates, periodLabel(budget.period), formatDate(budget.startDate), end)
        else stringResource(R.string.pres_date_range, formatDate(budget.startDate), end),
        style = MaterialTheme.typography.bodySmall, color = secondary,
    )
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        budget.categoryRules.take(4).mapNotNull { rule -> state.categories.find { it.id == rule.categoryId } }.forEach {
            CategoryIconBadge(it, state.categories, size = 28.dp)
        }
        Text(categorySummary(budget, state.categories), modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = secondary)
    }
    if (budget.categoryRules.isEmpty()) Text(stringResource(if (state.hideAmounts) R.string.pres_all_categories_hint_hidden else R.string.pres_all_categories_hint), style = MaterialTheme.typography.bodySmall, color = secondary)
    if (usesExpenseWarning(status)) {
        Text(stringResource(R.string.pres_threshold_reached, budget.alertThresholdPct), color = budgetColor(status), style = MaterialTheme.typography.bodySmall)
    } else if (!showPeriod) {
        Text(stringResource(R.string.pres_threshold_value, budget.alertThresholdPct), color = secondary, style = MaterialTheme.typography.bodySmall)
    }
    if (status.spentMinor < 0L) Text(stringResource(R.string.pres_net_negative))
    if (status.excludedCount > 0) Text(pluralStringResource(R.plurals.pres_excluded, status.excludedCount, status.excludedCount))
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
            item {
                SectionCard {
                    OutlinedTextField(draft.name, { onDraftChange(draft.copy(name = it)) }, label = { Text(stringResource(R.string.pres_name)) }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                    AmountField(stringResource(R.string.pres_amount), draft.amount, { onDraftChange(draft.copy(amount = it)) }, suffix = draft.currency)
                }
            }
            item {
                SectionCard {
                    DropdownField(stringResource(R.string.pres_periodicity), BudgetPeriod.entries, draft.period, { periodLabel(it) }, { it?.let { p -> onDraftChange(draft.copy(period = p)) } })
                    DateField(stringResource(R.string.pres_from), draft.startDate, { onDraftChange(draft.copy(startDate = it)) })
                    draft.endDate?.let { date -> DateField(stringResource(R.string.pres_until), date, { onDraftChange(draft.copy(endDate = it)) }) }
                    TextButton({ onDraftChange(draft.copy(endDate = draft.endDate?.let { null } ?: draft.startDate)) }, Modifier.heightIn(min = 48.dp)) {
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
                SectionCard {
                    OutlinedTextField(
                        draft.alertThresholdPct.toString(),
                        { value -> value.toIntOrNull()?.let { onDraftChange(draft.copy(alertThresholdPct = it)) } },
                        label = { Text(stringResource(R.string.pres_alert_at)) }, suffix = { Text(stringResource(R.string.pres_percent_symbol)) },
                        modifier = Modifier.fillMaxWidth(), singleLine = true,
                    )
                }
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

private const val MOVEMENTS_STEP = 30

@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun BudgetDetail(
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
    val current = state.statuses.firstOrNull { it.budget.id == budget.id } ?: BudgetCalculator.status(
        budget, state.transactions, state.categories, state.selectedMonth.atDay(1), state.today,
    )
    val history = state.historyByBudgetId[budget.id].orEmpty()
    val matching = current.included
    var shown by rememberSaveable(budget.id, state.selectedMonth.toString()) { mutableStateOf(MOVEMENTS_STEP) }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        PageHeader(budget.name, onBack, onEdit)
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 88.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item { BudgetOverview(current, state) }
            if (budget.period != BudgetPeriod.UNICO && history.isNotEmpty()) item {
                BudgetHistory(history, state.hideAmounts)
            }
            item {
                SectionCard(title = stringResource(R.string.pres_computed_transactions)) {
                    if (matching.isEmpty()) Text(stringResource(R.string.pres_no_transactions))
                    matching.take(shown).forEach { transaction ->
                        HorizontalDivider(color = MaterialTheme.colorScheme.outline)
                        IncludedMovementRow(transaction, state.categories, state.hideAmounts)
                    }
                    // Un presupuesto anual puede tener cientos: se añaden por tandas para no dibujarlos de golpe.
                    if (matching.size > shown) TextButton({ shown += MOVEMENTS_STEP }, Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.pres_show_more, matching.size - shown))
                    }
                }
            }
            item {
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onDuplicate, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.pres_duplicate)) }
                    TextButton({ confirmArchive = true }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.pres_archive)) }
                    TextButton({ confirmDelete = true }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.common_delete)) }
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BudgetOverview(status: BudgetStatus, state: BudgetsUiState) {
    val budget = status.budget
    val outgoing = status.included.filter { it.type == TransactionType.GASTO }.sumOf { it.amountMinor }
    val incoming = status.included.filter { it.type != TransactionType.GASTO }.sumOf { it.amountMinor }
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant
    SectionCard {
        Text(
            stringResource(R.string.pres_period_dates, periodLabel(budget.period), formatDate(status.range.start), formatDate(status.range.endInclusive)),
            color = secondary,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            MainAmount(displayAmount(status.spentMinor, budget.currency, state.hideAmounts))
            Text(stringResource(R.string.pres_of_limit, displayAmount(budget.limitMinor, budget.currency, state.hideAmounts)), Modifier.align(Alignment.CenterVertically), color = secondary)
        }
        BudgetProgress(status, state.hideAmounts)
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            RemainingText(status, state.hideAmounts)
            if (!state.hideAmounts) Text(stringResource(R.string.pres_percent_short, status.percentage), color = secondary)
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outline)
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(stringResource(R.string.pres_outgoing, displayAmount(outgoing, budget.currency, state.hideAmounts)), style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.pres_incoming, displayAmount(incoming, budget.currency, state.hideAmounts)), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyMedium)
        }
        BudgetMetadata(status, state, showPeriod = false)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BudgetHistory(history: List<BudgetStatus>, hidden: Boolean) {
    val budget = history.last().budget
    val monthly = budget.period == BudgetPeriod.MENSUAL
    val pattern = when (budget.period) {
        BudgetPeriod.MENSUAL -> "MMM"
        BudgetPeriod.TRIMESTRAL, BudgetPeriod.SEMESTRAL -> "MMM yy"
        BudgetPeriod.ANUAL -> "yyyy"
        BudgetPeriod.SEMANAL, BudgetPeriod.UNICO -> "d/M"
    }
    SectionCard {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(stringResource(if (monthly) R.string.pres_history_months else R.string.pres_history_periods), style = MaterialTheme.typography.titleLarge.copy(fontSize = 18.sp))
            Text(
                stringResource(R.string.pres_history_limit, displayAmount(budget.limitMinor, budget.currency, hidden)),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        if (hidden) {
            Text(stringResource(R.string.common_hidden_amount))
        } else {
            val maximum = maxOf(1L, budget.limitMinor, history.maxOf { it.spentMinor })
            fun fraction(amount: Long): Float = BigDecimal.valueOf(amount.coerceAtLeast(0))
                .divide(BigDecimal.valueOf(maximum), MathContext.DECIMAL32).toFloat()
            val limitFraction = fraction(budget.limitMinor)
            val warning = MaterialTheme.extras.chartAccent
            Row(
                Modifier.fillMaxWidth().heightIn(min = 116.dp).drawBehind {
                    val y = size.height - 82.dp.toPx() * limitFraction
                    drawLine(warning, Offset(0f, y), Offset(size.width, y), strokeWidth = 1.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 5.dp.toPx())))
                },
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                history.forEachIndexed { index, status ->
                    val accessible = stringResource(R.string.pres_history_accessible,
                        formatDate(status.range.start), formatDate(status.range.endInclusive),
                        MoneyMath.format(status.spentMinor, budget.currency), stringResource(R.string.pres_percent_short, status.percentage))
                    val barHeight = (82 * fraction(status.spentMinor)).dp
                    val color = when {
                        status.level == BudgetLevel.SUPERADO -> MaterialTheme.colorScheme.error
                        index == history.lastIndex -> MaterialTheme.colorScheme.primary
                        else -> MaterialTheme.extras.chartSecondary.copy(alpha = 0.8f)
                    }
                    Column(
                        Modifier.weight(1f).clearAndSetSemantics { contentDescription = accessible },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(compactAmount(status.spentMinor, budget.currency), style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center)
                        Box(Modifier.fillMaxWidth(0.8f).height(maxOf(2.dp, barHeight)).background(color, RoundedCornerShape(6.dp)))
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                history.forEach { status ->
                    val label = status.range.start.format(DateTimeFormatter.ofPattern(pattern, Locale.forLanguageTag("es-ES"))).replace(".", "")
                    Text(label, Modifier.weight(1f), style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun IncludedMovementRow(transaction: Transaction, categories: List<Category>, hideAmounts: Boolean) {
    val category = categories.find { it.id == transaction.categoryId }
    val expense = transaction.type == TransactionType.GASTO
    BoxWithConstraints {
        val amountWidth = maxWidth * 0.45f
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            CategoryIconBadge(category, categories, size = 36.dp)
            Column(Modifier.weight(1f)) {
                Text(movementTitle(transaction), style = MaterialTheme.typography.titleSmall)
                Text(
                    stringResource(R.string.pres_movement_metadata, category?.let { categoryPath(it, categories) } ?: stringResource(R.string.pres_no_category), formatDate(transaction.date)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (hideAmounts) {
                Text(stringResource(R.string.common_hidden_amount))
            } else {
                AmountText(
                    transaction.amountMinor, transaction.currency,
                    if (expense) AmountKind.EXPENSE else AmountKind.INCOME,
                    modifier = Modifier.widthIn(max = amountWidth),
                    style = MaterialTheme.typography.titleSmall,
                    expenseColor = MaterialTheme.colorScheme.onSurface,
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
private fun PageHeader(title: String, onBack: () -> Unit, onEdit: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        RoundHeaderButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.common_back)) }
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
        onEdit?.let { RoundHeaderButton(it) { Icon(Icons.Default.Edit, stringResource(R.string.common_edit)) } }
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
