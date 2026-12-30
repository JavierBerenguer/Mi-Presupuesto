package com.mipatrimonio.app.ui.portfolio

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.saveable.rememberSaveable
import com.mipatrimonio.app.data.db.SyncValoracionEntity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mipatrimonio.app.R
import com.mipatrimonio.app.data.db.SyncMovimientoEntity
import com.mipatrimonio.app.data.sync.canDeleteFromPortfolio
import com.mipatrimonio.app.data.sync.SyncRepository
import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.MoneyMath
import com.mipatrimonio.app.ui.common.AmountField
import com.mipatrimonio.app.ui.common.ConfirmDialog
import com.mipatrimonio.app.ui.common.DateField
import com.mipatrimonio.app.ui.common.DropdownField
import com.mipatrimonio.app.ui.common.EmptyState
import com.mipatrimonio.app.ui.common.LoadingBox
import com.mipatrimonio.app.ui.common.MoneyText
import com.mipatrimonio.app.ui.components.SectionCard
import com.mipatrimonio.app.ui.components.signedMoney
import com.mipatrimonio.app.ui.components.VariationBadge
import com.mipatrimonio.app.ui.components.MainAmount
import com.mipatrimonio.app.ui.common.appViewModel
import com.mipatrimonio.app.ui.common.formatDate
import com.mipatrimonio.app.ui.common.formatDecimal
import com.mipatrimonio.app.ui.movements.InvestmentMovementDialog
import com.mipatrimonio.app.ui.movements.investmentMovementTitle
import java.time.LocalDate

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun ProductDetailScreen(
    productId: String,
    onEditProduct: () -> Unit = {},
    onDeleted: () -> Unit = {},
    openValuation: Boolean = false,
    openMovement: Boolean = false,
    onOperation: (PortfolioAction, String?) -> Unit,
    viewModel: PortfolioViewModel = appViewModel { c ->
        PortfolioViewModel(SyncPortfolioGateway(c.sync, c.prices), c.ledger, c.settings, notifications = c.notifications)
    },
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    if (state.loading) { LoadingBox(); return }
    if (!state.canEditPortfolio) {
        ProductDetailContent(productId, state, onDeleteMovement = { viewModel.deleteMovement(it) }, clearError = viewModel::clearError)
        return
    }

    val vm = appViewModel { c -> ValuationViewModel(c.sync.portfolioEditor, productId) }
    val editor by vm.uiState.collectAsStateWithLifecycle()
    val rows: List<SyncValoracionEntity>? by vm.valuations.collectAsStateWithLifecycle(initialValue = null)
    if (editor.deleted) {
        LaunchedEffect(productId) { onDeleted() }
        return
    }
    var pending by rememberSaveable(productId) { mutableStateOf(openValuation) }
    if (pending && state.products.any { it.id == productId && it.fuente == "manual" }) {
        LaunchedEffect(productId) {
            vm.edit(null)
            pending = false
        }
    }
    val valuations = rows
    if (valuations == null) { LoadingBox(); return }
    var showReturns by rememberSaveable(productId) { mutableStateOf(false) }
    if (showReturns && state.products.any { it.id == productId && it.tipo == "private_equity" }) {
        MonthlyReturnsScreen(productId, state.hideAmounts, onClose = { showReturns = false })
        return
    }
    androidx.compose.material3.pulltorefresh.PullToRefreshBox(isRefreshing = state.syncing, onRefresh = viewModel::refresh) {
        ProductDetailContent(
            productId, state, valuations, onEditProduct, vm::deleteProduct, vm::edit, vm::delete,
            { viewModel.deleteMovement(it) }, viewModel::clearError, openMovement, editor.saving, onOperation,
            onReturns = { showReturns = true },
        )
    }
    val error = editor.error ?: editor.errorRes?.let { stringResource(it) }
    val draft = editor.draft
    if (draft != null) {
        val purchases = state.movements.any { it.productoId == productId && it.tipo == "compra" }
        ValuationDialog(draft, error, editor.saving, purchases, vm::update) { vm.save(purchases) }
    } else if (error != null) {
        AlertDialog(
            onDismissRequest = { vm.update(null) },
            text = { Text(error) },
            confirmButton = { TextButton(onClick = { vm.update(null) }) { Text(stringResource(R.string.common_accept)) } },
        )
    }
}

