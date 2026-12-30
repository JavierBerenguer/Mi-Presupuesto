package com.mipatrimonio.app.ui.portfolio

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.mipatrimonio.app.R
import com.mipatrimonio.app.data.db.SyncMovimientoEntity
import com.mipatrimonio.app.data.db.SyncProductoEntity
import com.mipatrimonio.app.data.sync.InvestmentMovementRules as Rules
import com.mipatrimonio.app.data.sync.PortfolioEditor
import com.mipatrimonio.app.data.sync.PortfolioMarket
import com.mipatrimonio.app.data.sync.PortfolioMove
import com.mipatrimonio.app.data.sync.canDeleteFromPortfolio
import com.mipatrimonio.app.data.sync.cash
import com.mipatrimonio.app.data.sync.label
import com.mipatrimonio.app.data.sync.market
import com.mipatrimonio.app.data.sync.priceAt
import com.mipatrimonio.app.domain.calc.motor.clave
import com.mipatrimonio.app.domain.model.MoneyMath
import com.mipatrimonio.app.ui.common.AmountField
import com.mipatrimonio.app.ui.common.ConfirmDialog
import com.mipatrimonio.app.ui.common.DateField
import com.mipatrimonio.app.ui.common.DropdownField
import com.mipatrimonio.app.ui.common.FormError
import com.mipatrimonio.app.ui.common.LoadingBox
import com.mipatrimonio.app.ui.common.SwitchRow
import com.mipatrimonio.app.ui.common.appViewModel
import com.mipatrimonio.app.ui.common.formatDate
import com.mipatrimonio.app.ui.common.unreadableNumber
import com.mipatrimonio.app.ui.movements.InvestmentMovementDialog
import java.math.BigDecimal
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

internal enum class PortfolioAction(val title: Int) {
    TRANSFER(R.string.port_transfer), ADJUST(R.string.port_adjust), MOVE(R.string.port_move),
    PERIODIC(R.string.periodic_title)
}

/** Lo que llega de la web puede traer ceros a la derecha («2.0»). */
private fun String.input() = MoneyMath.toInput(toBigDecimal())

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
        if (product != null && Rules.canMove(product, rows)) {
            ActionButton(R.string.port_move) { select(PortfolioAction.MOVE) }
        }
        if (product == null || (!product.cash && product.deletedAt == null)) {
            ActionButton(R.string.periodic_title) { select(PortfolioAction.PERIODIC) }
        }
    }
}

@Composable
internal fun NewOperation(
    onDismiss: () -> Unit,
    ordinaryDialog: @Composable (() -> Unit) -> Unit = { dismiss ->
        InvestmentMovementDialog(requireAccount = false, onDismiss = dismiss)
    },
    onAction: (PortfolioAction) -> Unit,
) {
    var ordinary by rememberSaveable { mutableStateOf(false) }
    FormColumn {
        ActionButton(R.string.port_ordinary) { ordinary = true }
        PortfolioActions(null, emptyList(), onAction)
        ActionButton(R.string.common_cancel, onDismiss)
    }
    if (ordinary) ordinaryDialog(onDismiss)
}

@Composable
internal fun FormColumn(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp), content = content,
    )
}

internal class PortfolioOperationViewModel(private val editor: PortfolioEditor) : ViewModel() {
    private val _saved = MutableStateFlow(false)
    val saved = _saved.asStateFlow()
    private var opened: SyncMovimientoEntity? = null

    fun original(id: String, rows: List<SyncMovimientoEntity>): SyncMovimientoEntity? =
        opened ?: rows.find { it.id == id }?.also { opened = it }

    val data = editor.operationData.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    fun today() = editor.today()
    fun moves(productId: String, date: LocalDate) = editor.accountMoves.observe(productId, date)
        .map { Result.success(it) }
        .catch { cause ->
            if (cause is CancellationException) throw cause
            emit(Result.failure(cause))
        }

