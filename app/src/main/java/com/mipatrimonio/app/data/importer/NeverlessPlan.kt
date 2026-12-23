package com.mipatrimonio.app.data.importer

import com.mipatrimonio.app.domain.model.Currencies
import com.mipatrimonio.app.domain.model.MoneyMath
import org.json.JSONObject
import java.math.BigDecimal
import java.math.BigDecimal.ZERO
import java.math.RoundingMode
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeParseException

data class NeverlessPlan(
    val operations: List<NeverlessOperation>,
    val duplicates: Int,
    val changed: Int,
    val balances: Map<LocalDate, Long>,
    val existingBalances: Int,
    val changedBalances: Int,
    val missingProducts: Set<String>,
    val warnings: List<NeverlessWarning>,
    val units: Map<String, BigDecimal>,
)

data class NeverlessOperation(
    val line: Int,
    val neverlessId: String,
    val type: String,
    val productId: String,
    val date: LocalDate,
    val units: BigDecimal,
    val amountMinor: Long,
    val feeMinor: Long?,
    val note: String?,
    val asset: String,
    val accountId: String = "",
)

enum class NeverlessIssue {
    INVALID_ROW, NETWORK, UNKNOWN, NEGATIVE_BALANCE, MISSING_RATE, INVALID_AMOUNT,
    INVALID_UNITS, INVALID_FEE, INSUFFICIENT_UNITS,
}

data class NeverlessWarning(
    val kind: NeverlessIssue,
    val line: Int,
    val date: LocalDate?,
    val asset: String = "",
    val type: String = "",
    val amount: BigDecimal = ZERO,
)

object NeverlessPlanner {
    fun interestDates(table: CsvTable): Set<LocalDate> = table.rows.mapNotNullTo(mutableSetOf()) {
        if (it.isInterest() && it["ID"].isNotBlank() && it.asset("received").isCrypto()) it.date() else null
    }

    fun plan(
        table: CsvTable,
        accountId: String,
        products: List<JSONObject>,
        existing: List<JSONObject>,
        balances: Map<LocalDate, Long>,
        rates: Map<LocalDate, BigDecimal>,
    ): NeverlessPlan {
        val entries = Statement(products.filter { it.isNull("deleted_at") }, rates)
        table.rows.filter { row -> row.values.values.any { it.isNotBlank() } }.forEach(entries::read)
        return entries.finish(accountId, existing.filter { it.isNull("deleted_at") }, balances)
    }
}

private fun CsvRow.date() = try {
    LocalDate.parse(this["Date"].take(10)).takeIf { it.year > 0 }
} catch (_: DateTimeParseException) {
    null
}

private fun CsvRow.isInterest() =
    this["Type"].trim() == "Deposit" && this["Description"].contains("prime interest", ignoreCase = true)

private fun CsvRow.asset(side: String) = this["Asset $side"].trim().uppercase()
private fun String.isCash() = this == "EUR" || this == "EURC"
private fun String.isCrypto() = isNotEmpty() && !isCash()
private fun CsvRow.number(field: String) = this[field].trim().toBigDecimalOrNull()
    ?.takeIf { it.scale() in -100..100 && it.precision() <= 100 } ?: ZERO
private fun BigDecimal.minor() = MoneyMath.toMinor(this, Currencies.EUR)
private fun JSONObject.decimal(key: String) = optString(key).toBigDecimalOrNull() ?: ZERO
private val order = listOf("compra", "comision", "dividendo", "venta", "traspaso", "ajuste")