@Composable
internal fun ProductDetailContent(
    productId: String,
    state: PortfolioUiState,
    valuations: List<SyncValoracionEntity> = emptyList(),
    onEditProduct: () -> Unit = {},
    onDeleteProduct: () -> Unit = {},
    onEditValuation: (SyncValoracionEntity?) -> Unit = {},
    onDeleteValuation: (String) -> Unit = {},
    onDeleteMovement: (String) -> Unit = {},
    clearError: () -> Unit = {},
    openMovement: Boolean = false,
    saving: Boolean = false,
    onOperation: (PortfolioAction, String?) -> Unit = { _, _ -> },
    onReturns: () -> Unit = {},
) {
    var buying by rememberSaveable(productId) { mutableStateOf(openMovement) }
    var deletingProduct by rememberSaveable(productId) { mutableStateOf(false) }
    var deletingValue by remember { mutableStateOf<SyncValoracionEntity?>(null) }
    var editing by remember { mutableStateOf<SyncMovimientoEntity?>(null) }
    var deleting by remember { mutableStateOf<SyncMovimientoEntity?>(null) }
    if (state.loading) { LoadingBox(); return }
    val product = state.summary?.products?.firstOrNull { it.id == productId }
    if (product == null) {
        EmptyState(Icons.Filled.Add, stringResource(R.string.cartera_product_not_found))
        return
    }
    val movements = state.movements.filter { it.productoId == productId || it.destinoId == productId }
    val row = state.products.firstOrNull { it.id == productId }
    val productType = row?.tipo ?: product.type
    val canEditProduct = state.canEditPortfolio && row != null
    val manual = canEditProduct && row?.fuente == "manual"
    val hiddenAmount = if (state.hideAmounts) stringResource(R.string.common_hidden_amount) else null
    val currency = state.summary?.currency ?: "EUR"
    val profile = state.summary?.detail?.profiles?.get(productId)
    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 88.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Text(product.name, style = MaterialTheme.typography.headlineSmall)
                MainAmount(hiddenAmount ?: MoneyMath.format(product.valueMinor, currency))
                if (!product.hasUnknownContributed) {
                    VariationBadge(product.gainMinor, stringResource(
                        R.string.cartera_gain_pair,
                        hiddenAmount ?: signedMoney(product.gainMinor, currency),
                        signedPercent(product.returnRate),
                    ))
                }
                SectionCard {
                    DetailRow(profile?.unitsLabel ?: stringResource(R.string.cartera_units), hiddenAmount ?: formatDecimal(product.units, 8))
                    DetailRow(profile?.priceLabel ?: stringResource(R.string.cartera_price), product.priceMinor?.let { price ->
                        val formatted = hiddenAmount ?: MoneyMath.format(price, "EUR")
                        state.summary?.localMarketDates?.get(product.id)?.let { date ->
                            stringResource(R.string.cartera_price_on, formatted, formatDate(date))
                        } ?: formatted
                    } ?: stringResource(R.string.cartera_not_available))
                    DetailRow(
                        stringResource(R.string.cartera_contributed),
                        if (product.hasUnknownContributed) stringResource(R.string.cartera_contributed_unknown)
                        else hiddenAmount ?: MoneyMath.format(product.contributedMinor, "EUR"),
                    )
                    if (product.hasUnknownContributed) DetailRow(
                        stringResource(R.string.cartera_gain), stringResource(R.string.cartera_without_contributed),
                    )
                    DetailRow(stringResource(state.summary.irrLabel()), product.irr?.let(::variationPercent) ?: stringResource(R.string.cartera_not_available))
                }
            }
            if (canEditProduct && row != null) item {
                PortfolioActions(row, state.movements) { onOperation(it, null) }
            }
            if (canEditProduct) item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onEditProduct, enabled = !saving) { Text(stringResource(R.string.common_edit)) }
                    TextButton(onClick = { deletingProduct = true }, enabled = !saving) {
                        Text(stringResource(R.string.common_delete))
                    }
                }
                if (productType == "private_equity") {
                    Button(onClick = onReturns, enabled = !saving, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.pe_returns))
                    }
                }
                if (manual) {
                    Button(onClick = { onEditValuation(null) }, enabled = !saving) {
                        Text(stringResource(R.string.valuation_add))
                    }
                    if (valuations.isNotEmpty()) Text(
                        stringResource(R.string.valuation_list), style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                }
            }
            if (manual) items(valuations, key = { "valuation-${it.id}" }) { point ->
                SectionCard {
                    Text(formatDate(LocalDate.parse(point.fecha)), style = MaterialTheme.typography.titleMedium)
                    point.valorMinor?.let { DetailRow(stringResource(R.string.valuation_value), hiddenAmount ?: MoneyMath.format(it, currency)) }
                    point.aportadoMinor?.let { DetailRow(stringResource(R.string.cartera_contributed), hiddenAmount ?: MoneyMath.format(it, currency)) }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { onEditValuation(point) }, enabled = !saving) { Text(stringResource(R.string.common_edit)) }
                        TextButton(onClick = { deletingValue = point }, enabled = !saving) { Text(stringResource(R.string.common_delete)) }
                    }
                }
            }
            profile?.let { shown ->
                item { ProfileCurveCard(product, shown, state.hideAmounts) }
                if (hasInside(product, shown)) item { ProfileInsideCard(product, shown) }
                item { ProfileFactsCard(product, shown, state.hideAmounts) }
            }
            item {
                Text(stringResource(R.string.cartera_movements), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 12.dp))
            }
            if (movements.isEmpty()) item { Text(stringResource(R.string.cartera_no_movements)) }
            items(movements, key = SyncMovimientoEntity::id) { movement ->
                MovementRow(
                    movement, productType, state.accounts, hiddenAmount, incoming = movement.destinoId == productId,
                    canEditPortfolio = state.canEditPortfolio,
                    onEdit = {
                        val action = movement.action()
                        if (action == null) editing = movement else onOperation(action, movement.id)
                    }, onDelete = { deleting = movement },
                )
            }
        }
        if (row != null) ExtendedFloatingActionButton(
            onClick = { buying = true },
            icon = { Icon(Icons.Filled.Add, stringResource(R.string.cartera_register_purchase)) },
            text = { Text(stringResource(R.string.cartera_register_purchase)) },
            modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp).heightIn(min = 60.dp),
            shape = RoundedCornerShape(20.dp),
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
        )
    }
    if (deletingProduct && canEditProduct) ConfirmDialog(
        title = stringResource(R.string.valuation_product_delete),
        text = stringResource(R.string.valuation_product_delete_message, product.name, movements.size, valuations.size),
        onConfirm = { deletingProduct = false; onDeleteProduct() },
        onDismiss = { deletingProduct = false },
    )
    deletingValue?.let { point ->
        ConfirmDialog(
            title = stringResource(R.string.valuation_delete),
            text = stringResource(R.string.valuation_delete_message, formatDate(LocalDate.parse(point.fecha))),
            onConfirm = { deletingValue = null; onDeleteValuation(point.id) },
            onDismiss = { deletingValue = null },
        )
    }
    if (buying) InvestmentMovementDialog(
        initialProductId = productId,
        requireAccount = false,
        onDismiss = { buying = false; clearError() },
    )
    editing?.let { movement ->
        InvestmentMovementDialog(
            movementId = movement.id,
            requireAccount = false,
            onDismiss = { editing = null; clearError() },
        )
    }
    deleting?.let { movement ->
        ConfirmDialog(
            title = stringResource(R.string.cartera_delete_movement_title),
            text = stringResource(R.string.cartera_delete_movement_message),
            onConfirm = { onDeleteMovement(movement.id); deleting = null },
            onDismiss = { deleting = null },
        )
    }
}

