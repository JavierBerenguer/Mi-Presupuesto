package com.mipatrimonio.app.ui.portfolio

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mipatrimonio.app.R
import com.mipatrimonio.app.data.db.SyncMovimientoEntity
import com.mipatrimonio.app.ui.common.PortfolioEditable
import com.mipatrimonio.app.data.sync.PortfolioContribution
import com.mipatrimonio.app.data.sync.PortfolioContributions
import com.mipatrimonio.app.domain.model.MoneyMath
import com.mipatrimonio.app.ui.common.DropdownField
import com.mipatrimonio.app.ui.common.LoadingBox
import com.mipatrimonio.app.ui.common.appViewModel
import com.mipatrimonio.app.ui.common.charts.ChartPoint
import com.mipatrimonio.app.ui.common.charts.SimpleBarChart
import com.mipatrimonio.app.ui.common.charts.shareText
import com.mipatrimonio.app.ui.common.formatDate
import com.mipatrimonio.app.ui.common.monthLabel
import com.mipatrimonio.app.ui.common.monthName
import com.mipatrimonio.app.ui.components.DesktopDataHeader
import com.mipatrimonio.app.ui.components.DesktopDataRefresh
import com.mipatrimonio.app.ui.components.DesktopDataUnavailable
import com.mipatrimonio.app.ui.components.MissingWealthBlock
import com.mipatrimonio.app.ui.components.SectionCard
import com.mipatrimonio.app.ui.components.SegmentedControl
import com.mipatrimonio.app.ui.components.WealthAmounts
import com.mipatrimonio.app.ui.components.WealthNote
import com.mipatrimonio.app.ui.components.WealthRow
import com.mipatrimonio.app.ui.components.WealthRows
import com.mipatrimonio.app.ui.components.WealthState
import com.mipatrimonio.app.ui.components.WealthViewModel
import com.mipatrimonio.app.ui.components.amountColor
import java.time.YearMonth

@Composable
internal fun OperationsScreen(
    onConnect: () -> Unit,
    onOpenInvestment: (String) -> Unit,
    viewModel: WealthViewModel = appViewModel { c -> WealthViewModel(c.sync, c.settings, c.prices) },
    operationsViewModel: OperationsViewModel = appViewModel { c -> OperationsViewModel(c.sync, c.ledger) },
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val operations by operationsViewModel.operations.collectAsStateWithLifecycle()
    val editable = PortfolioEditable.current
    var adding by rememberSaveable { mutableStateOf(false) }
    var action by rememberSaveable { mutableStateOf<PortfolioAction?>(null) }
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    if (editable && action != null) {
        OperationScreen(requireNotNull(action), null, editing) {
            editing = null
            action = null
        }
        return
    }
    if (editable && adding) {
        NewOperation(null, emptyList(), onDismiss = { adding = false }) {
            adding = false
            action = it
        }
        return
    }
    OperationsContent(state, operations, onConnect, viewModel::refresh, onOpenInvestment,
        onNew = if (editable) ({ adding = true }) else null,
        onEdit = { editing = it.id; action = it.action() },
    )
}

@Composable
internal fun OperationsContent(
    state: WealthState?,
    operations: List<InvestmentOperation>?,
    onConnect: () -> Unit,
    onRefresh: () -> Unit,
    onOpenInvestment: (String) -> Unit,
    onNew: (() -> Unit)? = null,
    onEdit: ((SyncMovimientoEntity) -> Unit)? = null,
) {
    if (state == null || operations == null) { LoadingBox(); return }
    var showContributions by rememberSaveable { mutableStateOf(false) }
    val amounts = WealthAmounts(state, stringResource(R.string.common_hidden_amount))
    val summary = state.summary
    val register = rememberRegister(operations)
    val contributions = rememberContributions(summary?.detail?.contributions, summary?.detail?.date?.let { YearMonth.from(it) })
    DesktopDataRefresh(state.refreshing, onRefresh) {
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 88.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { DesktopDataHeader(R.string.ops_title, summary.takeIf { showContributions }) }
            if (onNew != null && !showContributions) item {
                ActionButton(R.string.port_new, onNew)
            }
            if (state.failed) item {
                WealthNote(stringResource(state.failureText))
            }
            if (!state.localOnly && summary == null && operations.isEmpty()) {
                item { DesktopDataUnavailable(onConnect) }
                return@LazyColumn
            }
            item {
                SegmentedControl(
                    options = listOf(stringResource(R.string.ops_register), stringResource(R.string.ops_contributions)),
                    selectedIndex = if (showContributions) 1 else 0,
                    onSelected = { showContributions = it == 1 },
                )
            }
            if (!showContributions) register(register, amounts, onOpenInvestment, if (onNew != null) onEdit else null)
            else if (summary?.detail == null) item { MissingWealthBlock(amounts) }
            else contributions(contributions, summary.detail.names, amounts)
        }
    }
}

