package com.mipatrimonio.app.ui.budgets

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mipatrimonio.app.data.repository.ArchivedBudgetCategoryException
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.data.repository.SettingsRepository
import com.mipatrimonio.app.data.sync.SyncRepository
import com.mipatrimonio.app.data.sync.mapInvestmentCashFlows
import com.mipatrimonio.app.domain.calc.BudgetCalculator
import com.mipatrimonio.app.domain.calc.BudgetStatus
import com.mipatrimonio.app.domain.model.Budget
import com.mipatrimonio.app.domain.model.BudgetCategoryRule
import com.mipatrimonio.app.domain.model.BudgetPeriod
import com.mipatrimonio.app.domain.model.Category
import com.mipatrimonio.app.domain.model.MoneyMath
import com.mipatrimonio.app.domain.model.Transaction
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class BudgetsUiState(
    val loading: Boolean = true,
    val statuses: List<BudgetStatus> = emptyList(),
    val budgets: List<Budget> = emptyList(),
    val transactions: List<Transaction> = emptyList(),
    val categories: List<Category> = emptyList(),
    val baseCurrency: String = "EUR",
    val hideAmounts: Boolean = false,
    val selectedMonth: YearMonth,
    val today: LocalDate,
    val historyByBudgetId: Map<String, List<BudgetStatus>> = emptyMap(),
)

data class BudgetDraft(
    val id: String? = null,
    val name: String = "",
    val amount: String = "",
    val currency: String = "EUR",
    val period: BudgetPeriod = BudgetPeriod.MENSUAL,
    val startDate: LocalDate,
    val endDate: LocalDate? = null,
    val alertThresholdPct: Int = 90,
    val categoryRules: List<BudgetCategoryRule> = emptyList(),
    val needsCategories: Boolean = false,
)

sealed interface BudgetSaveResult {
    data object Success : BudgetSaveResult
    data object InvalidName : BudgetSaveResult
    data object InvalidLimit : BudgetSaveResult
    data object InvalidDates : BudgetSaveResult
    data object MissingUniqueEnd : BudgetSaveResult
    data object InvalidThreshold : BudgetSaveResult
    data object MissingCategories : BudgetSaveResult
    data object ArchivedCategory : BudgetSaveResult
    data object Duplicate : BudgetSaveResult
    data class Failure(val message: String?) : BudgetSaveResult
}

class BudgetsViewModel(
    private val ledger: LedgerRepository,
    settings: SettingsRepository,
    private val today: () -> LocalDate = LocalDate::now,
    sync: SyncRepository? = null,
) : ViewModel() {
    private val selectedMonth = MutableStateFlow(YearMonth.from(today()))

    var draft by mutableStateOf<BudgetDraft?>(null)
        private set

    /** Lo marcado en el selector; no pasa al borrador hasta aceptarlo. */
    var pendingRules by mutableStateOf<List<BudgetCategoryRule>>(emptyList())
        private set

    private val remoteMovements = sync?.movimientos ?: flowOf(emptyList())
    private val remoteProducts = sync?.productos ?: flowOf(emptyList())
    private val budgetTransactions = combine(
        ledger.transactions, ledger.accounts, ledger.categories, remoteMovements, remoteProducts,
    ) { transactions, accounts, categories, movements, products ->
        val namesByProduct = products.associate { it.id to it.nombre }
        BudgetCalculator.prepareTransactions(
            transactions, accounts, mapInvestmentCashFlows(movements, accounts), categories,
            productNames = movements.associate { it.id to namesByProduct[it.productoId].orEmpty() },
        )
    }

    val uiState: StateFlow<BudgetsUiState> = combine(
        ledger.budgets, budgetTransactions, ledger.categories, settings.settings, selectedMonth,
    ) { budgets, transactions, categories, config, month ->
        val currentDate = today()
        val statuses = budgets.asSequence()
            .filterNot(Budget::archived)
            .map { BudgetCalculator.status(it, transactions, categories, month.atDay(1), currentDate) }
            .filter(BudgetStatus::applies)
            .toList()
        BudgetsUiState(
            loading = false,
            statuses = statuses,
            budgets = budgets,
            transactions = transactions,
            categories = categories,
            baseCurrency = config.baseCurrency,
            hideAmounts = config.hideAmounts,
            selectedMonth = month,
            today = currentDate,
            historyByBudgetId = statuses.associate { status ->
                status.budget.id to budgetHistory(status, transactions, categories, currentDate)
            },
        )
    }.stateIn(
        viewModelScope, SharingStarted.WhileSubscribed(5_000),
        BudgetsUiState(selectedMonth = selectedMonth.value, today = today()),
    )

    fun previousMonth() { selectedMonth.value = selectedMonth.value.minusMonths(1) }
    fun nextMonth() { selectedMonth.value = selectedMonth.value.plusMonths(1) }

    fun startDraft(budget: Budget?, copyName: String? = null) {
        val state = uiState.value
        if (budget == null) {
            draft = BudgetDraft(currency = state.baseCurrency, startDate = today().withDayOfMonth(1))
            return
        }
        val byId = state.categories.associateBy(Category::id)
        val rules = budget.categoryRules.filter { rule ->
            val category = byId[rule.categoryId] ?: return@filter false
            copyName == null || !category.archived
        }
        draft = budget.toDraft().copy(
            id = if (copyName == null) budget.id else null,
            name = copyName ?: budget.name,
            categoryRules = rules,
            needsCategories = budget.categoryRules.isNotEmpty() && rules.isEmpty(),
        )
    }

    fun updateDraft(value: BudgetDraft) { draft = value }

    fun startCategories() { pendingRules = draft?.categoryRules.orEmpty() }

    fun updatePendingRules(rules: List<BudgetCategoryRule>) { pendingRules = rules }

    fun applyCategories() {
        draft = draft?.let {
            it.copy(categoryRules = pendingRules, needsCategories = it.needsCategories && pendingRules.isEmpty())
        }
    }

    fun save(draft: BudgetDraft, onResult: (BudgetSaveResult) -> Unit) {
        val state = uiState.value
        val built = buildBudget(draft, state.budgets)
        if (built.first != null) return onResult(requireNotNull(built.first))
        val budget = requireNotNull(built.second)
        viewModelScope.launch {
            runCatching { ledger.saveBudget(budget) }
                .onSuccess { onResult(BudgetSaveResult.Success) }
                .onFailure {
                    val error = if (it is ArchivedBudgetCategoryException) {
                        BudgetSaveResult.ArchivedCategory
                    } else BudgetSaveResult.Failure(it.message)
                    onResult(error)
                }
        }
    }

    fun setArchived(budget: Budget, archived: Boolean) {
        viewModelScope.launch { ledger.setBudgetArchived(budget.id, archived) }
    }

    fun delete(budget: Budget) { viewModelScope.launch { ledger.deleteBudget(budget.id) } }
}