@Composable
private fun ValuationDialog(
    draft: ValuationDraft,
    error: String?,
    saving: Boolean,
    purchases: Boolean,
    update: (ValuationDraft?) -> Unit,
    save: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { update(null) },
        title = { Text(stringResource(if (draft.original == null) R.string.valuation_add else R.string.valuation_edit)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                DateField(stringResource(R.string.cartera_date), draft.date, { update(draft.copy(date = it)) })
                AmountField(
                    stringResource(R.string.valuation_value), draft.value, { update(draft.copy(value = it)) },
                    suffix = "EUR", enabled = !saving,
                )
                if (!purchases) {
                    AmountField(
                        stringResource(R.string.valuation_contributed), draft.contributed,
                        { update(draft.copy(contributed = it)) }, suffix = "EUR", enabled = !saving,
                    )
                }
                if (error != null) Text(error, color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = { Button(onClick = save, enabled = !saving) { Text(stringResource(R.string.common_save)) } },
        dismissButton = { TextButton(onClick = { update(null) }, enabled = !saving) { Text(stringResource(R.string.common_cancel)) } },
    )
}

@Composable internal fun DetailRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, Modifier.weight(1f))
        Text(value, Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.End)
    }
}

@Composable
private fun MovementRow(
    movement: SyncMovimientoEntity,
    productType: String,
    accounts: List<Account>,
    hiddenAmount: String?,
    incoming: Boolean,
    canEditPortfolio: Boolean,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val own = isMovementEditable(movement)
    val account = movement.cuentaId?.let { remote -> accounts.firstOrNull { SyncRepository.remoteIdMatchesAccount(remote, it.id) } }
    SectionCard {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Column {
                Text(investmentMovementTitle(movement.tipo, productType), style = MaterialTheme.typography.titleMedium)
                Text(formatDate(LocalDate.ofEpochDay(movement.fecha)))
            }
            if (hiddenAmount == null) MoneyText(movement.importeMinor, "EUR")
            else Text(hiddenAmount)
        }
        // En un traspaso, el producto de destino recibe sus propias unidades.
        val moved = if (incoming) movement.unidadesDestino ?: movement.unidades else movement.unidades
        val units = hiddenAmount ?: moved.toBigDecimalOrNull()?.let(MoneyMath::formatQuantity) ?: moved
        Text(
            stringResource(R.string.cartera_movement_metadata, units, account?.name ?: stringResource(R.string.cartera_no_account), movement.origen),
            style = MaterialTheme.typography.bodySmall,
        )
        if (account != null && account.currency != "EUR") Text(stringResource(R.string.cartera_foreign_account_warning), color = MaterialTheme.colorScheme.error)
        if (own || (canEditPortfolio && movement.canDeleteFromPortfolio())) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            if (own || canEditPortfolio && movement.action() != null) TextButton(onClick = onEdit) { Text(stringResource(R.string.common_edit)) }
            TextButton(onClick = onDelete) { Text(stringResource(R.string.common_delete)) }
        } else if (!canEditPortfolio) Text(stringResource(R.string.cartera_edit_in_rumbo), style = MaterialTheme.typography.bodySmall)
    }
}

