package com.mipatrimonio.app.ui.portfolio

import androidx.lifecycle.ViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.mipatrimonio.app.data.db.SyncProductoEntity
import com.mipatrimonio.app.data.sync.InvestmentMovementRules
import com.mipatrimonio.app.data.sync.PeriodicPlan
import com.mipatrimonio.app.data.sync.PeriodicRequest
import com.mipatrimonio.app.domain.model.Account
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

internal data class PeriodicState(
    val draft: PeriodicRequest,
    val plan: PeriodicPlan? = null,
    val busy: Boolean = false,
    val error: Exception? = null,
    val saved: PeriodicPlan? = null,
    val rechecked: Boolean = false,
)

internal data class PeriodicOptions(val products: List<SyncProductoEntity>, val accounts: List<Account>)

internal class PeriodicViewModel(
    productId: String?,
    today: LocalDate,
    products: Flow<List<SyncProductoEntity>>,
    accounts: Flow<List<Account>>,
    private val handle: SavedStateHandle = SavedStateHandle(),
    private val review: suspend (PeriodicRequest) -> PeriodicPlan,
    private val create: suspend (PeriodicRequest) -> PeriodicPlan,
) : ViewModel() {
    val options = combine(products, accounts) { rows, ledger ->
        PeriodicOptions(
            rows.filter(InvestmentMovementRules::canBuyPeriodically),
            ledger.filter { !it.archived && it.currency == "EUR" },
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private var search: Job? = null
    private val state = MutableStateFlow(PeriodicState(PeriodicRequest(
        handle.get<String>("product") ?: productId.orEmpty(),
        handle.get<String>("amount") ?: "", handle.get<String>("day") ?: "1",
        handle.get<LocalDate>("from") ?: today.withDayOfMonth(1),
        handle.get<LocalDate>("until") ?: today, handle["account"],
    )))
    val uiState = state.asStateFlow()

    fun edit(request: PeriodicRequest) {
        if (state.value.busy || state.value.saved != null) return
        handle["product"] = request.productId
        handle["amount"] = request.amount
        handle["day"] = request.day
        handle["from"] = request.from
        handle["until"] = request.until
        handle["account"] = request.accountId
        state.value = PeriodicState(request)
    }

    fun backToForm() {
        val current = state.value
        if (current.saved != null || current.busy && current.plan != null) return
        search?.cancel()
        state.value = PeriodicState(current.draft)
    }

    fun preview(request: PeriodicRequest) = submit(request, false)

    fun save() {
        val plan = state.value.plan ?: return
        if (plan.newCount > 0) submit(plan.request, true)
    }

    private fun submit(request: PeriodicRequest, save: Boolean) {
        val current = state.value
        if (current.busy || current.saved != null || save != (current.plan != null)) return
        val pending = current.copy(draft = request, busy = true, error = null)
        state.value = pending
        val job = viewModelScope.launch {
            val result = try {
                if (save) {
                    val actual = create(request)
                    pending.copy(plan = actual, saved = actual.takeIf { it.newCount > 0 }, busy = false, rechecked = true)
                } else pending.copy(plan = review(request), busy = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                pending.copy(busy = false, error = e)
            }
            if (state.value === pending) state.value = result
        }
        if (!save) search = job
    }
}
