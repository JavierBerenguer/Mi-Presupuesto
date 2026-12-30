package com.mipatrimonio.app.ui.portfolio

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mipatrimonio.app.data.db.SyncProductoEntity
import com.mipatrimonio.app.data.sync.PeriodicError
import com.mipatrimonio.app.data.sync.PeriodicPlan
import com.mipatrimonio.app.data.sync.PeriodicRequest
import com.mipatrimonio.app.data.sync.cash
import com.mipatrimonio.app.domain.model.Account
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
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
)

internal data class PeriodicOptions(val products: List<SyncProductoEntity>, val accounts: List<Account>)

internal class PeriodicViewModel(
    productId: String?,
    today: LocalDate,
    products: Flow<List<SyncProductoEntity>>,
    accounts: Flow<List<Account>>,
    private val review: suspend (PeriodicRequest) -> PeriodicPlan,
    private val create: suspend (PeriodicRequest) -> PeriodicPlan,
) : ViewModel() {
    val options = combine(products, accounts) { rows, ledger ->
        PeriodicOptions(
            rows.filter { !it.cash && it.deletedAt == null },
            ledger.filter { !it.archived && it.currency == "EUR" },
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val state = MutableStateFlow(PeriodicState(
        PeriodicRequest(productId.orEmpty(), "", "1", today.withDayOfMonth(1).toString(), today.toString()),
    ))
    val uiState = state.asStateFlow()

    fun edit(request: PeriodicRequest) {
        if (!state.value.busy && state.value.saved == null) state.value = PeriodicState(request)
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
        viewModelScope.launch {
            state.value = try {
                if (save) pending.copy(saved = create(request), busy = false)
                else pending.copy(plan = review(request), busy = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: PeriodicError) {
                pending.copy(plan = e.revisedPlan ?: pending.plan, busy = false, error = e)
            } catch (e: Exception) {
                pending.copy(busy = false, error = e)
            }
        }
    }
}