fun isMovementEditable(movement: SyncMovimientoEntity): Boolean =
    movement.tipo in setOf("compra", "venta", "dividendo", "comision")

@Composable
private fun MovementEditDialog(
    movement: SyncMovimientoEntity, accounts: List<Account>, error: String?, originalNotification: String?, onDismiss: () -> Unit,
    onSave: (LocalDate, String, String, String, String?, String) -> Unit,
) {
    var date by remember { mutableStateOf(LocalDate.ofEpochDay(movement.fecha)) }
    var amount by remember { mutableStateOf(MoneyMath.toDecimal(movement.importeMinor, "EUR").toPlainString()) }
    var units by remember { mutableStateOf(movement.unidades) }
    var commission by remember { mutableStateOf(movement.comisionMinor?.let { MoneyMath.toDecimal(it, "EUR").toPlainString() }.orEmpty()) }
    var account by remember {
        mutableStateOf(accounts.firstOrNull {
            it.currency == "EUR" && !it.archived &&
                movement.cuentaId?.let { remote -> SyncRepository.remoteIdMatchesAccount(remote, it.id) } == true
        })
    }
    var note by remember { mutableStateOf(movement.nota.orEmpty()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.cartera_edit_movement_title)) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            DateField(stringResource(R.string.cartera_date), date, { date = it })
            AmountField(stringResource(R.string.cartera_amount), amount, { amount = it }, suffix = "EUR")
            AmountField(stringResource(R.string.cartera_units_optional), units, { units = it })
            AmountField(stringResource(R.string.cartera_commission_optional), commission, { commission = it }, suffix = "EUR")
            DropdownField(stringResource(R.string.cartera_liquidity_account), accounts.filter { it.currency == "EUR" && !it.archived }, account, { it.name }, { account = it }, noneLabel = stringResource(R.string.cartera_no_account))
            OutlinedTextField(note, { note = it }, label = { Text(stringResource(R.string.cartera_note)) })
            originalNotification?.let {
                Text(stringResource(R.string.cartera_original_notification), style = MaterialTheme.typography.labelLarge)
                Text(it, style = MaterialTheme.typography.bodySmall)
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        } },
        confirmButton = { Button(onClick = { onSave(date, amount, units, commission, account?.id, note) }) { Text(stringResource(R.string.common_save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } },
    )
}
