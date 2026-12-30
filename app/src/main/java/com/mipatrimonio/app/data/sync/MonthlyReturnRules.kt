package com.mipatrimonio.app.data.sync

import com.mipatrimonio.app.data.db.SyncMovimientoEntity
import com.mipatrimonio.app.data.db.SyncProductoEntity
import com.mipatrimonio.app.data.db.SyncValoracionEntity
import com.mipatrimonio.app.domain.model.MoneyMath
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale
import org.json.JSONObject

private val minimumUnits = BigDecimal("0.000000001")
private val monthLabel = DateTimeFormatter.ofPattern("MMMM 'de' uuuu", Locale("es"))
private const val NEED_TOTAL = "Escribe el total que enseña tu bróker."
private const val OUT_OF_RANGE = "El valor está fuera de rango. Revisa el porcentaje y el total."

internal fun SyncProductoEntity.returnMonth(text: String): YearMonth {
    require(tipo == "private_equity") { "Elige un producto de private equity." }
    val month = runCatching { YearMonth.parse(text) }.getOrNull()
    require(month != null && month.year in 1..9999 && month < YearMonth.of(9999, 12)) { "Elige el mes y el año." }
    return month
}

internal fun SyncProductoEntity.monthlyReturns(): Map<YearMonth, BigDecimal> {
    val fields = extra?.let { CloudCipher.parseJson(it) as JSONObject }
    val rates = fields?.optJSONObject("rendimientos") ?: return emptyMap()
    return rates.keys().asSequence().mapNotNull { key ->
        runCatching { YearMonth.parse(key) }.getOrNull()?.let { it to rates.get(key).toString().toBigDecimal() }
    }.toMap()
}

internal data class ReturnEvaluation(
    val rate: BigDecimal? = null,
    val total: Long? = null,
    val unit: Long? = null,
    val estimate: Long? = null,
    val neighbor: LocalDate? = null,
    val replaced: List<SyncValoracionEntity> = emptyList(),
    val error: String? = null,
)

