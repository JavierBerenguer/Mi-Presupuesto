package com.mipatrimonio.app.ui.movements

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.data.repository.SettingsRepository
import com.mipatrimonio.app.data.sync.SyncRepository
import com.mipatrimonio.app.data.sync.mapLiquidityMovements
import com.mipatrimonio.app.domain.calc.MovementsBalanceCalculator
import com.mipatrimonio.app.domain.calc.RoundUpCalculator
import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.Category
import com.mipatrimonio.app.domain.model.Transaction
import com.mipatrimonio.app.domain.model.TransactionSource
import com.mipatrimonio.app.domain.model.InvestmentKind
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID

data class MovementsUiState(
    val isLoading: Boolean = true,
    val accounts: List<Account> = emptyList(),
    val categories: List<Category> = emptyList(),
    val allItems: List<MovementItem> = emptyList(),
    val visibleItems: List<MovementItem> = emptyList(),
    val filters: MovementFilters = MovementFilters(),
    val baseCurrency: String = "EUR",
    val error: String? = null,
    val selectedMonth: YearMonth = YearMonth.now(),
    val dayGroups: List<MovementDayGroup> = emptyList(),
    val hideAmounts: Boolean = false,
    val balanceMinor: Long = 0,
    val includedAccountIds: Set<String> = emptySet(),
    val visibleAccounts: List<Account> = emptyList(),
    val visibleAllAccounts: Boolean = true,
    val visibleAccountIds: Set<String> = emptySet(),
    val allFilteredItemsHiddenByAccounts: Boolean = false,
    val selectedIds: Set<String> = emptySet(),
    val roundUpPendingMinor: Long = 0L,
) {
    val activeAccounts: List<Account> get() = accounts.filter { !it.archived && it.useInApp }
    val hasActiveFilters: Boolean get() = filters != MovementFilters()
}

