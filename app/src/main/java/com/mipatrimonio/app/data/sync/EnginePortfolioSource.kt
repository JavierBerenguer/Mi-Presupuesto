package com.mipatrimonio.app.data.sync

import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.prices.missingHistory
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.domain.calc.RoundUpCalculator
import com.mipatrimonio.app.domain.calc.motor.CandidatoReparto
import com.mipatrimonio.app.domain.calc.motor.candidatosReparto
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

private const val RESERVE_DAYS = 7L

class EnginePortfolioSource internal constructor(
    private val investments: LocalInvestments, private val ledger: LedgerRepository, private val db: AppDatabase,
    private val clock: () -> Long, private val today: () -> LocalDate, private val productTypes: Map<String, String>,
    private val missingClose: (LocalDate, String) -> String,
) {
    private class Calculation(val input: EngineInput, val cash: (LocalDate) -> EngineAccounts)

    private fun calculation(profile: String): Flow<Calculation> {
        val roundUps = combine(ledger.roundUpRecords, ledger.roundUpStructures) { records, structures -> records to structures }
        // Los saldos cuentan también lo guardado solo en el móvil, aunque se esté viendo la cuenta.
        val balances = combine(ledger.accountBalances, roundUps, db.syncDao().accountMovements(profile, LOCAL_PROFILE), ::Triple)
        return combine(investments.engineInput(productTypes, profile), ledger.accounts, ledger.transactions, ledger.transfers, balances) {
                input, accounts, transactions, transfers, (records, rounding, rows) ->
            Calculation(input) { date ->
                val pending = RoundUpCalculator.pendingByAccount(accounts, transactions, rounding.first, rounding.second)
                engineAccounts(accounts, transactions, transfers, records, rows, pending, date)
            }
        }
    }

    /** Con cuenta, null en el cálculo propio significa que todavía vale más lo publicado. */
    @OptIn(FlowPreview::class)
    internal fun summary(profile: String, published: Flow<PortfolioSummaryResult?>): Flow<PortfolioSummaryResult?> {
        val dao = db.syncDao()
        val local = profile == LOCAL_PROFILE
        val received = if (local) flowOf(true) else combine(
            dao.observeGoalsReceived().distinctUntilChanged(), dao.observeHasHistory(), dao.observeAttempt(profile),
        ) { goals, _, _ -> goals }
        val reserve = if (local) flowOf(null) else dao.observeResumen(profile).distinctUntilChanged().map { raw ->
            (raw?.let { PortfolioSummaryParser.parse(it.datosJson) } as? PortfolioSummaryResult.Success)?.summary
        }
        val edited = if (local) flowOf(false) else dao.observeEdited(profile).distinctUntilChanged()
        var initial = true   // Con cuenta, al abrir se calcula sin esperar a que se calmen los cambios.
        val own = combine(calculation(profile), received, combine(reserve, edited) { data, changed -> data to changed }, ::Triple).debounce {
            val delay = if (initial && !local) 0L else 100L
            initial = false
            delay
        }.conflate().map { (current, goals, publication) ->
            val (reserve, changed) = publication
            try {
                val date = today()
                val now = Instant.ofEpochMilli(clock())
                if (!local && (!goals || !current.input.readyInsteadOf(reserve, profile, now, changed))) return@map null
                val result = current.input.summary(date, now, current.cash(date), missingClose)
                if (reserve == null || result !is PortfolioSummaryResult.Success) result
                else PortfolioSummaryResult.Success(result.summary.withComposition(reserve, current.input.ownExposure))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed(e)
            } catch (e: OutOfMemoryError) {
                failed(e)
            }
        }.catch { emit(failed(it)) }
        if (local) return own
        return own.map { it as? PortfolioSummaryResult.Success }.distinctUntilChanged()
            .flatMapLatest { if (it == null) published else flowOf(it) }
    }

    /** Se decide con los mismos datos con los que se va a calcular; sin nada publicado, mejor lo que se tenga. */
    private suspend fun EngineInput.readyInsteadOf(reserve: PortfolioSummary?, profile: String, now: Instant, edited: Boolean): Boolean {
        if (missingValuations) return false
        if (reserve == null) return true
        val publishedAt = reserve.pricesUpdated?.let { parseSummaryTime(it) }
        // Si el ordenador lleva días sin publicar, no se espera a lo que ningún proveedor da.
        val abandoned = (publishedAt ?: parseSummaryTime(reserve.generated))?.let { it < now.minus(RESERVE_DAYS, ChronoUnit.DAYS) } != false
        val own = if (abandoned) pricesAt else oldestPriceAt
        if (!edited && own != null && publishedAt != null && publishedAt > own) return false
        val firstCloses = market.closes.groupingBy { it.productoId }.fold("9999-12-31") { first, row -> minOf(first, row.fecha) }
            .mapValues { LocalDate.parse(it.value) }
        val missing = db.missingHistory(profile, now.atZone(java.time.ZoneOffset.UTC).toLocalDate(), firstCloses,
            series.mapTo(mutableSetOf()) { it.clave }, onlyUnasked = abandoned)
        if (missing.isNotEmpty()) android.util.Log.i("EnginePortfolio", "Falta historial de $missing: se muestra lo publicado")
        return missing.isEmpty()
    }

    /** Solo el tipo del fallo: el mensaje podría llevar importes. */
    private fun failed(error: Throwable): PortfolioSummaryResult {
        android.util.Log.e("EnginePortfolio", "No se ha podido calcular la cartera: ${error.javaClass.simpleName}")
        return PortfolioSummaryResult.Error("No se ha podido calcular la cartera.")
    }

    /** Lo que se puede repartir en el objetivo. */
    suspend fun allocationCandidates(): List<CandidatoReparto> = withContext(Dispatchers.Default) {
        val current = calculation(investments.profile()).first()
        val date = today()
        candidatosReparto(current.input.input(date, current.cash(date)) { _, _ -> })
    }
}
