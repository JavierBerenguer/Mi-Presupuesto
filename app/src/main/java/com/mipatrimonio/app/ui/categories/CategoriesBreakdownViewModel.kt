package com.mipatrimonio.app.ui.categories

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mipatrimonio.app.data.db.SyncMovimientoEntity
import com.mipatrimonio.app.data.db.SyncProductoEntity
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.data.repository.SettingsRepository
import com.mipatrimonio.app.data.sync.SyncRepository
import com.mipatrimonio.app.data.sync.mapInvestmentCashFlows
import com.mipatrimonio.app.domain.calc.CategoryBreakdown
import com.mipatrimonio.app.domain.calc.CategoryBreakdownResult
import com.mipatrimonio.app.domain.calc.prepareStatisticsTransactions
import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.Category
import com.mipatrimonio.app.domain.model.Transaction
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update

data class CategoriesBreakdownState(
    val breakdown: CategoryBreakdownResult,
    val accounts: List<Account>,
    val categories: List<Category>,
    val baseCurrency: String,
    val hideAmounts: Boolean,
    val investmentMovements: Map<String, SyncMovimientoEntity> = emptyMap(),
    val investmentProducts: Map<String, SyncProductoEntity> = emptyMap(),
)

class CategoriesBreakdownViewModel(
    ledger: LedgerRepository,
    settings: SettingsRepository,
    sync: SyncRepository? = null,
    initialMonth: YearMonth = YearMonth.now(),
) : ViewModel() {
    private val month = MutableStateFlow(initialMonth)
    private val movements = sync?.movimientos ?: flowOf(emptyList())
    private val products = sync?.productos ?: flowOf(emptyList())
    private val input = combine(ledger.transactions, ledger.accounts, ledger.categories, movements) { transactions, accounts, categories, remote ->
        val flows = mapInvestmentCashFlows(remote, accounts)
        StatisticsInput(
            prepareStatisticsTransactions(transactions, accounts, flows, categories),
            accounts,
            categories,
            remote.associateBy { it.id },
        )
    }

    val state: StateFlow<CategoriesBreakdownState?> = combine(input, settings.settings, month, products) { data, config, selectedMonth, products ->
        CategoriesBreakdownState(
            breakdown = CategoryBreakdown.calculate(data.transactions, data.categories, config.baseCurrency, selectedMonth, LocalDate.now()),
            accounts = data.accounts,
            categories = data.categories,
            baseCurrency = config.baseCurrency,
            hideAmounts = config.hideAmounts,
            investmentMovements = data.investmentMovements,
            investmentProducts = products.associateBy { it.id },
        )
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun previousMonth() = month.update { it.minusMonths(1) }

    fun nextMonth() = month.update { it.plusMonths(1) }

    private data class StatisticsInput(
        val transactions: List<Transaction>,
        val accounts: List<Account>,
        val categories: List<Category>,
        val investmentMovements: Map<String, SyncMovimientoEntity>,
    )
}