private class RegisterFilters(
    val operations: List<InvestmentOperation>,
    val visible: List<Pair<YearMonth, List<InvestmentOperation>>>,
    val kinds: List<OperationKind>,
    val kind: OperationKind?,
    val onKind: (OperationKind?) -> Unit,
    val products: List<Pair<String, String>>,
    val product: String?,
    val onProduct: (String?) -> Unit,
)

@Composable
private fun rememberRegister(operations: List<InvestmentOperation>): RegisterFilters {
    var requestedKind by rememberSaveable { mutableStateOf<OperationKind?>(null) }
    var requestedProduct by rememberSaveable { mutableStateOf<String?>(null) }
    val kinds = remember(operations) { OperationKind.entries.filter { kind -> operations.any { it.kind == kind } } }
    val products = remember(operations) {
        operations.flatMap { listOf(it.movement.productoId to it.productName, it.movement.destinoId to it.destinationName) }
            .mapNotNull { (id, name) -> if (id != null && name != null) id to name else null }
            .distinctBy { it.first }.sortedBy { it.second.lowercase() }
    }
    val kind = requestedKind?.takeIf { it in kinds }
    val product = requestedProduct?.takeIf { id -> products.any { it.first == id } }
    val visible = remember(operations, kind, product) {
        operations.filter { (kind == null || it.kind == kind) && (product == null || it.involves(product)) }
            .groupBy { YearMonth.from(it.date) }.toList()
    }
    return RegisterFilters(
        operations, visible, kinds, kind, { requestedKind = it }, products, product, { requestedProduct = it },
    )
}

private fun LazyListScope.register(register: RegisterFilters, amounts: WealthAmounts, onOpenInvestment: (String) -> Unit, onEdit: ((SyncMovimientoEntity) -> Unit)?) {
    if (register.operations.isEmpty()) {
        item { SectionCard { Text(stringResource(R.string.ops_empty)) } }
        return
    }
    item {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DropdownField(
                stringResource(R.string.ops_type), register.kinds, register.kind, { stringResource(it.label) }, register.onKind,
                Modifier.weight(1f), noneLabel = stringResource(R.string.ops_all_types),
            )
            ProductFilter(register.products, register.product, register.onProduct, Modifier.weight(1f))
        }
    }
    if (register.visible.isEmpty()) item { WealthNote(stringResource(R.string.ops_no_matches)) }
    items(register.visible, key = { "registro-${it.first}" }) { (month, operations) ->
        SectionCard(title = monthYear(month)) {
            WealthRows {
                operations.forEachIndexed { index, operation ->
                    if (index > 0) RowDivider()
                    OperationRow(operation, amounts) {
                        if (onEdit != null && operation.movement.action() != null) onEdit(operation.movement)
                        else onOpenInvestment(operation.target)
                    }
                }
            }
        }
    }
}

@Composable
private fun ProductFilter(products: List<Pair<String, String>>, selected: String?, onSelected: (String?) -> Unit, modifier: Modifier) {
    DropdownField(
        stringResource(R.string.ops_product), products, products.firstOrNull { it.first == selected }, { it.second },
        { onSelected(it?.first) }, modifier, noneLabel = stringResource(R.string.ops_all_products),
    )
}

@Composable
private fun OperationRow(operation: InvestmentOperation, amounts: WealthAmounts, onOpen: () -> Unit) {
    val origin = operation.productName ?: stringResource(R.string.ops_deleted_product)
    val product = if (operation.kind == OperationKind.TRANSFER) stringResource(
        R.string.ops_transfer_products, origin, operation.destinationName ?: stringResource(R.string.ops_deleted_product),
    ) else origin
    val date = formatDate(operation.date)
    val units = operation.units?.let {
        stringResource(R.string.cartera_units_value, if (amounts.hidden) stringResource(R.string.common_hidden_amount) else MoneyMath.formatQuantity(it))
    }
    val amount = operation.movement.importeMinor
    WealthRow(
        title = stringResource(R.string.mov_investment_title, stringResource(operation.kind.label), product),
        note = listOfNotNull(operation.accountName?.let { stringResource(R.string.ops_note, date, it) } ?: date, units).joinToString("\n"),
        value = when {
            operation.kind.sign == 0 && amount == 0L -> ""
            operation.kind.sign == 0 -> amounts.money(amount)
            else -> amounts.signed(operation.kind.sign * amount)
        },
        modifier = Modifier.clickable(role = Role.Button, onClickLabel = stringResource(R.string.ops_open), onClick = onOpen),
    )
}

private class ContributionsView(
    val data: PortfolioContributions?,
    val period: ContributionPeriod?,
    val all: Boolean,
    val onAll: (Boolean) -> Unit,
    val visible: List<PortfolioContribution>,
    val product: String?,
    val onProduct: (String?) -> Unit,
)

