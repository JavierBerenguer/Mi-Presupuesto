package com.mipatrimonio.app.ui.portfolio

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mipatrimonio.app.R
import com.mipatrimonio.app.data.db.SyncValoracionEntity
import com.mipatrimonio.app.data.sync.LocalInvestments
import com.mipatrimonio.app.domain.model.MoneyMath
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

internal data class ValuationDraft(
    val date: LocalDate,
    val value: String = "",
    val contributed: String = "",
    val original: SyncValoracionEntity? = null,
)

internal data class ValuationState(
    val draft: ValuationDraft? = null,
    val saving: Boolean = false,
    val error: String? = null,
    val errorRes: Int? = null,
    val deleted: Boolean = false,
)

internal class ValuationViewModel(
    private val repository: LocalInvestments,
    private val productId: String,
    private val today: () -> LocalDate = LocalDate::now,
) : ViewModel() {
    val valuations = repository.valuations.map { rows ->
        rows.filter { it.productoId == productId }.sortedByDescending { it.fecha }
    }
    private val state = MutableStateFlow(ValuationState())
    val uiState = state.asStateFlow()

    fun edit(row: SyncValoracionEntity?) {
        fun decimal(minor: Long?) = minor?.let { MoneyMath.toInput(it, "EUR") }.orEmpty()
        update(ValuationDraft(
            row?.let { LocalDate.parse(it.fecha) } ?: today(), decimal(row?.valorMinor),
            decimal(row?.aportadoMinor), row,
        ))
    }

    fun update(draft: ValuationDraft?) {
        if (!state.value.saving) state.value = ValuationState(draft)
    }

    fun save(hasPurchases: Boolean) {
        val draft = state.value.draft ?: return
        fun minor(input: String) = try {
            MoneyMath.parse(input)?.let { MoneyMath.toMinor(it, "EUR") }
        } catch (_: ArithmeticException) {
            null
        }
        val value = minor(draft.value) ?: return invalid(R.string.valuation_invalid)
        val contribution = when {
            hasPurchases -> draft.original?.aportadoMinor
            draft.contributed.isBlank() -> null
            else -> minor(draft.contributed) ?: return invalid(R.string.valuation_invalid_contribution)
        }
        write { repository.saveValuation(draft.original?.id, productId, draft.date, value, contribution) }
    }

    fun delete(id: String) = write { repository.deleteValuation(id) }
    fun deleteProduct() = write(deletingProduct = true) { repository.deleteProduct(productId) }

    private fun invalid(message: Int) {
        state.value = ValuationState(state.value.draft, errorRes = message)
    }

    private fun write(deletingProduct: Boolean = false, action: suspend () -> Unit) {
        val previous = state.value
        if (previous.saving || previous.deleted) return
        state.value = ValuationState(previous.draft, saving = true)
        viewModelScope.launch {
            state.value = try {
                action()
                ValuationState(deleted = deletingProduct)
            } catch (e: CancellationException) {
                throw e
            } catch (e: IllegalArgumentException) {
                ValuationState(previous.draft, error = e.message, errorRes = R.string.valuation_write_failed)
            } catch (_: Exception) {
                ValuationState(previous.draft, errorRes = R.string.valuation_write_failed)
            }
        }
    }
}
