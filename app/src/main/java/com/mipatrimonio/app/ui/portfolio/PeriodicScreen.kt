package com.mipatrimonio.app.ui.portfolio

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.SavedStateHandle
import com.mipatrimonio.app.R
import com.mipatrimonio.app.data.prices.ProductHistory
import com.mipatrimonio.app.data.sync.PeriodicError
import com.mipatrimonio.app.data.sync.PeriodicLine
import com.mipatrimonio.app.data.sync.PeriodicPlan
import com.mipatrimonio.app.data.sync.PeriodicRequest
import com.mipatrimonio.app.data.sync.PeriodicStatus
import com.mipatrimonio.app.data.sync.label
import com.mipatrimonio.app.domain.model.MoneyMath
import com.mipatrimonio.app.ui.common.AmountField
import com.mipatrimonio.app.ui.common.DateField
import com.mipatrimonio.app.ui.common.DropdownField
import com.mipatrimonio.app.ui.common.FormError
import com.mipatrimonio.app.ui.common.LoadingBox
import com.mipatrimonio.app.ui.common.appViewModel
import com.mipatrimonio.app.ui.common.formatDate

@Composable
internal fun PeriodicScreen(
    productId: String?,
    onBack: () -> Unit,
    handle: SavedStateHandle,
    viewModel: PeriodicViewModel = appViewModel { container ->
        val editor = container.sync.portfolioEditor
        PeriodicViewModel(productId, editor.today(), container.sync.productos, container.ledger.accounts,
            handle = handle,
            review = { request ->
                editor.reviewPeriodic(request) { since ->
                    container.sync.refreshPortfolio(container.prices, ProductHistory(request.productId, since))
                }
            },
            create = editor::createPeriodic)
    },
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val options by viewModel.options.collectAsStateWithLifecycle()
    BackHandler(state.busy || state.plan != null && state.saved == null) {
        viewModel.backToForm()
    }
    val available = options
    val plan = state.saved ?: state.plan
    when {
        state.busy || available == null -> LoadingBox()
        plan == null -> FormColumn {
            if (available.products.isEmpty()) Text(stringResource(R.string.periodic_no_products))
            else PeriodicFields(available, state.draft, state.error, viewModel)
            ActionButton(R.string.common_cancel, onBack)
        }
        else -> key(state.saved != null) {
            PeriodicReview(plan, available, state, viewModel, onBack)
        }
    }
}

@Composable
private fun PeriodicFields(options: PeriodicOptions, draft: PeriodicRequest, error: Exception?, vm: PeriodicViewModel) {
    val products = options.products
    LaunchedEffect(draft.productId, products) {
        if (draft.productId.isBlank()) vm.edit(draft.copy(productId = products.first().id))
    }
    val product = products.find { it.id == draft.productId }
    val account = options.accounts.find { it.id == draft.accountId }
    val missingAccount = draft.accountId != null && account == null
    Text(stringResource(R.string.periodic_intro))
    DropdownField(stringResource(R.string.cartera_product), products, product, { it.label },
        { if (it != null) vm.edit(draft.copy(productId = it.id)) })
    if (product == null && draft.productId.isNotBlank()) FormError(stringResource(R.string.periodic_invalid_product))
    AmountField(stringResource(R.string.periodic_amount), draft.amount, { vm.edit(draft.copy(amount = it)) },
        suffix = stringResource(R.string.port_euro))
    AmountField(stringResource(R.string.periodic_day), draft.day, { vm.edit(draft.copy(day = it)) })
    DateField(stringResource(R.string.periodic_from), draft.from, { vm.edit(draft.copy(from = it)) })
    DateField(stringResource(R.string.periodic_until), draft.until, { vm.edit(draft.copy(until = it)) })
    DropdownField(stringResource(R.string.periodic_account), options.accounts, account, { it.name },
        { vm.edit(draft.copy(accountId = it?.id)) }, noneLabel = stringResource(R.string.cartera_no_account))
    if (missingAccount) FormError(stringResource(R.string.periodic_missing_account))
    PeriodicFailure(error)
    Button(onClick = { vm.preview(draft) }, enabled = product != null && !missingAccount,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(stringResource(R.string.periodic_preview))
    }
}

@Composable
private fun PeriodicFailure(error: Exception?) {
    when (error) {
        null -> return
        is PeriodicError -> FormError(stringResource(error.resource, *error.args.toTypedArray()))
        is IllegalArgumentException, is IllegalStateException ->
            FormError(error.message.orEmpty().ifBlank { stringResource(R.string.port_error) })
        else -> FormError(stringResource(R.string.port_error))
    }
}

@Composable
private fun PeriodicReview(
    plan: PeriodicPlan, options: PeriodicOptions, state: PeriodicState, vm: PeriodicViewModel, close: () -> Unit,
) {
    val saved = state.saved != null
    val amount = MoneyMath.format(plan.amountMinor, "EUR")
    val account = options.accounts.find { it.id == plan.request.accountId }
    val missingAccount = plan.request.accountId != null && account == null
    LazyColumn(
        Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(plan.name, style = MaterialTheme.typography.titleLarge)
                Text(stringResource(R.string.periodic_review, amount, plan.day))
                account?.let { Text(it.name) }
                if (saved) {
                    Text(stringResource(R.string.periodic_result, plan.newCount, plan.lines.size))
                    if (plan.newCount < plan.lines.size) Text(stringResource(R.string.periodic_skipped))
                    ActionButton(R.string.common_close, close)
                } else {
                    if (!plan.manual) Text(stringResource(R.string.periodic_estimate))
                    if (plan.limitedHistory) Text(stringResource(R.string.periodic_limited_history))
                    if (missingAccount) FormError(stringResource(R.string.periodic_missing_account))
                    PeriodicFailure(state.error)
                    if (plan.newCount == 0) {
                        Text(stringResource(if (plan.lines.all { it.status == PeriodicStatus.DUPLICATE }) R.string.periodic_none_new else R.string.periodic_nothing))
                    } else Button(onClick = vm::save, enabled = !missingAccount,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Text(pluralStringResource(R.plurals.periodic_add, plan.newCount, plan.newCount))
                    }
                    ActionButton(R.string.periodic_edit) { vm.edit(state.draft) }
                }
            }
        }
        items(plan.lines, key = { it.date.toEpochDay() }) { line -> PeriodicRow(line, amount, saved) }
    }
}

@Composable
private fun PeriodicRow(line: PeriodicLine, amount: String, saved: Boolean) {
    val status = when (line.status) {
        PeriodicStatus.NEW -> if (saved) R.string.periodic_added else R.string.periodic_new
        PeriodicStatus.DUPLICATE -> R.string.periodic_duplicate
        PeriodicStatus.NO_PRICE -> R.string.periodic_no_price
    }
    Column(Modifier.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        HorizontalDivider()
        Text(formatDate(line.date), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(status))
        Text(amount)
        if (line.priceDate != null && line.price != null) {
            Text(stringResource(R.string.periodic_close, formatDate(line.priceDate), MoneyMath.formatQuantity(line.price)))
        }
        line.units?.let { Text(stringResource(R.string.periodic_units, MoneyMath.formatQuantity(it))) }
    }
}