internal class MonthlyReturnRules(
    private val product: SyncProductoEntity,
    movements: List<SyncMovimientoEntity>,
    valuations: List<SyncValoracionEntity>,
    private val today: LocalDate,
) {
    private val rows = movements.filter {
        it.perfilId == product.perfilId && it.deletedAt == null &&
            (it.productoId == product.id || it.destinoId == product.id)
    }
    private val values = valuations.filter { it.productoId == product.id && it.perfilId == product.perfilId }
    private val trades = rows.filter { it.productoId == product.id && (it.tipo == "compra" || it.tipo == "venta") }
        .sortedBy { it.fecha }
    val missing = trades.firstOrNull { (it.unidades.toBigDecimalOrNull()?.signum() ?: 0) <= 0 }
    val firstPurchase = trades.firstOrNull { it.tipo == "compra" }
    val months by lazy {
        buildList<YearMonth> {
            val first = firstPurchase ?: return@buildList
            if (missing != null) return@buildList
            var month = YearMonth.from(LocalDate.ofEpochDay(first.fecha))
            while (month < YearMonth.from(today)) {
                if (units(month) > minimumUnits) add(month)
                month = month.plusMonths(1)
            }
        }
    }
    val rates = product.monthlyReturns()
    val totals = values.mapNotNull { row ->
        val date = LocalDate.parse(row.fecha)
        if (date.dayOfMonth == date.lengthOfMonth() && row.valorMinor != null) YearMonth.from(date) to row.valorMinor else null
    }.toMap()

    private fun units(month: YearMonth) = InvestmentMovementRules.unitsAt(product.id, month.atEndOfMonth(), rows)

    private fun number(text: String): BigDecimal? {
        val digits = text.filterNot { it == '€' || it == '%' }
        if (digits.any { !it.isWhitespace() && it !in '0'..'9' && it !in "+-.," }) return null
        return MoneyMath.parse(digits)
    }

    private fun replaced(month: YearMonth, minor: Long?): List<SyncValoracionEntity> {
        val range = month.atDay(1)..month.plusMonths(1).atEndOfMonth()
        return values.filter { row ->
            val day = LocalDate.parse(row.fecha)
            when {
                day !in range -> false
                day.dayOfMonth == day.lengthOfMonth() && YearMonth.from(day) in rates -> false
                day == month.atEndOfMonth() -> minor != null && minor != row.valorMinor
                else -> true
            }
        }
    }

    fun evaluate(month: YearMonth, percentage: String, total: String): ReturnEvaluation {
        val result = try {
            calculate(month, percentage, total)
        } catch (e: IllegalArgumentException) {
            ReturnEvaluation(error = e.message)
        } catch (_: ArithmeticException) {
            ReturnEvaluation(error = OUT_OF_RANGE)
        }
        return result.copy(replaced = replaced(month, result.total))
    }

    private fun calculate(month: YearMonth, percentage: String, total: String): ReturnEvaluation {
        require(product.tipo == "private_equity") { "Elige un producto de private equity." }
        missing?.let {
            val day = LocalDate.ofEpochDay(it.fecha).format(DateTimeFormatter.ofPattern("dd/MM/uuuu"))
            throw IllegalArgumentException("Completa las unidades de la ${it.tipo} del $day.")
        }
        require(month < YearMonth.from(today)) { "Solo puedes anotar meses terminados." }
        val quantity = units(month)
        require(quantity > minimumUnits) { "Al cierre de ${month.format(monthLabel)} no tenías unidades." }
        val raw = percentage.replace('−', '-')
        require(raw.isNotBlank()) { "Falta el porcentaje." }
        val rate = requireNotNull(number(raw)) { "El porcentaje no es un número: «$raw»." }
        require(rate > BigDecimal("-100")) { "El porcentaje tiene que ser mayor que -100." }
        require(rate <= BigDecimal("10000")) { "El porcentaje no puede ser mayor que 10000." }
        val prediction = estimate(month, rate)
        val amount = if (total.isBlank()) {
            prediction?.value ?: return ReturnEvaluation(
                neighbor = prediction?.neighbor?.atEndOfMonth(),
                error = prediction?.let {
                    "El valor de ${it.neighbor.format(monthLabel)} no cuadra con su porcentaje o con las compras. $NEED_TOTAL"
                } ?: NEED_TOTAL,
            )
        } else {
            val value = requireNotNull(number(total)) { "El total no es un número: «$total»." }
            require(value.signum() > 0) { "El total tiene que ser mayor que 0." }
            value
        }
        val minor = MoneyMath.toMinor(amount, "EUR")
        require(minor in 1L..100_000_000_000_000L) { OUT_OF_RANGE }
        val unit = BigDecimal.valueOf(minor).divide(quantity, 0, RoundingMode.HALF_EVEN)
        val rounded = MoneyMath.toDecimal(minor, "EUR")
        val warning = prediction?.value?.takeIf {
            total.isNotBlank() && (rounded - it).abs() > margin(rounded, prediction.ratio)
        }?.let { runCatching { MoneyMath.toMinor(it, "EUR") }.getOrNull() }
        return ReturnEvaluation(rate, minor, unit.toLongExactOrNull(), warning)
    }

    private fun BigDecimal.toLongExactOrNull() = runCatching { longValueExact() }.getOrNull()

    private fun margin(value: BigDecimal, ratio: BigDecimal) =
        BigDecimal("0.05") + value.movePointLeft(4) + ratio.movePointLeft(2)

    private fun factor(percent: BigDecimal) = BigDecimal.ONE + percent.movePointLeft(2)
    private fun value(month: YearMonth) = MoneyMath.toDecimal(totals.getValue(month), "EUR")
    private fun usable(month: YearMonth) = (totals[month] ?: 0L) > 0 && units(month) > minimumUnits

    private fun consistent(before: YearMonth, after: YearMonth): Boolean {
        val change = rates[after] ?: return true
        if (!usable(before) || !usable(after)) return true
        val ratio = units(after).divide(units(before), MathContext.DECIMAL128)
        val expected = value(before) * ratio * factor(change)
        val actual = value(after)
        return (actual - expected).abs() <= margin(actual, ratio)
    }

    private data class Estimate(val neighbor: YearMonth, val ratio: BigDecimal, val value: BigDecimal?)

    private fun estimate(month: YearMonth, rate: BigDecimal): Estimate? {
        val previous = month.minusMonths(1)
        val next = month.plusMonths(1)
        val nextRate = rates[next]?.takeIf { usable(next) }
        val neighbor: YearMonth
        val matches: Boolean
        val base: BigDecimal
        if (usable(previous) && (previous in rates || nextRate == null)) {
            neighbor = previous
            matches = consistent(month.minusMonths(2), previous)
            base = value(previous) * factor(rate)
        } else {
            if (nextRate == null || factor(nextRate).signum() <= 0) return null
            neighbor = next
            matches = consistent(next, month.plusMonths(2))
            base = value(next).divide(factor(nextRate), MathContext.DECIMAL128)
        }
        val currentUnits = units(month)
        val neighborUnits = units(neighbor)
        val ratio = currentUnits.divide(neighborUnits, MathContext.DECIMAL128)
        val amount = if (matches) (base * currentUnits).divide(neighborUnits, MathContext.DECIMAL128) else null
        return Estimate(neighbor, ratio, amount)
    }
}