private fun budgetHistory(
    current: BudgetStatus,
    transactions: List<Transaction>,
    categories: List<Category>,
    today: LocalDate,
): List<BudgetStatus> {
    val budget = current.budget
    if (budget.period == BudgetPeriod.UNICO || !current.applies) return emptyList()

    return BudgetCalculator.recentWindows(budget, current.range.endInclusive)
        .asReversed()
        .map { range ->
            if (range == current.range) {
                current
            } else {
                val status = BudgetCalculator.status(budget, transactions, categories, range.start, today)
                // status selecciona la primera ventana del mes; una semana posterior puede compartir el mes.
                if (status.range == range) status
                else BudgetCalculator.statusForRange(budget, transactions, categories, range, today)
            }
        }
}

private fun Budget.toDraft() = BudgetDraft(
    id, name, MoneyMath.toDecimal(limitMinor, currency).toPlainString(), currency, period, startDate, endDate,
    alertThresholdPct, categoryRules,
)

private fun buildBudget(
    draft: BudgetDraft,
    budgets: List<Budget>,
): Pair<BudgetSaveResult?, Budget?> {
    if (draft.needsCategories) return BudgetSaveResult.MissingCategories to null
    if (draft.name.isBlank()) return BudgetSaveResult.InvalidName to null
    val limit = runCatching { MoneyMath.parse(draft.amount)?.let { MoneyMath.toMinor(it, draft.currency) } }.getOrNull()
    if (limit == null || limit <= 0L) return BudgetSaveResult.InvalidLimit to null
    if (draft.endDate?.isBefore(draft.startDate) == true) return BudgetSaveResult.InvalidDates to null
    if (draft.period == BudgetPeriod.UNICO && draft.endDate == null) return BudgetSaveResult.MissingUniqueEnd to null
    if (draft.alertThresholdPct !in 50..100) return BudgetSaveResult.InvalidThreshold to null
    val existing = draft.id?.let { id -> budgets.find { it.id == id } }
    val budget = Budget(
        draft.id ?: UUID.randomUUID().toString(), draft.name.trim(), limit, existing?.currency ?: draft.currency,
        draft.period, draft.startDate, draft.endDate, draft.alertThresholdPct,
        draft.categoryRules.distinctBy(BudgetCategoryRule::categoryId), existing?.archived ?: false,
    )
    return if (isDuplicate(budgets, budget)) BudgetSaveResult.Duplicate to null else null to budget
}
