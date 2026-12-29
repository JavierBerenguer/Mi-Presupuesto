package com.mipatrimonio.app.ui.wealth

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.data.repository.SettingsRepository
import com.mipatrimonio.app.data.sync.InvestmentMovementRules
import com.mipatrimonio.app.data.sync.SyncRepository
import com.mipatrimonio.app.data.sync.euros
import com.mipatrimonio.app.data.sync.taxInput
import com.mipatrimonio.app.domain.calc.motor.InformeRenta
import com.mipatrimonio.app.domain.calc.motor.RetencionRenta
import com.mipatrimonio.app.domain.calc.motor.csvTexto
import com.mipatrimonio.app.domain.calc.motor.informeRenta
import java.io.OutputStream
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class TaxReportState(
    val report: InformeRenta? = null,
    val loading: Boolean = true,
    val failed: Boolean = false,
    val hidden: Boolean = true,
    val saving: Boolean = false,
    val saveFailed: Boolean = false,
)

internal fun InformeRenta.filteredWithholdings(missingOnly: Boolean, product: String?) =
    retenciones.filter { (!missingOnly || it.falta) && (product == null || product == it.producto) }

internal class TaxReportViewModel(
    private val sync: SyncRepository,
    private val settings: SettingsRepository,
    private val ledger: LedgerRepository,
    private val today: () -> LocalDate = { LocalDate.now() },
) : ViewModel() {
    private val year = MutableStateFlow<String?>(null)
    private val saving = MutableStateFlow(false)
    private val saveFailed = MutableStateFlow(false)
    private val reports = combine(
        settings.settings.map { it.investmentProfile }.distinctUntilChanged(), sync.productos, sync.movimientos, year,
    ) { profile, products, rows, selected ->
        try {
            val input = taxInput(profile, products, rows, today())
            val report = informeRenta(input, selected)
            TaxReportState(
                report = if (selected != null && selected !in report.anos) informeRenta(input) else report,
                loading = false,
            )
        } catch (_: IllegalArgumentException) {
            TaxReportState(loading = false, failed = true)
        }
    }.flowOn(Dispatchers.Default).catch { emit(TaxReportState(loading = false, failed = true)) }

    val uiState = combine(reports, settings.settings, saving, saveFailed) { state, prefs, busy, error ->
        state.copy(hidden = prefs.hideAmounts, saving = busy, saveFailed = error)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), TaxReportState())

    fun selectYear(value: String) { year.value = value }
    fun clearError() { saveFailed.value = false }

    fun save(row: RetencionRenta, amountMinor: Long?, onSaved: () -> Unit) {
        if (!saving.compareAndSet(false, true)) return
        clearError()
        viewModelScope.launch {
            try {
                val rows = sync.movimientos.first()
                val original = rows.single { it.id == row.id && it.deletedAt == null }
                val date = LocalDate.ofEpochDay(original.fecha)
                require(original.perfilId == settings.settings.first().investmentProfile)
                require(original.productoId == row.producto && original.tipo == row.tipo && date.toString() == row.fecha)
                require(original.retencionMinor?.euros() == row.retencion && original.importeMinor.euros().compareTo(row.importe) == 0)
                val account = original.cuentaId?.let { remote ->
                    requireNotNull(SyncRepository.remoteIdToAccountId(remote, ledger.accounts.first().map { it.id }))
                }
                val units = original.unidades.toBigDecimal()
                // La edición completa puede recortar las unidades de una venta o normalizar la nota.
                require(original.nota == original.nota?.trim()?.ifEmpty { null })
                if (original.tipo == "venta") {
                    require(units <= InvestmentMovementRules.unitsAt(original.productoId, date, rows, original.id))
                }
                sync.editarMovimientoInversion(original.id, date, original.importeMinor, units,
                    original.comisionMinor, account, original.nota, amountMinor)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                saveFailed.value = true
                return@launch
            } finally {
                saving.value = false
            }
            onSaved()
        }
    }

    fun export(report: InformeRenta, open: () -> OutputStream?, onResult: (Boolean) -> Unit) {
        viewModelScope.launch {
            val saved = withContext(Dispatchers.IO) {
                try {
                    requireNotNull(open()).bufferedWriter(Charsets.UTF_8).use { it.write(csvTexto(report)) }
                    true
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    false
                }
            }
            onResult(saved)
        }
    }
}
