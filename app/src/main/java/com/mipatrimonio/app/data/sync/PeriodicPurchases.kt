package com.mipatrimonio.app.data.sync

import com.mipatrimonio.app.R
import com.mipatrimonio.app.data.db.SyncMovimientoEntity
import com.mipatrimonio.app.data.db.SyncProductoEntity
import com.mipatrimonio.app.data.prices.COINGECKO_DAYS
import com.mipatrimonio.app.data.prices.PriceSource
import com.mipatrimonio.app.domain.model.MoneyMath
import java.math.BigDecimal
import java.math.RoundingMode.HALF_EVEN
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

data class PeriodicRequest(
    val productId: String,
    val amount: String,
    val day: String,
    val from: LocalDate,
    val until: LocalDate,
    val accountId: String? = null,
)

enum class PeriodicStatus { NEW, DUPLICATE, NO_PRICE }

data class PeriodicLine(
    val date: LocalDate,
    val price: BigDecimal?,
    val priceDate: LocalDate?,
    val units: BigDecimal?,
    val status: PeriodicStatus,
)

class PeriodicError(
    val resource: Int, val args: List<Any> = emptyList(),
) : IllegalArgumentException()

data class PeriodicPlan(
    val request: PeriodicRequest,
    val name: String,
    val manual: Boolean,
    val amountMinor: Long,
    val day: Int,
    val lines: List<PeriodicLine>,
    val limitedHistory: Boolean = false,
) {
    val newCount = lines.count { it.status == PeriodicStatus.NEW }

    internal fun newMovements(profile: String, at: String): List<SyncMovimientoEntity> {
        val format = DateTimeFormatter.ofPattern("dd/MM/uuuu", Locale.ROOT)
        return lines.filter { it.status == PeriodicStatus.NEW }.map { line ->
            val units = line.units ?: BigDecimal.ZERO
            // Texto persistido compartido con periodicas.crear.
            val note = line.priceDate?.let { "Aportación periódica (estimada con el cierre del ${it.format(format)})" }
                ?: "Aportación periódica"
            SyncMovimientoEntity(
                id = UUID.randomUUID().toString(), perfilId = profile, productoId = request.productId,
                fecha = line.date.toEpochDay(), tipo = "compra", unidades = MoneyMath.toInput(units),
                importeMinor = amountMinor, comisionMinor = null, cuentaId = request.accountId,
                origen = "importacion", nota = note, deletedAt = null, updatedAt = at, extra = ABSENT_ORIGIN,
            )
        }
    }

    internal fun purchaseRule(): JSONObject =
        JSONObject().put("producto", request.productId).put("importe", amountMinor.euros())
            .put("dia", day).put("ultima", lines.last().date.toString())
}

internal fun JSONArray.mergedPurchases(current: JSONArray?): JSONArray {
    fun JSONObject.key() = optString("producto") to optInt("dia")
    val purchases = (0 until length()).map { getJSONObject(it) }.filter { it.optString("tipo") != "alquiler" }
    val keys = purchases.mapTo(mutableSetOf()) { it.key() }
    val result = JSONArray()
    if (current != null) for (index in 0 until current.length()) {
        val rule = current.optJSONObject(index) ?: continue
        if (rule.optString("tipo") == "alquiler" || rule.key() !in keys) result.put(rule)
    }
    purchases.forEach { result.put(it) }
    return result
}

internal fun validatePeriodicRules(settings: JSONObject) {
    if (!settings.has("periodicas")) return
    val rules = settings.getJSONArray("periodicas")
    for (index in 0 until rules.length()) {
        val rule = rules.getJSONObject(index)
        if (rule.optString("tipo") == "alquiler") continue
        require((rule.get("producto") as? String)?.isNotBlank() == true)
        val day = (rule.get("dia") as Number).toString().toBigDecimal()
        require(day >= BigDecimal.ONE && day <= BigDecimal(31) && day.stripTrailingZeros().scale() <= 0)
        val amount = (rule.get("importe") as Number).toString().toBigDecimal()
        require(amount.signum() > 0 && amount <= Long.MAX_VALUE.euros() && amount.stripTrailingZeros().scale() <= 2)
        val last = rule.getString("ultima")
        require(last.length == 10 && LocalDate.parse(last).year in 1..9999)
    }
}