private class Statement(
    private val products: List<JSONObject>,
    private val rates: Map<LocalDate, BigDecimal>,
) {
    private val candidates = mutableListOf<NeverlessOperation>()
    private val warnings = mutableListOf<NeverlessWarning>()
    private val missing = sortedSetOf<String>()
    private val units = sortedMapOf<String, BigDecimal>()
    private val cash = sortedMapOf<YearMonth, BigDecimal>()
    private var last = LocalDate.MIN

    fun read(row: CsvRow) {
        val date = row.date()
        val id = row["ID"].trim()
        if (date == null || id.isEmpty()) {
            warnings += NeverlessWarning(NeverlessIssue.INVALID_ROW, row.lineNumber, date)
            return
        }
        val received = row.asset("received")
        val sent = row.asset("sent")
        val feeAsset = row.asset("of the fee")
        val incoming = row.number("Amount received")
        val outgoing = row.number("Amount sent")
        val fee = row.number("Fee")
        val cashFee = if (feeAsset.isCash()) fee else ZERO
        val month = YearMonth.from(date)
        last = maxOf(last, date)
        cash[month] = (cash[month] ?: ZERO) + (if (received.isCash()) incoming else ZERO) -
            (if (sent.isCash()) outgoing else ZERO) - cashFee
        val type = row["Type"].trim()
        val buy = type == "Trade" && received.isCrypto() && sent.isCash()
        val sell = type == "Trade" && sent.isCrypto() && received.isCash()
        val interest = row.isInterest() && received.isCrypto()
        val asset = if (sell) sent else received
        val quantity = when {
            buy -> if (feeAsset == received) incoming - fee else incoming
            sell -> if (feeAsset == sent) outgoing + fee else outgoing
            interest -> incoming
            type == "Deposit" && received.isCrypto() &&
                (row["Network"].isNotBlank() || row["Blockchain transaction hash"].isNotBlank()) -> {
                warnings += NeverlessWarning(NeverlessIssue.NETWORK, row.lineNumber, date, asset, type, incoming)
                incoming
            }
            type == "Deposit" && received.isCash() -> return
            type == "Trade" && sent == "EUR" && received == "EURC" &&
                row["Description"].contains("auto-conversion", ignoreCase = true) -> return
            else -> {
                warnings += NeverlessWarning(NeverlessIssue.UNKNOWN, row.lineNumber, date, received.ifEmpty { sent }, type)
                return
            }
        }
        units[asset] = (units[asset] ?: ZERO) + if (sell) -quantity else quantity
        if (!buy && !sell && !interest) return
        val ticker = "$asset-EUR"
        val product = products.firstOrNull {
            it.optString("identificador").equals(ticker, true) || it.optString("codigo").equals(ticker, true)
        }
        if (product == null) {
            missing += ticker
            return
        }
        val amount = when {
            buy -> outgoing + cashFee
            sell -> incoming - cashFee
            else -> {
                val usd = incoming * row.number("USD price of asset received")
                val rate = rates.neverlessRateOn(date)
                if (rate == null && usd.signum() != 0) {
                    warnings += NeverlessWarning(NeverlessIssue.MISSING_RATE, row.lineNumber, date, asset)
                    return
                }
                usd * (rate ?: ZERO)
            }
        }
        val operation = NeverlessOperation(
            row.lineNumber, id, if (sell) "venta" else "compra", product.getString("id"), date,
            quantity.abs(), amount.abs().minor(), cashFee.abs().minor().takeIf { !interest && it != 0L },
            if (interest) "Interés Neverless en $asset" else null, asset,
        )
        candidates += operation
        if (interest) candidates += operation.copy(type = "dividendo", units = ZERO)
    }

    fun finish(accountId: String, existing: List<JSONObject>, balances: Map<LocalDate, Long>): NeverlessPlan {
        val known = mutableMapOf<Pair<String, String>, NeverlessOperation>()
        for (row in existing) {
            val extra = row.optJSONObject("extra") ?: continue
            if (extra.isNull("neverlessId")) continue
            val id = extra.getString("neverlessId")
            if (id.isBlank()) continue
            val type = row.getString("tipo")
            known[id to type] = NeverlessOperation(
                0, id, type, row.optString("producto_id"), LocalDate.parse(row.getString("fecha")),
                row.decimal("unidades"), row.decimal("importe").minor(),
                row.decimal("comision").minor().takeIf { it != 0L },
                if (row.isNull("nota")) null else row.optString("nota").ifEmpty { null },
                asset = "", accountId = row.optString("cuenta_id"),
            )
        }
        var duplicates = 0
        var changed = 0
        val fresh = mutableListOf<NeverlessOperation>()
        val positions = Positions(existing)
        for (op in candidates.sortedWith(compareBy({ it.date }, { order.indexOf(it.type) }))) {
            val key = op.neverlessId to op.type
            val previous = known[key]
            if (previous != null) {
                duplicates++
                if (!previous.matches(op, accountId)) changed++
                continue
            }
            val quoted = products.first { it.getString("id") == op.productId }.optString("fuente") != "manual"
            val available = if (quoted && op.type == "venta") positions.available(op) else null
            val error = when {
                op.amountMinor <= 0 -> NeverlessIssue.INVALID_AMOUNT
                (op.feeMinor ?: 0L) >= op.amountMinor -> NeverlessIssue.INVALID_FEE
                quoted && op.type != "dividendo" && op.units.signum() == 0 -> NeverlessIssue.INVALID_UNITS
                available != null && op.units - available > maxOf(BigDecimal("0.0001"), available.movePointLeft(6)) ->
                    NeverlessIssue.INSUFFICIENT_UNITS
                else -> null
            }
            if (error != null) {
                warnings += NeverlessWarning(error, op.line, op.date, op.asset, op.type)
                continue
            }
            val quantity = (available?.max(ZERO)?.min(op.units) ?: op.units).setScale(8, RoundingMode.HALF_EVEN)
            fresh += op.copy(units = quantity, accountId = accountId)
            positions.add(op, quantity)
            known[key] = op.copy(accountId = accountId)
        }
        val newBalances = linkedMapOf<LocalDate, Long>()
        var total = ZERO
        var skipped = 0
        var different = 0
        for ((month, delta) in cash) {
            total += delta
            val date = minOf(month.atEndOfMonth(), last)
            val minor = total.minor()
            when {
                minor < 0 -> warnings += NeverlessWarning(
                    NeverlessIssue.NEGATIVE_BALANCE, 0, date, amount = MoneyMath.toDecimal(minor, Currencies.EUR),
                )
                date in balances -> {
                    skipped++
                    if (balances[date] != minor) different++
                }
                else -> newBalances[date] = minor
            }
        }
        return NeverlessPlan(fresh, duplicates, changed, newBalances, skipped, different, missing, warnings, units)
    }
}

