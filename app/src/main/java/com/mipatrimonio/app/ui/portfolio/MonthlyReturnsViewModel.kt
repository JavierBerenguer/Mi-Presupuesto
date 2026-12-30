package com.mipatrimonio.app.ui.portfolio

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mipatrimonio.app.data.db.SyncMovimientoEntity
import com.mipatrimonio.app.data.db.SyncProductoEntity
import com.mipatrimonio.app.data.db.SyncValoracionEntity
import com.mipatrimonio.app.data.sync.MonthlyReturnRules
import com.mipatrimonio.app.data.sync.PortfolioEditor
import com.mipatrimonio.app.domain.model.MoneyMath
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

internal fun proposedMonth(months: List<YearMonth>, recorded: Set<YearMonth>, saved: YearMonth?): YearMonth? {
    if (saved != null) {
        val before = saved.minusMonths(1)
        val after = saved.plusMonths(1)
        if (after in months && after !in recorded && before in recorded) return after
        if (before in months && before !in recorded) return before
    }
    val last = recorded.maxOrNull()
    return last?.let { months.firstOrNull { month -> month > it } } ?: months.lastOrNull()
}

internal data class ReturnDraft(val month: YearMonth, val percentage: String, val total: String)

internal class ReturnHistory(
    val product: SyncProductoEntity,
    movements: List<SyncMovimientoEntity>,
    valuations: List<SyncValoracionEntity>,
    today: LocalDate,
) {
    private val rules = MonthlyReturnRules(product, movements, valuations, today)
    val missing = rules.missing
    val firstPurchase = rules.firstPurchase
    val months = rules.months
    val years = months.map { it.year }.distinct().reversed()
    val rates = rules.rates
    val totals = rules.totals
    val byYear = (rates.keys + totals.keys).sortedDescending().groupBy { it.year }

    fun monthInYear(month: YearMonth, year: Int): YearMonth =
        month.withYear(year).takeIf { it in months } ?: months.last { it.year == year }

    fun draft(month: YearMonth) = ReturnDraft(
        month, rates[month]?.let { MoneyMath.toInput(it) }.orEmpty(),
        totals[month]?.let { MoneyMath.toInput(it, "EUR") }.orEmpty(),
    )

    fun preview(draft: ReturnDraft) = rules.evaluate(draft.month, draft.percentage, draft.total)
}

internal data class ReturnEdit(
    val draft: ReturnDraft? = null,
    val busy: Boolean = false,
    val done: YearMonth? = null,
    val deleted: Boolean = false,
    val failed: Boolean = false,
    val error: String? = null,
)

internal data class ReturnState(val history: ReturnHistory, val edit: ReturnEdit) {
    val draft = edit.draft?.takeIf { it.month in history.months } ?: proposedMonth(
        history.months, history.rates.keys, edit.done.takeUnless { edit.deleted },
    )?.let(history::draft)
}

internal class MonthlyReturnsViewModel(
    private val editor: PortfolioEditor,
    private val productId: String,
) : ViewModel() {
    private val edit = MutableStateFlow(ReturnEdit())
    val form = edit.asStateFlow()
    val history = combine(editor.operationData, editor.valuations) { data, values ->
        val (market, movements) = data ?: return@combine null
        val product = market.products.find { it.id == productId && it.tipo == "private_equity" } ?: return@combine null
        ReturnHistory(product, movements, values, editor.today())
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun update(draft: ReturnDraft) {
        if (!edit.value.busy) edit.value = ReturnEdit(draft)
    }

    fun save(draft: ReturnDraft) = write(draft.month, false, draft) {
        editor.saveReturn(productId, draft.month.toString(), draft.percentage, draft.total)
    }

    fun delete(month: YearMonth) = write(month, true, edit.value.draft) {
        editor.deleteReturn(productId, month.toString())
    }

    private fun write(month: YearMonth, deleting: Boolean, draft: ReturnDraft?, action: suspend () -> Unit) {
        if (edit.value.busy) return
        edit.value = ReturnEdit(draft, busy = true)
        viewModelScope.launch {
            edit.value = try {
                action()
                ReturnEdit(done = month, deleted = deleting)
            } catch (e: CancellationException) {
                throw e
            } catch (e: IllegalArgumentException) {
                ReturnEdit(draft, failed = true, error = e.message)
            } catch (_: Exception) {
                ReturnEdit(draft, failed = true)
            }
        }
    }
}