internal fun PeriodicRequest.amountMinor(): Long {
    if (amount.isBlank()) throw PeriodicError(R.string.periodic_missing_amount)
    val value = MoneyMath.parse(amount) ?: throw PeriodicError(R.string.periodic_invalid_amount, listOf(amount))
    if (value.signum() <= 0) throw PeriodicError(R.string.periodic_positive_amount)
    if (value > Long.MAX_VALUE.euros()) throw PeriodicError(R.string.periodic_amount_range)
    return value.minor().takeIf { it > 0 } ?: throw PeriodicError(R.string.periodic_positive_amount)
}

private fun PeriodicRequest.monthDay(): Int {
    if (day.isBlank()) throw PeriodicError(R.string.periodic_missing_day)
    val value = MoneyMath.parse(day) ?: throw PeriodicError(R.string.periodic_invalid_day, listOf(day))
    if (value < BigDecimal.ONE || value > BigDecimal(31) || value.stripTrailingZeros().scale() > 0) {
        throw PeriodicError(R.string.periodic_day_range)
    }
    return value.toInt()
}

internal fun PeriodicRequest.periodicDates(today: LocalDate): List<LocalDate> {
    val day = monthDay()
    if (until > today) throw PeriodicError(R.string.periodic_future)
    if (from > until) throw PeriodicError(R.string.periodic_reversed)
    InvestmentMovementRules.validateDate(from, today)
    fun YearMonth.due() = atDay(minOf(day, lengthOfMonth()))
    val first = YearMonth.from(from).let { if (it.due() < from) it.plusMonths(1) else it }
    val last = YearMonth.from(until).let { if (it.due() > until) it.minusMonths(1) else it }
    val count = ChronoUnit.MONTHS.between(first, last).toInt() + 1
    if (count <= 0) throw PeriodicError(R.string.periodic_empty)
    if (count > 600) throw PeriodicError(R.string.periodic_limit, listOf(count))
    return List(count) { first.plusMonths(it.toLong()).due() }
}

internal fun periodicPlan(
    request: PeriodicRequest,
    product: SyncProductoEntity?,
    movements: List<SyncMovimientoEntity>,
    market: PortfolioMarket,
    today: LocalDate,
): PeriodicPlan {
    if (product == null || product.id != request.productId || !InvestmentMovementRules.canBuyPeriodically(product)) {
        throw PeriodicError(R.string.periodic_invalid_product)
    }
    val cents = request.amountMinor()
    val amount = cents.euros()
    val monthDay = request.monthDay()
    val dates = request.periodicDates(today)
    val manual = !product.market
    fun String.clean() = filterNot { it == '<' || it == '>' }
    if (!manual && market.prices.none { it.productoId == product.id } && market.closes.none { it.productoId == product.id }) {
        throw PeriodicError(R.string.periodic_no_series, listOf(product.label.clean()))
    }
    val tolerance = maxOf(BigDecimal.ONE, amount.movePointLeft(2) * BigDecimal(2))
    val purchases = movements.filter {
        it.deletedAt == null && it.productoId == product.id && it.tipo == "compra" &&
            (it.importeMinor.euros() - amount).abs() <= tolerance
    }
    val lines = dates.map { date ->
        val epoch = date.toEpochDay()
        val duplicate = purchases.any { it.fecha in (epoch - 5)..(epoch + 5) }
        val close = if (manual) null else market.quoteAt(product.id, date)
        val price = close?.second
        val status = when {
            duplicate -> PeriodicStatus.DUPLICATE
            !manual && price == null -> PeriodicStatus.NO_PRICE
            else -> PeriodicStatus.NEW
        }
        val units = InvestmentMovementRules.suggestedUnits(amount, price)?.setScale(6)
        if (status == PeriodicStatus.NEW && !manual && units?.signum() != 1) {
            throw PeriodicError(R.string.periodic_missing_units)
        }
        PeriodicLine(date, price?.setScale(6, HALF_EVEN), close?.first, units, status)
    }
    return PeriodicPlan(request, product.nombre.ifBlank { product.id }.clean(), manual, cents, monthDay,
        lines, limitedHistory = product.fuente.equals(PriceSource.COINGECKO.id, true) &&
            dates.first() < today.minusDays(COINGECKO_DAYS))
}
