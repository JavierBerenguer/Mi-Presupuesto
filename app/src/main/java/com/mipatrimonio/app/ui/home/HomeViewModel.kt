package com.mipatrimonio.app.ui.home

import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import com.mipatrimonio.app.data.prices.PriceRefreshRepository
import kotlinx.coroutines.flow.Flow
import com.mipatrimonio.app.data.repository.UndefinedAutomation
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.data.repository.SettingsRepository
import com.mipatrimonio.app.data.sync.SyncRepository
import com.mipatrimonio.app.data.sync.mapLiquidityMovements
import com.mipatrimonio.app.data.sync.mapInvestmentCashFlows
import com.mipatrimonio.app.data.sync.PortfolioSummaryResult
import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.AccountBalanceRecord
import com.mipatrimonio.app.domain.model.Budget
import com.mipatrimonio.app.domain.model.Category
import com.mipatrimonio.app.domain.model.Transaction
import com.mipatrimonio.app.domain.model.Transfer
import com.mipatrimonio.app.domain.notifications.NotificationRecord
import com.mipatrimonio.app.domain.notifications.NotificationStructure
import com.mipatrimonio.app.domain.usecase.Period
import java.time.LocalDate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class HomeViewModel(
    ledger: LedgerRepository,
    private val settings: SettingsRepository,
    private val sync: SyncRepository? = null,
    undefinedAutomation: Flow<UndefinedAutomation> = flowOf(UndefinedAutomation()),
    private val prices: PriceRefreshRepository? = null,
) : ViewModel() {
    private data class LedgerData(
        val accounts: List<Account>,
        val transactions: List<Transaction>,
        val transfers: List<Transfer>,
        val categories: List<Category>,
        val budgets: List<Budget>,
        val accountBalances: List<AccountBalanceRecord>,
        val roundUpRecords: List<NotificationRecord>,
        val roundUpStructures: List<NotificationStructure>,
    )
    private data class LedgerCore(
        val accounts: List<Account>, val transactions: List<Transaction>, val transfers: List<Transfer>,
        val categories: List<Category>, val budgets: List<Budget>,
    )

    private val selectedPeriod = MutableStateFlow(Period.MES)
    val period: StateFlow<Period> = selectedPeriod
    private val selectedEvolutionSeries = MutableStateFlow(EvolutionSeries.TOTAL)

    private val ledgerCoreData = combine(
        ledger.accounts, ledger.transactions, ledger.transfers, ledger.categories, ledger.budgets, ::LedgerCore,
    ).combine(ledger.accountBalances) { core, balances ->
        core to balances
    }
    private val roundUpData = combine(ledger.roundUpRecords, ledger.roundUpStructures) { records, structures -> records to structures }
    private val ledgerData = combine(ledgerCoreData, roundUpData) { (core, balances), (records, structures) ->
        LedgerData(core.accounts, core.transactions, core.transfers, core.categories, core.budgets, balances, records, structures)
    }
    private val accountMovements = sync?.accountMovements ?: flowOf(emptyList())
    private val remoteSummary = sync?.let { repository ->
        flow<PortfolioSummaryResult?> {
            // Quien solo lleva apuntes no espera al cálculo: sin productos, sus cifras no cambian.
            if (settings.settings.first().localOnly && repository.productos.first().isEmpty()) emit(null)
            emitAll(repository.portfolioSummary)
        }
    } ?: kotlinx.coroutines.flow.flowOf(null)
    private val summarySelection = combine(remoteSummary, selectedEvolutionSeries) { summary, selection ->
        summary to selection
    }
    /** `null` mientras no llega el primer dato. */
    val state: StateFlow<HomeState?> = combine(
        ledgerData, settings.settings, selectedPeriod, accountMovements, summarySelection,
    ) { l, config, period, movements, summaryAndSelection ->
        val (rawSummary, evolutionSelection) = summaryAndSelection
        val liquidity = mapLiquidityMovements(movements, l.accounts).entries
        val investmentCashFlows = mapInvestmentCashFlows(movements.filter { it.perfilId == config.investmentProfile }, l.accounts)
        val summary = (rawSummary as? PortfolioSummaryResult.Success)?.summary
        buildHomeState(
            baseCurrency = config.baseCurrency,
            accounts = l.accounts,
            transactions = l.transactions,
            transfers = l.transfers,
            categories = l.categories,
            budgets = l.budgets,
            today = LocalDate.now(),
            period = period,
            hideAmounts = config.hideAmounts,
            localOnly = config.localOnly,
            liquidityMovements = liquidity,
            investmentCashFlows = investmentCashFlows,
            portfolioSummary = summary,
            accountBalanceRecords = l.accountBalances,
            evolutionSeries = evolutionSelection,
            roundUpRecords = l.roundUpRecords,
            roundUpStructures = l.roundUpStructures,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Notificaciones y comercios por definir, para avisar en Inicio. */
    val automation: StateFlow<UndefinedAutomation> = undefinedAutomation
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), UndefinedAutomation())

    /** Categorías para nombrar y colorear la distribución de gastos. */
    val categories: StateFlow<List<Category>> = ledger.categories
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun selectPeriod(period: Period) {
        selectedPeriod.value = period
    }

    fun selectEvolutionSeries(series: EvolutionSeries) {
        selectedEvolutionSeries.value = series
    }

    fun setHideAmounts(hidden: Boolean) {
        viewModelScope.launch { settings.setHideAmounts(hidden) }
    }

    private val refreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = refreshing

    fun refresh() {
        val repository = sync ?: return
        val priceRepository = prices ?: return
        if (refreshing.value) return
        refreshing.value = true
        viewModelScope.launch {
            runCatching {
                repository.refreshPortfolio(priceRepository)
            }
            refreshing.value = false
        }
    }
}
