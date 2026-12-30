package com.mipatrimonio.app.ui.portfolio

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mipatrimonio.app.data.db.SyncMovimientoEntity
import com.mipatrimonio.app.data.db.SyncProductoEntity
import com.mipatrimonio.app.data.db.SyncValoracionEntity
import com.mipatrimonio.app.data.sync.InvestmentMovementRules
import com.mipatrimonio.app.data.sync.MonthlyReturnRules
import com.mipatrimonio.app.data.sync.PortfolioEditor
import com.mipatrimonio.app.data.sync.monthlyReturns
import com.mipatrimonio.app.domain.model.MoneyMath
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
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
internal data class ReturnPreview(val total: Long, val unit: Long, val estimate: Long?)

internal class ReturnHistory(
    val product: SyncProductoEntity,
    private val movements: List<SyncMovimientoEntity>,
    private val valuations: List<SyncValoracionEntity>,
    private val today: LocalDate,
) {
    private val trades = movements.filter { it.productoId == product.id && it.tipo in listOf("compra", "venta") }
        .sortedBy { it.fecha }
    val missing = trades.firstOrNull { (it.unidades.toBigDecimalOrNull()?.signum() ?: 0) <= 0 }
    val firstPurchase = trades.firstOrNull { it.tipo == "compra" }
    val months = buildList<YearMonth> {
        val first = firstPurchase ?: return@buildList
        if (missing != null) return@buildList
        var month = YearMonth.from(LocalDate.ofEpochDay(first.fecha))
        while (month < YearMonth.from(today)) {
            if (units(month) > BigDecimal("1e-9")) add(month)
            month = month.plusMonths(1)
        }
    }
    val years = months.map { it.year }.distinct().reversed()
    val rates = product.monthlyReturns().mapNotNull { (key, value) ->
        runCatching { YearMonth.parse(key) }.getOrNull()?.let { it to value }
    }.toMap()
    val totals = valuations.mapNotNull { row ->
        val date = LocalDate.parse(row.fecha)
        if (date.dayOfMonth == date.lengthOfMonth() && row.valorMinor != null) YearMonth.from(date) to row.valorMinor else null
    }.toMap()
    val byYear = (rates.keys + totals.keys).sortedDescending().groupBy { it.year }

    fun monthInYear(month: YearMonth, year: Int): YearMonth =
        month.withYear(year).takeIf { it in months } ?: months.last { it.year == year }

    fun draft(month: YearMonth) = ReturnDraft(
        month, rates[month]?.let { MoneyMath.toInput(it) }.orEmpty(),
        totals[month]?.let { MoneyMath.toInput(it, "EUR") }.orEmpty(),
    )

    private fun units(month: YearMonth) = InvestmentMovementRules.unitsAt(product.id, month.atEndOfMonth(), movements)

    fun preview(draft: ReturnDraft): ReturnPreview? {
        if (draft.percentage.isBlank()) return null
        val estimate = calculate(draft, "")
        val total = (if (draft.total.isBlank()) estimate else calculate(draft, draft.total)) ?: return null
        val unit = BigDecimal.valueOf(total).divide(units(draft.month), 0, RoundingMode.HALF_EVEN)
        if (unit > BigDecimal.valueOf(Long.MAX_VALUE)) return null
        return ReturnPreview(total, unit.longValueExact(), estimate?.takeIf { it != total })
    }

    private fun calculate(draft: ReturnDraft, total: String): Long? = try {
        MonthlyReturnRules.calculate(product, draft.month.toString(), draft.percentage, total, movements, valuations, today).second
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: ArithmeticException) {
        null
    }

    fun replaced(month: YearMonth) = MonthlyReturnRules.replaced(product, month.toString(), valuations)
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
    private val history = combine(editor.operationData, editor.valuations) { data, values ->
        val (market, movements) = data ?: return@combine null
        val product = market.products.find { it.id == productId && it.tipo == "private_equity" } ?: return@combine null
        ReturnHistory(
            product, movements.filter {
                it.perfilId == product.perfilId && it.deletedAt == null && (it.productoId == productId || it.destinoId == productId)
            },
            values.filter { it.perfilId == product.perfilId && it.productoId == productId }, editor.today(),
        )
    }.flowOn(Dispatchers.Default)
    val uiState = combine(history, edit) { data, form -> data?.let { ReturnState(it, form) } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun update(draft: ReturnDraft?) {
        if (!edit.value.busy) edit.value = ReturnEdit(draft)
    }

    fun save(draft: ReturnDraft) = write(draft.month, false) {
        editor.saveReturn(productId, draft.month.toString(), draft.percentage, draft.total)
    }

    fun delete(month: YearMonth) = write(month, true) {
        editor.deleteReturn(productId, month.toString())
    }

    private fun write(month: YearMonth, deleting: Boolean, action: suspend () -> Unit) {
        if (edit.value.busy) return
        val draft = uiState.value?.draft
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