    var saving by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    fun save(operation: suspend PortfolioEditor.() -> Unit) {
        if (saving || saved.value) return
        saving = true
        error = null
        viewModelScope.launch {
            try {
                editor.operation()
                _saved.value = true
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
    if (action == PortfolioAction.PERIODIC) {
        PeriodicScreen(productId, close)
        return
    }
    val saved by vm.saved.collectAsStateWithLifecycle()
    LaunchedEffect(saved) { if (saved) close() }
    // El gesto de volver, mientras guarda, cancelaría la operación sin avisar.
    BackHandler(vm.saving) {}
    val data by vm.data.collectAsStateWithLifecycle()
    val (market, rows) = data ?: run {
        LoadingBox()
        return
    }
    val original = editingId?.let { vm.original(it, rows) }?.takeIf { it.action() == action }
    FormColumn {
        when {
            editingId != null && original == null -> FormError(stringResource(R.string.port_missing))
            action == PortfolioAction.MOVE -> {
                val product = market.products.find { it.id == productId }
                if (product != null) MoveFields(product, vm)
                else FormError(stringResource(R.string.cartera_product_not_found))
            }
            action == PortfolioAction.TRANSFER -> TransferFields(productId, original, market, rows, vm)
            else -> AdjustFields(productId, original, market, rows, vm)
        }
        vm.error?.let { FormError(it.ifEmpty { stringResource(R.string.port_error) }) }
        if (!vm.saving) ActionButton(R.string.common_cancel, close)
    }
}

@Composable
internal fun TransferFields(
    productId: String?, original: SyncMovimientoEntity?,
    market: PortfolioMarket, rows: List<SyncMovimientoEntity>, vm: PortfolioOperationViewModel,
) {
    val products = market.products.filter(Rules::canTransfer)
    if (products.size < 2) {
        Text(stringResource(R.string.port_need_two))
        return
    }
    var source by rememberSaveable { mutableStateOf(original?.productoId ?: productId ?: products.first().id) }
    var target by rememberSaveable { mutableStateOf(original?.destinoId ?: products.first { it.id != source }.id) }
    var date by rememberSaveable { mutableStateOf(original?.let { LocalDate.ofEpochDay(it.fecha) } ?: vm.today()) }
    var units by rememberSaveable { mutableStateOf(original?.unidades?.input().orEmpty()) }
    var incoming by rememberSaveable { mutableStateOf(original?.unidadesDestino?.input()) }
    var amount by rememberSaveable { mutableStateOf(original?.let { MoneyMath.toInput(it.importeMinor, "EUR") }) }
    var total by rememberSaveable { mutableStateOf(original?.total.toBoolean()) }
    var note by rememberSaveable { mutableStateOf(original?.nota.orEmpty()) }
    val product = products.find { it.id == source }
    val destination = products.find { it.id == target }
    DropdownField(stringResource(R.string.port_from), products, product,
        { it.label }, { if (it != null) source = it.id })
    DropdownField(stringResource(R.string.port_to), products, destination,
        { it.label }, { if (it != null) target = it.id })
    DateField(stringResource(R.string.cartera_date), date, { date = it })
    if (product == null || destination == null) {
        FormError(stringResource(R.string.cartera_product_not_found))
        return
    }
    val outgoing = MoneyMath.parse(units).takeIf { product.market }
    if (product.market) {
        AmountField(stringResource(R.string.port_out), units, { units = it }, isError = unreadableNumber(units))
        ActionButton(R.string.cartera_all) {
            units = MoneyMath.toInput(Rules.unitsAt(source, date, rows, original?.id))
        }
    } else {
        SwitchRow(stringResource(R.string.port_total), total) { total = it }
    }
    val price = remember(market, source, date) { if (product.market) market.priceAt(source, date) else null }
    val otherPrice = remember(market, target, date) { if (destination.market) market.priceAt(target, date) else null }
    val value = amount ?: Rules.suggestedAmount(outgoing, price)?.toPlainString().orEmpty()
    val received = incoming ?: Rules.suggestedUnits(MoneyMath.parse(value), otherPrice)?.toPlainString().orEmpty()
    AmountField(stringResource(R.string.port_amount), value, { amount = it },
        suffix = stringResource(R.string.port_euro), isError = unreadableNumber(value))
    if (destination.market) {
        AmountField(stringResource(R.string.port_in), received, { incoming = it }, isError = unreadableNumber(received))
    }
    if (Rules.hasImportedLots(target, rows)) FormError(stringResource(R.string.port_lots, destination.label))
    NoteField(note) { note = it }
    val invalid = unreadableNumber(value) || (product.market && unreadableNumber(units)) ||
        (destination.market && unreadableNumber(received))
    SaveButton(vm.saving || invalid, if (original != null) R.string.common_save else R.string.port_save) {
        vm.save {
            saveTransfer(source, target, date, MoneyMath.parse(value)?.let { MoneyMath.toMinor(it, "EUR") } ?: 0L,
                outgoing, MoneyMath.parse(received).takeIf { destination.market }, total, note, original)
        }
    }
}

@Composable
internal fun AdjustFields(
    productId: String?, original: SyncMovimientoEntity?,
    market: PortfolioMarket, rows: List<SyncMovimientoEntity>, vm: PortfolioOperationViewModel,
) {
    val products = market.products.filter(Rules::canAdjust)
    if (products.isEmpty()) {
        Text(stringResource(R.string.port_need_price))
        return
    }
    var source by rememberSaveable { mutableStateOf(original?.productoId ?: productId ?: products.first().id) }
    var date by rememberSaveable { mutableStateOf(original?.let { LocalDate.ofEpochDay(it.fecha) } ?: vm.today()) }
    var units by rememberSaveable { mutableStateOf(original?.unidades?.input().orEmpty()) }
    var note by rememberSaveable { mutableStateOf(Rules.adjustmentNote(original?.nota)) }
    val product = products.find { it.id == source }
    DropdownField(stringResource(R.string.cartera_product), products, product,
        { it.label }, { if (it != null) source = it.id })
    DateField(stringResource(R.string.cartera_date), date, { date = it })
    if (product == null) {
        FormError(stringResource(R.string.cartera_product_not_found))
        return
    }
    val available = remember(rows, source, date, original) {
        val replaced = original ?: Rules.lastAdjustment(source, date, rows)
        Rules.unitsAt(source, date, rows, replaced?.id)
    }
    AmountField(stringResource(R.string.port_bank), units, { units = it }, isError = unreadableNumber(units))
    Text(stringResource(R.string.port_calculated, MoneyMath.formatNumber(available, 0, 6)))
    val actual = MoneyMath.parse(units)
    if (actual != null && actual.signum() >= 0) {
        val delta = actual - available
        Text(stringResource(R.string.port_difference, (if (delta.signum() >= 0) "+" else "−") +
            MoneyMath.formatNumber(delta.abs(), 0, 6)))
    }
    NoteField(note) { note = it }
    SaveButton(vm.saving || unreadableNumber(units), if (original != null) R.string.common_save else R.string.port_match) {
        vm.save { saveAdjustment(source, date, actual, note, original) }
    }
}

@Composable
private fun NoteField(note: String, set: (String) -> Unit) {
    OutlinedTextField(note, { set(it.take(200)) }, Modifier.fillMaxWidth(),
        label = { Text(stringResource(R.string.cartera_note)) })
}

@Composable
private fun SaveButton(disabled: Boolean, label: Int, click: () -> Unit) {
    Button(onClick = click, enabled = !disabled, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(stringResource(label))
    }
}

@Composable
internal fun MoveFields(product: SyncProductoEntity, vm: PortfolioOperationViewModel) {
    var date by rememberSaveable { mutableStateOf(vm.today()) }
    var units by rememberSaveable { mutableStateOf("") }
    var from by rememberSaveable { mutableStateOf("") }
    var to by rememberSaveable { mutableStateOf("") }
    var deleting by remember { mutableStateOf<PortfolioMove?>(null) }
    Text(product.nombre)
    DateField(stringResource(R.string.cartera_date), date, { date = it })
    val result by key(product.id, date) {
        remember(vm) { vm.moves(product.id, date) }.collectAsStateWithLifecycle(initialValue = null)
    }
    val data = result?.getOrNull()
    if (data == null) {
        if (result == null) LoadingBox() else FormError(stringResource(R.string.port_error))
        return
    }
    val accounts = data.accounts.distinctBy { it.name.clave() }
    val source = accounts.find { it.id == from }
    if (data.allowed && accounts.size >= 2) {
        DropdownField(stringResource(R.string.port_move_from), accounts, source, { it.name }, { from = it?.id.orEmpty() })
        DropdownField(stringResource(R.string.port_move_to), accounts, accounts.find { it.id == to },
            { it.name }, { to = it?.id.orEmpty() })
        AmountField(stringResource(R.string.cartera_units), units, { units = it }, isError = unreadableNumber(units))
        if (source != null) ActionButton(R.string.cartera_all) { units = MoneyMath.toInput(source.units) }
        SaveButton(vm.saving || unreadableNumber(units), R.string.port_save) {
            vm.save { accountMoves.move(product.id, date, MoneyMath.parse(units) ?: BigDecimal.ZERO, from, to) }
        }
    } else Text(stringResource(if (data.allowed) R.string.port_accounts else R.string.port_unavailable))
    if (data.rows.isNotEmpty()) Text(stringResource(R.string.port_history), style = MaterialTheme.typography.titleMedium)
    val missing = stringResource(R.string.port_no_account)
    data.rows.forEach { row ->
        HorizontalDivider()
        Text(formatDate(row.date))
        Text(stringResource(R.string.ops_transfer_products, data.names[row.from] ?: missing, data.names[row.to] ?: missing))
        Text(stringResource(R.string.cartera_units_value, MoneyMath.formatNumber(row.units, 0, 10)))
        val description = stringResource(R.string.port_delete_on, formatDate(row.date))
        OutlinedButton(onClick = { deleting = row },
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics { contentDescription = description }) {
            Text(stringResource(R.string.common_delete))
        }
    }
    deleting?.let { row ->
        ConfirmDialog(title = stringResource(R.string.port_delete), text = formatDate(row.date),
            onConfirm = { deleting = null; vm.save { accountMoves.deleteMove(row.id) } },
            onDismiss = { deleting = null })
    }
}