@Composable
private fun rememberContributions(data: PortfolioContributions?, today: YearMonth?): ContributionsView {
    var all by rememberSaveable { mutableStateOf(false) }
    var requested by rememberSaveable { mutableStateOf<String?>(null) }
    val period = remember(data, today, all) { data?.let { contributionPeriod(it, today ?: YearMonth.now(), all) } }
    val product = requested?.takeIf { id -> data?.entries.orEmpty().any { it.id == id } }
    val visible = remember(data, product) { data?.entries.orEmpty().filter { product == null || it.id == product }.sortedByDescending { it.date } }
    return ContributionsView(data, period, all, { all = it }, visible, product, { requested = it })
}

private fun LazyListScope.contributions(view: ContributionsView, names: Map<String, String>, amounts: WealthAmounts) {
    if (view.period == null && view.data?.entries.isNullOrEmpty()) {
        item { SectionCard { Text(stringResource(R.string.ops_no_contributions)) } }
        return
    }
    view.period?.let { period -> item { MonthlyContributions(period, view, names, amounts) } }
    item {
        SectionCard(title = stringResource(R.string.ops_all_contributions)) {
            val products = view.data?.entries.orEmpty().map { it.id }.distinct().map { it to (names[it] ?: it) }.sortedBy { it.second.lowercase() }
            ProductFilter(products, view.product, view.onProduct, Modifier.fillMaxWidth())
            WealthNote(pluralStringResource(
                R.plurals.ops_count, view.visible.size, view.visible.size, amounts.money(view.visible.sumOf { it.amountMinor }),
            ))
        }
    }
    items(view.visible.groupBy { entry -> entry.date?.let { YearMonth.from(it) } }.toList(), key = { "aportaciones-${it.first}" }) { (month, entries) ->
        SectionCard(title = month?.let { monthYear(it) } ?: stringResource(R.string.ops_no_date)) {
            WealthRows {
                entries.forEachIndexed { index, entry ->
                    if (index > 0) RowDivider()
                    ContributionRow(entry, names[entry.id] ?: entry.id, amounts)
                }
            }
        }
    }
}

@Composable
private fun MonthlyContributions(period: ContributionPeriod, view: ContributionsView, names: Map<String, String>, amounts: WealthAmounts) {
    val barTemplate = stringResource(R.string.ops_bar)
    SectionCard(title = stringResource(R.string.ops_by_month)) {
        WealthRow(
            if (view.all) stringResource(R.string.ops_since, monthLabel(period.months.first().first)) else stringResource(R.string.ops_last_months),
            amounts.money(period.totalMinor),
        )
        if (amounts.hidden) WealthNote(stringResource(R.string.wealth_amounts_hidden_chart))
        else SimpleBarChart(
            points = period.months.map { (month, amount) -> ChartPoint(monthLabel(month), amount) },
            describeValue = { String.format(barTemplate, it.label, amounts.money(it.value)) },
        )
        if (period.hasEarlier) TextButton(onClick = { view.onAll(!view.all) }, contentPadding = PaddingValues(0.dp)) {
            Text(stringResource(if (view.all) R.string.ops_show_last else R.string.ops_show_all))
        }
        if (period.products.isNotEmpty()) WealthRows {
            period.products.forEachIndexed { index, (id, amount) ->
                if (index > 0) RowDivider()
                WealthRow(
                    names[id] ?: id, amounts.money(amount),
                    valueNote = if (period.totalMinor > 0L) shareText(amount, period.totalMinor) else null,
                )
            }
        }
    }
}

@Composable
private fun ContributionRow(entry: PortfolioContribution, name: String, amounts: WealthAmounts) {
    val none = stringResource(R.string.inv_no_data)
    val gain = entry.gainMinor
    WealthRow(
        title = name,
        note = listOfNotNull(
            entry.date?.let { formatDate(it) },
            // Con letra grande, el símbolo no puede quedarse solo en otra línea.
            stringResource(R.string.ops_worth_today, entry.valueMinor?.let { amounts.money(it).replace(' ', '\u00A0') } ?: none),
        ).joinToString("\n"),
        value = amounts.money(entry.amountMinor),
        valueNote = if (gain == null) none
        else listOfNotNull(amounts.signed(gain), entry.gainRate?.let(::signedPercent)).joinToString("\n"),
        valueNoteColor = if (gain == null) MaterialTheme.colorScheme.onSurfaceVariant else amountColor(gain, amounts.hidden),
    )
}

@Composable
internal fun RowDivider() = HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

@Composable
private fun monthYear(month: YearMonth) = stringResource(R.string.ops_month_year, monthName(month), month.year)

@get:StringRes
private val OperationKind.label: Int
    get() = when (this) {
        OperationKind.PURCHASE -> R.string.mov_investment_purchase
        OperationKind.SALE -> R.string.mov_investment_sale
        OperationKind.DIVIDEND -> R.string.mov_investment_dividend
        OperationKind.RENT -> R.string.mov_investment_rent
        OperationKind.FEE -> R.string.mov_investment_fee
        OperationKind.TRANSFER -> R.string.ops_transfer
        OperationKind.ADJUSTMENT -> R.string.ops_adjustment
    }
