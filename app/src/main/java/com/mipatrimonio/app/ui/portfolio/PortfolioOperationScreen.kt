package com.mipatrimonio.app.ui.portfolio

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.mipatrimonio.app.R
import com.mipatrimonio.app.data.db.SyncMovimientoEntity
import com.mipatrimonio.app.data.db.SyncProductoEntity
import com.mipatrimonio.app.data.sync.*
import com.mipatrimonio.app.data.sync.InvestmentMovementRules as Rules
import com.mipatrimonio.app.domain.model.MoneyMath
import com.mipatrimonio.app.ui.common.*
import com.mipatrimonio.app.ui.movements.InvestmentMovementDialog
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

internal enum class PortfolioAction(val title: Int) {
    TRANSFER(R.string.port_transfer), ADJUST(R.string.port_adjust), MOVE(R.string.port_move)
}

internal fun SyncMovimientoEntity.action() = when {
    tipo !in listOf("traspaso", "ajuste") || !canDeleteFromPortfolio() -> null
    tipo == "traspaso" -> PortfolioAction.TRANSFER
    else -> PortfolioAction.ADJUST
}

@Composable
internal fun ActionButton(label: Int, click: () -> Unit) {
    OutlinedButton(onClick = click, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(stringResource(label))
    }
}

@Composable
internal fun PortfolioActions(
    product: SyncProductoEntity?, rows: List<SyncMovimientoEntity>, select: (PortfolioAction) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (product == null || Rules.canTransfer(product)) {
            ActionButton(R.string.ops_transfer) { select(PortfolioAction.TRANSFER) }
        }
        if (product == null || Rules.canAdjust(product)) {
            ActionButton(R.string.port_adjust) { select(PortfolioAction.ADJUST) }
        }
        if (product != null && product.market && rows.none {
                it.tipo == "traspaso" && (it.productoId == product.id || it.destinoId == product.id)
            }) {
            ActionButton(R.string.port_move) { select(PortfolioAction.MOVE) }
        }
    }
}

@Composable
internal fun NewOperation(
    product: SyncProductoEntity?, rows: List<SyncMovimientoEntity>, onDismiss: () -> Unit,
    onAction: (PortfolioAction) -> Unit,
) {
    var ordinary by rememberSaveable { mutableStateOf(false) }
    BackHandler(onBack = onDismiss)
    FormColumn {
        Text(stringResource(R.string.port_new), style = MaterialTheme.typography.headlineSmall)
        ActionButton(R.string.port_ordinary) { ordinary = true }
        PortfolioActions(product, rows, onAction)
        ActionButton(R.string.common_cancel, onDismiss)
    }
    if (ordinary) InvestmentMovementDialog(
        initialProductId = product?.id, requireAccount = false, onDismiss = onDismiss,
    )
}

@Composable
private fun FormColumn(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp), content = content,
    )
}

internal class PortfolioOperationViewModel(private val editor: PortfolioEditor) : ViewModel() {
    val data = editor.operationData.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    fun today() = editor.today()
    suspend fun moves(productId: String, date: LocalDate) = editor.goals.moves(productId, date)

    var saving by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    fun reset() { error = null }

    fun save(done: () -> Unit, operation: suspend PortfolioEditor.() -> Unit) {
        if (saving) return
        saving = true
        reset()
        viewModelScope.launch {
            try {
                editor.operation()
                done()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = if (e is IllegalArgumentException || e is IllegalStateException) e.message.orEmpty() else ""
            } finally {
                saving = false
            }
        }
    }
}

