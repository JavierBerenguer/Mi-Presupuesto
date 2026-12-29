package com.mipatrimonio.app.data.sync

import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.prices.historyReady
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.domain.calc.RoundUpCalculator
import com.mipatrimonio.app.domain.calc.motor.CandidatoReparto
import com.mipatrimonio.app.domain.calc.motor.candidatosReparto
import java.time.Instant
import java.time.LocalDate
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

class EnginePortfolioSource internal constructor(
    private val investments: LocalInvestments, private val ledger: LedgerRepository, private val db: AppDatabase,
    private val clock: () -> Long, private val today: () -> LocalDate, private val productTypes: Map<String, String>,
    private val missingClose: (LocalDate, String) -> String,
) {
    private class Calculation(val input: EngineInput, val cash: (LocalDate) -> EngineAccounts)

    private fun calculation(profile: String): Flow<Calculation> {
        val roundUps = combine(ledger.roundUpRecords, ledger.roundUpStructures) { records, structures -> records to structures }
        val balances = combine(ledger.accountBalances, roundUps) { balances, rounding -> balances to rounding }
        return combine(investments.engineInput(productTypes, profile), ledger.accounts, ledger.transactions, ledger.transfers, balances) {
                input, accounts, transactions, transfers, (records, rounding) ->
            Calculation(input) { date ->
                val pending = RoundUpCalculator.pendingByAccount(accounts, transactions, rounding.first, rounding.second)
                engineAccounts(accounts, transactions, transfers, records, input.rows, pending, date)
            }
        }
    }

    private data class Calculated(val result: PortfolioSummaryResult?)

    @OptIn(FlowPreview::class)
    internal fun summary(profile: String, published: Flow<PortfolioSummaryResult?>): Flow<PortfolioSummaryResult?> {
        val dao = db.syncDao()
        val local = profile == LOCAL_PROFILE
        val received = if (local) flowOf(true) else combine(
            dao.observeGoalsReceived().distinctUntilChanged(), dao.observeHasHistory(), dao.observeAttempt(profile),
        ) { goals, _, _ -> goals }
        var initial = true
        val own = combine(calculation(profile), received, ::Pair).debounce {
            val delay = if (initial && !local) 0L else 100L
            initial = false
            delay
        }.conflate().map { (current, goals) ->
            try {
                val date = today()
                val now = Instant.ofEpochMilli(clock())
                if (!local && (!goals || current.input.missingValuations ||
                        !db.historyReady(profile, now.atZone(java.time.ZoneOffset.UTC).toLocalDate()))) {
                    return@map null
                }
                Calculated(current.input.summary(date, now, current.cash(date), missingClose))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed(e)
            } catch (e: OutOfMemoryError) {
                failed(e)
            }
        }.catch { emit(failed(it)) }
        if (local) return own.map { it?.result }
        return own.distinctUntilChanged().flatMapLatest { calculated ->
            if (calculated == null || calculated.result is PortfolioSummaryResult.Error) published
            else flowOf(calculated.result)
        }
    }

    /** Solo el tipo del fallo: el mensaje podría llevar importes. */
    private fun failed(error: Throwable): Calculated {
        android.util.Log.e("EnginePortfolio", "No se ha podido calcular la cartera: ${error.javaClass.simpleName}")
        return Calculated(PortfolioSummaryResult.Error("No se ha podido calcular la cartera local."))
    }

    /** Lo que se puede repartir en el objetivo. */
    suspend fun allocationCandidates(): List<CandidatoReparto> = withContext(Dispatchers.Default) {
        val current = calculation(LOCAL_PROFILE).first()
        val date = today()
        candidatosReparto(current.input.input(date, current.cash(date)) { _, _ -> })
    }
}
