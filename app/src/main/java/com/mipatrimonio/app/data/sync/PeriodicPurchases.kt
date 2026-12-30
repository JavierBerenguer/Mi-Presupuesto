package com.mipatrimonio.app.data.sync

import com.mipatrimonio.app.R
import com.mipatrimonio.app.data.db.SyncMovimientoEntity
import com.mipatrimonio.app.data.db.SyncProductoEntity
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
    val from: String,
    val until: String,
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

class PeriodicError(val resource: Int, val args: List<Any> = emptyList()) : IllegalArgumentException()

data class PeriodicPlan(
    val request: PeriodicRequest,
    val name: String,
    val manual: Boolean,
    val amountMinor: Long,
    val day: Int,
    val lines: List<PeriodicLine>,
    private val requiresUnits: Boolean = !manual,
) {
    val newCount = lines.count { it.status == PeriodicStatus.NEW }

    internal fun newMovements(profile: String, at: String): List<SyncMovimientoEntity> {
        if (newCount == 0) throw PeriodicError(R.string.periodic_none_new)
        val format = DateTimeFormatter.ofPattern("dd/MM/uuuu", Locale.ROOT)
        return lines.filter { it.status == PeriodicStatus.NEW }.map { line ->
            val units = line.units ?: BigDecimal.ZERO
            if (requiresUnits && units.signum() <= 0) throw PeriodicError(R.string.periodic_missing_units)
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

    internal fun updatedRules(current: JSONArray?): JSONArray {
        val result = JSONArray()
        if (current != null) for (index in 0 until current.length()) {
            val rule = current.getJSONObject(index)
            if (rule.optString("tipo") == "alquiler" || rule.optString("producto") != request.productId ||
                rule.optInt("dia") != day
            ) result.put(rule)
        }
        return result.put(JSONObject().put("producto", request.productId).put("importe", amountMinor.euros())
            .put("dia", day).put("ultima", lines.last().date.toString()))
    }
}

private fun PeriodicRequest.amountMinor(): Long {
    if (amount.isBlank()) throw PeriodicError(R.string.periodic_missing_amount)
    val value = MoneyMath.parse(amount) ?: throw PeriodicError(R.string.periodic_invalid_amount, listOf(amount))
    val cents = try {
        value.minor()
    } catch (_: ArithmeticException) {
        throw PeriodicError(R.string.periodic_amount_range)
    }
    if (cents <= 0L) throw PeriodicError(R.string.periodic_positive_amount)
    return cents
}

private fun PeriodicRequest.monthDay(): Int {
    if (day.isBlank()) throw PeriodicError(R.string.periodic_missing_day)
    val value = MoneyMath.parse(day) ?: throw PeriodicError(R.string.periodic_invalid_day, listOf(day))
    if (value < BigDecimal.ONE || value > BigDecimal(31) || value.stripTrailingZeros().scale() > 0) {
        throw PeriodicError(R.string.periodic_day_range)
    }
    return value.toInt()
}

private fun parseDay(text: String, error: Int): LocalDate =
    runCatching { LocalDate.parse(text) }.getOrNull()?.takeIf { it.year in 1..9999 }
        ?: throw PeriodicError(error)

internal fun periodicDates(request: PeriodicRequest, today: LocalDate): List<LocalDate> {
    val day = request.monthDay()
    val from = parseDay(request.from, R.string.periodic_invalid_from)
    val until = if (request.until.isEmpty()) today else parseDay(request.until, R.string.periodic_invalid_until)
    if (until > today) throw PeriodicError(R.string.periodic_future)
    if (from > until) throw PeriodicError(R.string.periodic_reversed)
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
    prices: Map<LocalDate, BigDecimal>,
    today: LocalDate,
): PeriodicPlan {
    if (product == null || product.id != request.productId || product.deletedAt != null || product.cash) {
        throw PeriodicError(R.string.periodic_invalid_product)
    }
    val cents = request.amountMinor()
    val amount = cents.euros()
    val dates = periodicDates(request, today)
    val manual = product.fuente == "manual"
    fun String.clean() = filterNot { it == '<' || it == '>' }
    if (!manual && prices.isEmpty()) throw PeriodicError(R.string.periodic_no_series, listOf(product.label.clean()))
    val tolerance = maxOf(BigDecimal.ONE, amount.movePointLeft(2) * BigDecimal(2))
    val purchases = movements.filter {
        it.deletedAt == null && it.productoId == product.id && it.tipo == "compra" &&
            (it.importeMinor.euros() - amount).abs() <= tolerance
    }
    val lines = dates.map { date ->
        val epoch = date.toEpochDay()
        val duplicate = purchases.any { it.fecha in (epoch - 5)..(epoch + 5) }
        val close = if (manual) null else (0L..7L).firstNotNullOfOrNull { offset ->
            val day = date.minusDays(offset)
            prices[day]?.let { day to it }
        }?.takeIf { it.second.signum() > 0 }
        val price = close?.second
        val status = when {
            duplicate -> PeriodicStatus.DUPLICATE
            !manual && price == null -> PeriodicStatus.NO_PRICE
            else -> PeriodicStatus.NEW
        }
        PeriodicLine(date, price?.setScale(6, HALF_EVEN), close?.first,
            price?.let { amount.divide(it, 6, HALF_EVEN) }, status)
    }
    return PeriodicPlan(request, product.nombre.ifBlank { product.id }.clean(), manual, cents, request.monthDay(),
        lines, requiresUnits = !manual || product.tipo == "private_equity")
}
