package com.mipatrimonio.app.ui.portfolio

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mipatrimonio.app.data.db.SyncMovimientoEntity
import com.mipatrimonio.app.data.db.SyncProductoEntity
import com.mipatrimonio.app.data.export.CsvExportFileAccess
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.data.repository.NotificationRepository
import com.mipatrimonio.app.data.repository.Settings
import com.mipatrimonio.app.data.repository.SettingsRepository
import com.mipatrimonio.app.data.prices.PriceRefreshRepository
import com.mipatrimonio.app.data.prices.PriceRefreshResult
import com.mipatrimonio.app.data.sync.PortfolioSummary
import com.mipatrimonio.app.data.sync.PortfolioHistoryPoint
import com.mipatrimonio.app.data.sync.PortfolioSummaryResult
import com.mipatrimonio.app.data.sync.SyncRepository
import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.MoneyMath
import com.mipatrimonio.app.domain.notifications.NotificationRecord
import com.mipatrimonio.app.domain.notifications.NotificationRecordStatus
import com.mipatrimonio.app.domain.usecase.NetWorthPoint
import java.math.BigDecimal
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException

interface PortfolioGateway {
    val products: Flow<List<SyncProductoEntity>>
    val movements: Flow<List<SyncMovimientoEntity>>
    val summary: Flow<PortfolioSummaryResult?>
    suspend fun hasSession(): Boolean
    suspend fun refreshPortfolio(): PriceRefreshResult
    suspend fun createPurchase(productId: String, date: LocalDate, amountMinor: Long, units: BigDecimal?, commissionMinor: Long?, accountId: String?, note: String?)
    suspend fun editMovement(id: String, date: LocalDate, amountMinor: Long, units: BigDecimal?, commissionMinor: Long?, accountId: String?, note: String?)
    suspend fun deleteMovement(id: String)
}

class SyncPortfolioGateway(private val repository: SyncRepository, private val prices: PriceRefreshRepository) : PortfolioGateway {
    override val products = repository.productos
    override val movements = repository.movimientos
    override val summary = repository.portfolioSummary
    override suspend fun hasSession() = repository.hasSession()
    override suspend fun refreshPortfolio() = repository.refreshPortfolio(prices)
    override suspend fun createPurchase(productId: String, date: LocalDate, amountMinor: Long, units: BigDecimal?, commissionMinor: Long?, accountId: String?, note: String?) {
        repository.crearCompra(productId, date, amountMinor, units, commissionMinor, accountId, "movil", note)
    }
    override suspend fun editMovement(id: String, date: LocalDate, amountMinor: Long, units: BigDecimal?, commissionMinor: Long?, accountId: String?, note: String?) =
        repository.editarMovimientoInversion(id, date, amountMinor, units, commissionMinor, accountId, note)
    override suspend fun deleteMovement(id: String) = repository.borrarMovimientoInversion(id)
}

enum class PortfolioStatus { NO_SESSION, NO_SUMMARY, READY, ERROR }

data class PortfolioUiState(
    val loading: Boolean = true,
    val status: PortfolioStatus = PortfolioStatus.NO_SESSION,
    val summary: PortfolioSummary? = null,
    val products: List<SyncProductoEntity> = emptyList(),
    val movements: List<SyncMovimientoEntity> = emptyList(),
    val accounts: List<Account> = emptyList(),
    val syncing: Boolean = false,
    val error: String? = null,
    val prices: PriceRefreshResult = PriceRefreshResult(),
    val originalNotifications: Map<String, String> = emptyMap(),
    val period: PortfolioPeriod = PortfolioPeriod.ANIO,
    val evolution: List<NetWorthPoint> = emptyList(),
    /** Nombre de la cartera elegida; nulo es «Todas». */
    val portfolio: String? = null,
    val hideAmounts: Boolean = false,
    val groupSmallExposures: Boolean = false,
    val localOnly: Boolean = false,
    val canEditPortfolio: Boolean = false,
) {
    /** Lo que se enseña: la cartera elegida o, si no hay o ya no existe, el total. */
    val shown: PortfolioSummary? get() = summary?.portfolio(portfolio)
}

private fun PortfolioSummary.portfolio(name: String?): PortfolioSummary =
    portfolios.firstOrNull { it.name == name }?.summary ?: this

private data class PortfolioLocalState(
    val syncing: Boolean, val error: String?, val prices: PriceRefreshResult, val period: PortfolioPeriod, val portfolio: String?,
)