@Composable
internal fun OperationScreen(
    action: PortfolioAction, productId: String?, editingId: String?,
    vm: PortfolioOperationViewModel = appViewModel { PortfolioOperationViewModel(it.sync.portfolioEditor) },
    close: () -> Unit,
) {
    BackHandler { if (!vm.saving) close() }
    LaunchedEffect(Unit) { vm.reset() }
    val data by vm.data.collectAsStateWithLifecycle()
    val (market, rows) = data ?: run {
        LoadingBox()
        return
    }
    val original = rows.find { it.id == editingId && it.action() == action }
    FormColumn {
        Text(stringResource(if (original != null && action == PortfolioAction.TRANSFER)
            R.string.port_edit else action.title), style = MaterialTheme.typography.headlineSmall)
        if (editingId != null && original == null) {
            Text(stringResource(R.string.port_missing), color = MaterialTheme.colorScheme.error)
        } else if (action == PortfolioAction.MOVE) {
            val product = market.products.find { it.id == productId }
            if (product != null) MoveFields(product, vm, close)
            else Text(stringResource(R.string.cartera_product_not_found))
        } else {
            MovementFields(action, productId, original, market, rows, vm, close)
        }
        vm.error?.let {
            Text(it.ifEmpty { stringResource(R.string.port_error) }, color = MaterialTheme.colorScheme.error)
        }
        if (!vm.saving) ActionButton(R.string.common_cancel, close)
    }
}

@Composable
internal fun MovementFields(
    action: PortfolioAction, productId: String?, original: SyncMovimientoEntity?,
    market: PortfolioMarket, rows: List<SyncMovimientoEntity>, vm: PortfolioOperationViewModel, close: () -> Unit,
) {
    val transfer = action == PortfolioAction.TRANSFER
    val products = market.products.filter { if (transfer) Rules.canTransfer(it) else Rules.canAdjust(it) }
    if (products.size < if (transfer) 2 else 1) {
        Text(stringResource(if (transfer) R.string.port_need_two else R.string.port_need_price))
        return
    }
    var source by rememberSaveable { mutableStateOf(original?.productoId ?: productId ?: products.first().id) }
    var target by rememberSaveable { mutableStateOf(original?.destinoId ?: products.first { it.id != source || !transfer }.id) }
    var date by rememberSaveable { mutableStateOf(original?.let { LocalDate.ofEpochDay(it.fecha) } ?: vm.today()) }
    var units by rememberSaveable { mutableStateOf(original?.unidades.orEmpty()) }
    var incoming by rememberSaveable { mutableStateOf(original?.unidadesDestino) }
    var amount by rememberSaveable { mutableStateOf(original?.let { MoneyMath.toInput(it.importeMinor, "EUR") }) }
    var total by rememberSaveable { mutableStateOf(original?.total.toBoolean()) }
    var note by rememberSaveable { mutableStateOf(original?.nota.orEmpty()) }
    val product = products.find { it.id == source }
    val destination = products.find { it.id == target }
    fun name(p: SyncProductoEntity) = p.corto?.takeIf { it.isNotBlank() } ?: p.nombre
    DropdownField(stringResource(if (transfer) R.string.port_from else R.string.port_product),
        products, product, { name(it) }, { if (it != null) source = it.id })
    if (transfer) DropdownField(stringResource(R.string.port_to), products, destination,
        { name(it) }, { if (it != null) target = it.id })
    DateField(stringResource(R.string.cartera_date), date, { date = it })
    if (product == null || transfer && destination == null) {
        Text(stringResource(R.string.cartera_product_not_found))
        return
    }
    val available = remember(rows, source, date, original) { Rules.unitsAt(source, date, rows, original?.id) }
    val outgoing = MoneyMath.parse(units)
    if (product.market) {
        AmountField(stringResource(if (transfer) R.string.port_out else R.string.port_bank), units, { units = it })
        if (transfer) ActionButton(R.string.port_all) { units = MoneyMath.toInput(available) }
    } else {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(total, role = Role.Checkbox) { total = it },
            verticalAlignment = Alignment.CenterVertically) {
            Checkbox(total, null)
            Text(stringResource(R.string.port_total))
        }
    }
    val price = remember(market, source, date) { if (transfer && product.market) market.priceAt(source, date) else null }
    val otherPrice = remember(market, target, date) { if (transfer && destination?.market == true) market.priceAt(target, date) else null }
    val value = amount ?: Rules.suggestedAmount(outgoing, price)?.toPlainString().orEmpty()
    val received = incoming ?: Rules.suggestedUnits(MoneyMath.parse(value), otherPrice)?.toPlainString().orEmpty()
    if (transfer && destination != null) {
        AmountField(stringResource(R.string.port_amount), value, { amount = it }, suffix = stringResource(R.string.port_euro))
        if (destination.market) AmountField(stringResource(R.string.port_in), received, { incoming = it })
        if (Rules.hasImportedLots(target, rows)) {
            Text(stringResource(R.string.port_lots, name(destination)), color = MaterialTheme.colorScheme.error)
        }
    } else {
        Text(stringResource(R.string.port_calculated, MoneyMath.formatNumber(available, 0, 6)))
        if (outgoing != null && outgoing.signum() >= 0) {
            val delta = outgoing - available
            Text(stringResource(R.string.port_difference, (if (delta.signum() >= 0) "+" else "−") +
                MoneyMath.formatNumber(delta.abs(), 0, 6)))
        }
    }
    OutlinedTextField(note, { note = it.take(200) }, Modifier.fillMaxWidth(),
        label = { Text(stringResource(R.string.cartera_note)) })
    SaveButton(vm.saving, if (original != null) R.string.common_save else if (transfer) R.string.port_save else R.string.port_match) {
        vm.save(close) {
            if (transfer) saveTransfer(source, target, date,
                MoneyMath.parse(value)?.let { MoneyMath.toMinor(it, "EUR") } ?: 0L,
                outgoing, MoneyMath.parse(received), total, note, original?.id)
            else saveAdjustment(source, date, outgoing, note, original?.id)
        }
    }
}