private fun NeverlessOperation.matches(candidate: NeverlessOperation, account: String) =
    productId == candidate.productId && date == candidate.date &&
        units.compareTo(candidate.units) == 0 && amountMinor == candidate.amountMinor &&
        feeMinor == candidate.feeMinor && note == candidate.note && accountId == account

private class Positions(existing: List<JSONObject>) {
    private val byDay = existing.sortedWith(
        compareBy({ it.optString("fecha") }, { order.indexOf(it.optString("tipo")) }),
    ).groupBy { it.optString("fecha") }
    private val holdings = mutableMapOf<String, BigDecimal>()
    private val dates = byDay.keys.iterator()
    private var next = nextDay()

    private fun nextDay() = if (dates.hasNext()) dates.next() else null

    private fun advance(date: String) {
        while (true) {
            val day = next ?: return
            if (day > date) return
            for (row in byDay.getValue(day)) {
                val id = row.optString("producto_id")
                val quantity = row.decimal("unidades")
                when (row.optString("tipo")) {
                    "compra" -> change(id, quantity)
                    "venta" -> change(id, -quantity)
                    "ajuste" -> holdings[id] = quantity
                    "traspaso" -> {
                        change(id, -quantity)
                        change(row.optString("destino_id"), row.decimal("unidades_destino"))
                    }
                }
            }
            next = nextDay()
        }
    }

    private fun change(id: String, delta: BigDecimal) {
        holdings[id] = (holdings[id] ?: ZERO) + delta
    }

    fun available(op: NeverlessOperation): BigDecimal {
        advance(op.date.toString())
        return holdings[op.productId] ?: ZERO
    }

    fun add(op: NeverlessOperation, quantity: BigDecimal) {
        advance(op.date.toString())
        change(op.productId, if (op.type == "venta") -quantity else quantity)
    }
}