/** El periodo se cuenta desde [published], la última fecha de la web, igual que la rentabilidad. */
internal fun buildPortfolioEvolution(
    history: List<PortfolioHistoryPoint>?,
    period: PortfolioPeriod,
    today: LocalDate,
    published: LocalDate? = null,
): List<NetWorthPoint> {
    val ordered = history.orEmpty().filter { !it.date.isAfter(today) }.sortedBy { it.date }
        .dropWhile { it.investmentMinor == 0L }
    val last = ordered.lastOrNull() ?: return emptyList()
    val start = period.start(published ?: last.date)
    // Entre la última publicación de la web y los precios del móvil se mantiene el último valor.
    val daily = ordered.zipWithNext().flatMap { (point, next) ->
        (0L until ChronoUnit.DAYS.between(point.date, next.date)).map { point.copy(date = point.date.plusDays(it)) }
    } + last
    return daily.filter { it.date >= start }.map { NetWorthPoint(it.date, it.investmentMinor) }
}

data class PurchaseValues(
    val productId: String,
    val date: LocalDate,
    val amountMinor: Long,
    val units: BigDecimal?,
    val commissionMinor: Long?,
    val accountId: String?,
    val note: String?,
)

fun validatePurchase(
    productId: String?, date: LocalDate, amountText: String, unitsText: String,
    commissionText: String, accountId: String?, note: String,
    products: List<SyncProductoEntity>, accounts: List<Account>, today: LocalDate,
): Result<PurchaseValues> = runCatching {
    val product = products.firstOrNull { it.id == productId && it.tipo !in setOf("efectivo", "deuda", "inmueble") }
        ?: throw IllegalArgumentException("Selecciona un producto")
    require(!date.isAfter(today)) { "La fecha no puede ser futura" }
    val amount = MoneyMath.parse(amountText)?.let { MoneyMath.toMinor(it, "EUR") }
        ?: throw IllegalArgumentException("El importe no es válido")
    require(amount > 0) { "El importe debe ser mayor que cero" }
    val units = unitsText.takeIf(String::isNotBlank)?.let {
        MoneyMath.parse(it) ?: throw IllegalArgumentException("Las unidades no son válidas")
    }
    val commission = commissionText.takeIf(String::isNotBlank)?.let {
        val value = MoneyMath.parse(it)?.let { decimal -> MoneyMath.toMinor(decimal, "EUR") }
            ?: throw IllegalArgumentException("La comisión no es válida")
        require(value >= 0) { "La comisión no puede ser negativa" }
        require(value < amount) { "La comisión debe ser menor que el importe" }
        value
    }
    accountId?.let { id ->
        val account = accounts.firstOrNull { it.id == id } ?: throw IllegalArgumentException("La cuenta no existe")
        require(account.currency == "EUR" && !account.archived) { "La cuenta de liquidez debe ser una cuenta EUR activa" }
    }
    PurchaseValues(product.id, date, amount, units, commission, accountId, note.trim().takeIf(String::isNotEmpty))
}