@Composable
private fun SaveButton(saving: Boolean, label: Int, click: () -> Unit) {
    Button(onClick = click, enabled = !saving, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(stringResource(label))
    }
}

@Composable
private fun MoveFields(product: SyncProductoEntity, vm: PortfolioOperationViewModel, close: () -> Unit) {
    var date by rememberSaveable { mutableStateOf(vm.today()) }
    var units by rememberSaveable { mutableStateOf("") }
    var from by rememberSaveable { mutableStateOf("") }
    var to by rememberSaveable { mutableStateOf("") }
    var deleting by remember { mutableStateOf<PortfolioMove?>(null) }
    Text(product.nombre)
    DateField(stringResource(R.string.cartera_date), date, { date = it })
    val result by produceState<Result<PortfolioMoves>?>(null, date, product.id) {
        value = null
        value = runCatching { vm.moves(product.id, date) }
    }
    val data = result?.getOrNull()
    if (data == null) {
        if (result == null) LoadingBox() else Text(stringResource(R.string.port_error))
        return
    }
    val accounts = data.accounts.distinctBy { it.name.lowercase() }
    val source = accounts.find { it.id == from }
    if (data.allowed && accounts.size >= 2) {
        DropdownField(stringResource(R.string.port_de), accounts, source, { it.name }, { from = it?.id.orEmpty() })
        DropdownField(stringResource(R.string.port_a), accounts, accounts.find { it.id == to },
            { it.name }, { to = it?.id.orEmpty() })
        AmountField(stringResource(R.string.port_units), units, { units = it })
        if (source != null) ActionButton(R.string.port_all) { units = MoneyMath.toInput(source.units) }
        SaveButton(vm.saving, R.string.port_save) {
            vm.save(close) { goals.move(product.id, date, MoneyMath.parse(units) ?: java.math.BigDecimal.ZERO, from, to) }
        }
    } else Text(stringResource(if (data.allowed) R.string.port_accounts else R.string.port_unavailable))
    if (data.rows.isNotEmpty()) Text(stringResource(R.string.port_history), style = MaterialTheme.typography.titleMedium)
    val missing = stringResource(R.string.port_no_account)
    data.rows.forEach { row ->
        HorizontalDivider()
        Text(formatDate(row.date))
        Text(stringResource(R.string.ops_transfer_products, data.names[row.from] ?: missing, data.names[row.to] ?: missing))
        Text(stringResource(R.string.port_quantity, MoneyMath.formatNumber(row.units, 0, 10)))
        ActionButton(R.string.common_delete) { deleting = row }
    }
    deleting?.let { row ->
        ConfirmDialog(title = stringResource(R.string.port_delete), text = formatDate(row.date),
            onConfirm = { deleting = null; vm.save(close) { goals.deleteMove(row.id) } },
            onDismiss = { deleting = null })
    }
}