class MovementsViewModel(
    private val ledger: LedgerRepository,
    private val settings: SettingsRepository,
    private val sync: SyncRepository? = null,
    private val today: () -> LocalDate = LocalDate::now,
) : ViewModel() {
    private data class SourceData(
        val accounts: List<Account>,
        val categories: List<Category>,
        val items: List<MovementItem>,
        val baseCurrency: String,
        val hideAmounts: Boolean,
        val transactions: List<com.mipatrimonio.app.domain.model.Transaction>,
        val transfers: List<com.mipatrimonio.app.domain.model.Transfer>,
        val includedAccountIds: Set<String>,
        val allAccounts: Boolean,
        val visibleAllAccounts: Boolean,
        val visibleAccountIds: Set<String>,
        val roundUpRecords: List<com.mipatrimonio.app.domain.notifications.NotificationRecord>,
        val roundUpStructures: List<com.mipatrimonio.app.domain.notifications.NotificationStructure>,
        val liquidity: List<com.mipatrimonio.app.domain.calc.LiquidityMovement>,
    )

    private data class LedgerData(
        val accounts: List<Account>,
        val categories: List<Category>,
        val transactions: List<com.mipatrimonio.app.domain.model.Transaction>,
        val transfers: List<com.mipatrimonio.app.domain.model.Transfer>,
    )

    private val filters = MutableStateFlow(MovementFilters())
    private val error = MutableStateFlow<String?>(null)
    private val selectedMonth = MutableStateFlow(YearMonth.now())
    private val selectedIds = MutableStateFlow<Set<String>>(emptySet())

    private val ledgerData = combine(
        ledger.accounts,
        ledger.categories,
        ledger.transactions,
        ledger.transfers,
    ) { accounts, categories, transactions, transfers ->
        LedgerData(accounts, categories, transactions, transfers)
    }

    private val accountMovements = sync?.accountMovements ?: flowOf(emptyList())
    private val syncProducts = sync?.productos ?: flowOf(emptyList())

    private val roundUpData = combine(ledger.roundUpRecords, ledger.roundUpStructures) { records, structures -> records to structures }
    private val baseSourceData = combine(
        ledgerData, settings.settings, accountMovements, syncProducts,
    ) { ledgerData, currentSettings, accountMovements, remoteProducts ->
        val remoteMovements = accountMovements.filter { it.perfilId == currentSettings.investmentProfile }
        val existingTransactionIds = ledgerData.transactions.mapTo(hashSetOf(), Transaction::id)
        val investmentCategories = ledgerData.categories.mapNotNull { category ->
            category.investmentKind?.let { it to category.id }
        }.toMap()
        val retainedSelection = selectedIds.value.intersect(existingTransactionIds)
        if (retainedSelection != selectedIds.value) selectedIds.value = retainedSelection
        SourceData(
            accounts = ledgerData.accounts,
            categories = ledgerData.categories,
            items = attachTransactionGroups(ledgerData.transactions) + ledgerData.transfers.map(MovementItem::Move) +
                mapLiquidityMovements(remoteMovements, ledgerData.accounts).entries.mapNotNull { entry ->
                    val movement = remoteMovements.firstOrNull { it.id == entry.id } ?: return@mapNotNull null
                    val product = remoteProducts.firstOrNull { it.id == movement.productoId }
                    MovementItem.Liquidity(
                        movement, product?.nombre.orEmpty(),
                        entry.accountId, entry.effectMinor,
                        InvestmentKind.fromMovementType(movement.tipo)?.let(investmentCategories::get),
                        productType = product?.tipo,
                    )
                },
            baseCurrency = currentSettings.baseCurrency,
            hideAmounts = currentSettings.hideAmounts,
            transactions = ledgerData.transactions,
            transfers = ledgerData.transfers,
            includedAccountIds = currentSettings.movementsIncludedAccountIds,
            allAccounts = currentSettings.movementsAllAccounts,
            visibleAllAccounts = currentSettings.movementsVisibleAllAccounts,
            visibleAccountIds = currentSettings.movementsVisibleAccountIds,
            roundUpRecords = emptyList(),
            roundUpStructures = emptyList(),
            liquidity = mapLiquidityMovements(accountMovements, ledgerData.accounts).entries,
        )
    }
    private val sourceData = combine(baseSourceData, roundUpData) { data, roundUp ->
        data.copy(roundUpRecords = roundUp.first, roundUpStructures = roundUp.second)
    }

    val uiState: StateFlow<MovementsUiState> = combine(
        sourceData, filters, error, selectedMonth, selectedIds,
    ) { data, currentFilters, currentError, month, currentSelectedIds ->
        val currentDate = today()
        val monthFilters = currentFilters.copy(
            from = maxOf(currentFilters.from ?: month.atDay(1), month.atDay(1)),
            to = minOf(currentFilters.to ?: month.atEndOfMonth(), month.atEndOfMonth()),
        )
        val filteredItems = applyFilters(data.items, monthFilters, data.accounts, data.categories)
        val existingAccountIds = data.accounts.mapTo(hashSetOf(), Account::id)
        val storedVisibleIds = data.visibleAccountIds.intersect(existingAccountIds)
        val effectiveAllVisible = data.visibleAllAccounts ||
            (data.visibleAccountIds.isNotEmpty() && storedVisibleIds.isEmpty())
        val visible = if (effectiveAllVisible) filteredItems else {
            filteredItems.filter { item -> movementAccountIds(item).any(storedVisibleIds::contains) }
        }
        val visibleAccounts = visibleAccountChoices(data.accounts, data.items)
        val includedAccounts = if (data.allAccounts) {
            data.accounts.filter { !it.archived && it.useInApp }
        } else {
            data.accounts.filter { !it.archived && it.id in data.includedAccountIds }
        }
        val pendingByAccount = RoundUpCalculator.pendingByAccount(
            data.accounts, data.transactions, data.roundUpRecords, data.roundUpStructures,
        )
        val roundUpPending = if (data.baseCurrency == "EUR") includedAccounts.fold(0L) { total, account ->
            Math.addExact(total, pendingByAccount[account.id] ?: 0L)
        } else 0L
        val rawBalance = MovementsBalanceCalculator.calculate(
            includedAccounts = includedAccounts,
            transactions = data.transactions,
            transfers = data.transfers,
            selectedMonth = month,
            baseCurrency = data.baseCurrency,
            today = currentDate,
            liquidityMovements = data.liquidity,
        )
        MovementsUiState(
            isLoading = false,
            accounts = data.accounts,
            categories = data.categories,
            allItems = data.items,
            visibleItems = visible,
            filters = currentFilters,
            baseCurrency = data.baseCurrency,
            error = currentError,
            selectedMonth = month,
            dayGroups = groupMovementsByDay(visible, data.baseCurrency),
            hideAmounts = data.hideAmounts,
            balanceMinor = Math.subtractExact(rawBalance, roundUpPending),
            includedAccountIds = includedAccounts.mapTo(hashSetOf(), Account::id),
            visibleAccounts = visibleAccounts,
            visibleAllAccounts = effectiveAllVisible,
            visibleAccountIds = if (effectiveAllVisible) visibleAccounts.mapTo(linkedSetOf(), Account::id)
                else storedVisibleIds,
            allFilteredItemsHiddenByAccounts = filteredItems.isNotEmpty() && visible.isEmpty(),
            selectedIds = currentSelectedIds.intersect(data.transactions.mapTo(hashSetOf(), Transaction::id)),
            roundUpPendingMinor = roundUpPending,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = MovementsUiState(),
    )

    fun setQuery(query: String) {
        filters.value = filters.value.copy(query = query)
    }

    fun setKind(kind: KindFilter) {
        filters.value = filters.value.copy(kind = kind)
    }

    fun setFilters(newFilters: MovementFilters) {
        filters.value = newFilters
    }

    fun clearFilters() {
        filters.value = MovementFilters()
    }

    fun previousMonth() {
        selectedMonth.value = selectedMonth.value.minusMonths(1)
    }

    fun nextMonth() {
        selectedMonth.value = selectedMonth.value.plusMonths(1)
    }

    fun setMonth(month: YearMonth) {
        selectedMonth.value = month
    }

    fun setSource(source: SourceFilter) {
        filters.value = filters.value.copy(source = source)
    }

    fun clearError() {
        error.value = null
    }

    private val refreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = refreshing

    /** Deslizar hacia abajo: sincroniza con Supabase (los movimientos de Rumbo llegan así). */
    fun refresh() {
        val repository = sync ?: return
        viewModelScope.launch {
            refreshing.value = true
            runCatching { repository.synchronize() }.onFailure { error.value = it.message }
            refreshing.value = false
        }
    }

    fun startSelection(id: String) {
        selectedIds.value = setOf(id)
    }

    fun toggleSelection(id: String) {
        selectedIds.value = selectedIds.value.toMutableSet().apply {
            if (!add(id)) remove(id)
        }
    }

    fun clearSelection() {
        selectedIds.value = emptySet()
    }

    fun groupSelected(parentId: String) {
        val ids = selectedIds.value
        viewModelScope.launch {
            runCatching { ledger.groupTransactions(parentId, ids.filter { it != parentId }) }
                .onSuccess { selectedIds.value = emptySet() }
                .onFailure { error.value = it.message }
        }
    }

    fun ungroup(parentId: String) = viewModelScope.launch {
        runCatching { ledger.ungroup(parentId) }.onFailure { error.value = it.message }
    }

    fun removeFromGroup(childId: String) = viewModelScope.launch {
        runCatching { ledger.removeFromGroup(childId) }.onFailure { error.value = it.message }
    }

    fun setAllVisibleAccounts(enabled: Boolean) = updateSetting {
        settings.setMovementsVisibleAccounts(enabled, emptySet())
    }

    fun toggleVisibleAccount(accountId: String) = updateSetting {
        val state = uiState.value
        val allChoiceIds = state.visibleAccounts.mapTo(linkedSetOf(), Account::id)
        val selected = if (state.visibleAllAccounts) {
            allChoiceIds - accountId
        } else {
            state.visibleAccountIds.toMutableSet().apply {
                if (!add(accountId)) remove(accountId)
            }
        }
        val selectsAll = allChoiceIds.isNotEmpty() && selected.containsAll(allChoiceIds)
        settings.setMovementsVisibleAccounts(selectsAll, if (selectsAll) emptySet() else selected)
    }

    private fun updateSetting(update: suspend () -> Unit) {
        viewModelScope.launch {
            runCatching { update() }.onFailure { error.value = it.message }
        }
    }

    fun duplicate(transaction: Transaction) {
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            runCatching {
                ledger.saveTransaction(
                    transaction.copy(
                        id = UUID.randomUUID().toString(),
                        date = today(),
                        source = TransactionSource.MANUAL,
                        createdAt = now,
                        updatedAt = now,
                        groupParentId = null,
                    ),
                )
            }.onFailure { error.value = it.message }
        }
    }

    fun delete(item: MovementItem) {
        viewModelScope.launch {
            runCatching {
                when (item) {
                    is MovementItem.Tx -> ledger.deleteTransaction(item.transaction.id)
                    is MovementItem.Move -> ledger.deleteTransfer(item.transfer.id)
                    is MovementItem.Liquidity -> sync?.borrarMovimientoInversion(item.movement.id)
                }
            }.onFailure { error.value = it.message }
        }
    }
}

private fun attachTransactionGroups(transactions: List<Transaction>): List<MovementItem.Tx> {
    val byId = transactions.associateBy(Transaction::id)
    val childrenByParent = transactions.filter { it.groupParentId in byId }
        .groupBy { requireNotNull(it.groupParentId) }
    return transactions.mapNotNull { transaction ->
        if (transaction.groupParentId in byId) null
        else MovementItem.Tx(transaction, childrenByParent[transaction.id].orEmpty())
    }
}
