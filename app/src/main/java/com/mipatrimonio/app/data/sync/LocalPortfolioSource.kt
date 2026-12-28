package com.mipatrimonio.app.data.sync

import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.domain.calc.RoundUpCalculator
import com.mipatrimonio.app.domain.calc.motor.CandidatoReparto
import com.mipatrimonio.app.domain.calc.motor.candidatosReparto
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.withContext

/** La cartera de quien usa solo la app: la calcula el motor con lo guardado en el móvil. */
class LocalPortfolioSource internal constructor(
    investments: LocalInvestments, ledger: LedgerRepository, scope: CoroutineScope,
    private val clock: () -> Long, private val today: () -> LocalDate, productTypes: Map<String, String>,
    private val missingClose: (LocalDate, String) -> String,
) {
    private class Calculation(val input: LocalEngineInput, val cash: (LocalDate) -> EngineAccounts)

    private val calculation: Flow<Calculation> by lazy {
        val roundUps = combine(ledger.roundUpRecords, ledger.roundUpStructures) { records, structures -> records to structures }
        val balances = combine(ledger.accountBalances, roundUps) { balances, rounding -> balances to rounding }
        combine(investments.engineInput(productTypes), ledger.accounts, ledger.transactions, ledger.transfers, balances) {
                input, accounts, transactions, transfers, (records, rounding) ->
            Calculation(input) { date ->
                val pending = RoundUpCalculator.pendingByAccount(accounts, transactions, rounding.first, rounding.second)
                engineAccounts(accounts, transactions, transfers, records, input.rows, pending, date)
            }
        }
    }

    /** Un solo cálculo para todas las pantallas. */
    @OptIn(FlowPreview::class)
    internal val summary: Flow<PortfolioSummaryResult?> by lazy {
        calculation.debounce(100).conflate().map { current ->
            try {
                val date = today()
                current.input.summary(date, Instant.ofEpochMilli(clock()), current.cash(date), missingClose)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed(e)
            } catch (e: OutOfMemoryError) {
                failed(e)
            }
        }.catch { emit(failed(it)) }
            .shareIn(scope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), replay = 1)
    }

    /** Solo el tipo del fallo: el mensaje podría llevar importes. */
    private fun failed(error: Throwable): PortfolioSummaryResult {
        android.util.Log.e("LocalPortfolio", "No se ha podido calcular la cartera: ${error.javaClass.simpleName}")
        return PortfolioSummaryResult.Error("No se ha podido calcular la cartera local.")
    }

    /** Lo que se puede repartir en el objetivo. */
    suspend fun allocationCandidates(): List<CandidatoReparto> = withContext(Dispatchers.Default) {
        val current = calculation.first()
        val date = today()
        candidatosReparto(current.input.input(date, current.cash(date)) { _, _ -> })
    }
}