class PortfolioViewModel(
    private val gateway: PortfolioGateway,
    ledger: LedgerRepository,
    private val settings: SettingsRepository,
    private val today: () -> LocalDate = LocalDate::now,
    notifications: NotificationRepository? = null,
    private val files: CsvExportFileAccess? = null,
) : ViewModel() {
    private val session = MutableStateFlow<Boolean?>(null)
    private val syncing = MutableStateFlow(false)
    private val actionError = MutableStateFlow<String?>(null)
    private val priceResult = MutableStateFlow(PriceRefreshResult())
    private val period = MutableStateFlow(PortfolioPeriod.ANIO)
    private val portfolio = MutableStateFlow<String?>(null)

    val uiState: StateFlow<PortfolioUiState> = combine(
        session, gateway.products, gateway.movements, gateway.summary, ledger.accounts,
        combine(syncing, actionError, priceResult, period, portfolio) { busy, error, result, selectedPeriod, selectedPortfolio ->
            PortfolioLocalState(busy, error, result, selectedPeriod, selectedPortfolio)
        },
        notifications?.records(NotificationRecordStatus.AUTOMATIZADA) ?: kotlinx.coroutines.flow.flowOf(emptyList<com.mipatrimonio.app.domain.notifications.NotificationRecord>()),
        settings.settings,
    ) { values ->
        @Suppress("UNCHECKED_CAST")
        val products = values[1] as List<SyncProductoEntity>
        @Suppress("UNCHECKED_CAST")
        val movements = values[2] as List<SyncMovimientoEntity>
        val parsed = values[3] as PortfolioSummaryResult?
        @Suppress("UNCHECKED_CAST")
        val accounts = values[4] as List<Account>
        @Suppress("UNCHECKED_CAST")
        val local = values[5] as PortfolioLocalState
        @Suppress("UNCHECKED_CAST")
        val notificationRecords = values[6] as List<NotificationRecord>
        val preferences = values[7] as Settings
        val status = when {
            !preferences.localOnly && values[0] != true -> PortfolioStatus.NO_SESSION
            parsed == null -> PortfolioStatus.NO_SUMMARY
            parsed is PortfolioSummaryResult.Error -> PortfolioStatus.ERROR
            else -> PortfolioStatus.READY
        }
        val summary = (parsed as? PortfolioSummaryResult.Success)?.summary
        val selectedPortfolio = local.portfolio?.takeIf { name -> summary?.portfolios.orEmpty().any { it.name == name } }
        val date = today()
        PortfolioUiState(
            loading = !preferences.localOnly && values[0] == null, status = status,
            localOnly = preferences.localOnly,
            canEditPortfolio = preferences.canEditPortfolio,
            summary = summary,
            products = products.filter { it.tipo != "deuda" },
            movements = movements, accounts = accounts, syncing = local.syncing,
            error = local.error ?: (parsed as? PortfolioSummaryResult.Error)?.message,
            prices = local.prices,
            period = local.period,
            evolution = summary?.portfolio(selectedPortfolio)?.let {
                buildPortfolioEvolution(it.history, local.period, date, it.comparison?.dates?.last())
            }.orEmpty(),
            portfolio = selectedPortfolio,
            hideAmounts = preferences.hideAmounts,
            groupSmallExposures = preferences.groupSmallExposures,
            originalNotifications = notificationRecords.mapNotNull { record ->
                record.syncMovementId?.let { it to record.text }
            }.toMap(),
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PortfolioUiState())

    // La pantalla sigue viva al conectar, cerrar sesión o volver a entrar con el mismo correo.
    init {
        viewModelScope.launch {
            settings.settings.map { Triple(it.syncEmail, it.syncProfileId, it.syncLastSuccessAt) }.distinctUntilChanged().collect {
                session.value = runCatching { gateway.hasSession() }.getOrDefault(false)
            }
        }
    }

    fun selectPeriod(selected: PortfolioPeriod) { period.value = selected }

    fun setGroupSmallExposures(enabled: Boolean) {
        viewModelScope.launch { settings.setGroupSmallExposures(enabled) }
    }

    fun selectPortfolio(name: String?) { portfolio.value = name }

    /** Guarda en [uri] las posiciones de [portfolio] (nulo, todas); [onDone] recibe si se han guardado. */
    fun exportPositions(uri: Uri, portfolio: String?, onDone: (Boolean) -> Unit) {
        viewModelScope.launch {
            val saved = try {
                // Al volver del selector de archivos, Android puede haber recreado la app: se espera a los datos.
                val whole = uiState.first { !it.loading }.summary
                if (whole != null) files?.write(uri, positionsCsv(whole, portfolio).toByteArray())
                whole != null && files != null
            } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { false }
            onDone(saved)
        }
    }

    fun refresh() {
        if (syncing.value) return
        syncing.value = true
        viewModelScope.launch {
            try {
                actionError.value = null
                priceResult.value = try {
                    gateway.refreshPortfolio()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    actionError.value = error.message ?: "No se pudo sincronizar"
                    PriceRefreshResult()
                }
                session.value = try { gateway.hasSession() } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) { false }
            } finally { syncing.value = false }
        }
    }

    fun savePurchase(productId: String?, date: LocalDate, amount: String, units: String, commission: String, accountId: String?, note: String, onSaved: () -> Unit) {
        val validation = validatePurchase(productId, date, amount, units, commission, accountId, note, uiState.value.products, uiState.value.accounts, today())
        validation.onFailure { actionError.value = it.message }.onSuccess { value ->
            viewModelScope.launch {
                runCatching { gateway.createPurchase(value.productId, value.date, value.amountMinor, value.units, value.commissionMinor, value.accountId, value.note) }
                    .onSuccess { actionError.value = null; onSaved() }
                    .onFailure { actionError.value = it.message }
            }
        }
    }

    fun editMovement(id: String, date: LocalDate, amount: String, units: String, commission: String, accountId: String?, note: String, onSaved: () -> Unit) {
        val movement = uiState.value.movements.firstOrNull { it.id == id } ?: return
        val validation = validatePurchase(movement.productoId, date, amount, units, commission, accountId, note, uiState.value.products, uiState.value.accounts, today())
        validation.onFailure { actionError.value = it.message }.onSuccess { value ->
            viewModelScope.launch {
                runCatching { gateway.editMovement(id, value.date, value.amountMinor, value.units, value.commissionMinor, value.accountId, value.note) }
                    .onSuccess { actionError.value = null; onSaved() }.onFailure { actionError.value = it.message }
            }
        }
    }

    fun deleteMovement(id: String) = viewModelScope.launch {
        runCatching { gateway.deleteMovement(id) }.onFailure { actionError.value = it.message }
    }
    fun clearError() { actionError.value = null }
}
