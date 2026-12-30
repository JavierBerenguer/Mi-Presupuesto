package com.mipatrimonio.app.data.importer

import com.mipatrimonio.app.data.db.SyncMovimientoEntity
import com.mipatrimonio.app.data.sync.InvestmentMovementRules
import com.mipatrimonio.app.data.sync.InvestmentMovementType
import com.mipatrimonio.app.domain.model.Currencies
import com.mipatrimonio.app.domain.model.MoneyMath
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
    val failedRateDates: Set<LocalDate> = emptySet(),
) {
    val rateFailed get() = failedRateDates.isNotEmpty()
}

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
    INVALID_ROW, INVALID_NUMBER, NETWORK, UNKNOWN, NEGATIVE_BALANCE, MISSING_RATE, INVALID_AMOUNT,
    INVALID_UNITS, INVALID_FEE, INSUFFICIENT_UNITS, INVALID_PRODUCT, REPEATED_ROW, INVALID_DATE,
}

data class NeverlessWarning(
    val kind: NeverlessIssue,
    val line: Int,
    val date: LocalDate?,
    val asset: String = "",
    val type: String = "",
    val amount: BigDecimal = ZERO,
)

internal data class NeverlessProduct(
    val id: String,
    val code: String,
    val identifier: String,
    val type: String,
    val quoted: Boolean,
)

internal data class NeverlessMovement(val row: SyncMovimientoEntity, val neverlessId: String?)

internal fun NeverlessOperation.toMovement(id: String, profile: String, updatedAt: String) = SyncMovimientoEntity(
    id, profile, productId, date.toEpochDay(), type, units.toPlainString(), amountMinor, feeMinor,
    accountId, "importacion", note, null, updatedAt,
)

object NeverlessPlanner {
    fun interestDates(table: CsvTable, today: LocalDate): Set<LocalDate> =
        table.rows.mapNotNullTo(mutableSetOf()) {
            if (it.isInterest() && it["ID"].isNotBlank() && it.asset("received").isCrypto()) it.date(today) else null
        }

    internal fun plan(
        table: CsvTable,
        accountId: String,
        products: List<NeverlessProduct>,
        existing: List<NeverlessMovement>,
        balances: Map<LocalDate, Long>,
        rates: Map<LocalDate, BigDecimal>,
        today: LocalDate,
    ): NeverlessPlan {
        val entries = Statement(products, rates, today)
        table.rows.filter { row -> row.values.values.any { it.isNotBlank() } }.forEach(entries::read)
        return entries.finish(accountId, existing, balances)
    }
}

private fun CsvRow.date(today: LocalDate) = try {
    LocalDate.parse(this["Date"].take(10)).takeIf { it.year >= 1950 && it <= today }
} catch (_: DateTimeParseException) {
    null
}

private fun CsvRow.isInterest() =
    this["Type"].trim() == "Deposit" && this["Description"].contains("prime interest", ignoreCase = true)

private fun CsvRow.asset(side: String) = this["Asset $side"].trim().uppercase()
private fun String.isCash() = this == "EUR" || this == "EURC"
private fun String.isCrypto() = isNotEmpty() && !isCash()
private val neverlessNumberCharacters = Regex("[-+0-9.eE]+")

private fun CsvRow.number(field: String): BigDecimal? {
    val value = this[field].trim()
    if (value.isEmpty()) return ZERO
    if (!neverlessNumberCharacters.matches(value)) return null
    return value.toBigDecimalOrNull()?.takeIf { it.scale() in -100..100 && it.precision() <= 100 }
}
private fun BigDecimal.minor() = MoneyMath.toMinor(this, Currencies.EUR)

private class Statement(
    private val products: List<NeverlessProduct>,
    private val rates: Map<LocalDate, BigDecimal>,
    private val today: LocalDate,
) {
    private val candidates = mutableListOf<NeverlessOperation>()
    private val seen = mutableSetOf<Pair<String, String>>()
    private val warnings = mutableListOf<NeverlessWarning>()
    private val missing = sortedSetOf<String>()
    private val units = sortedMapOf<String, BigDecimal>()
    private val cash = sortedMapOf<YearMonth, BigDecimal>()
    private var last = LocalDate.MIN

    fun read(row: CsvRow) {
        val date = row.date(today)
        val id = row["ID"].trim()
        if (date == null || id.isEmpty()) {
            val issue = if (date == null) NeverlessIssue.INVALID_DATE else NeverlessIssue.INVALID_ROW
            warnings += NeverlessWarning(issue, row.lineNumber, date)
            return
        }
        val received = row.asset("received")
        val sent = row.asset("sent")
        val type = row["Type"].trim()
        val buy = type == "Trade" && received.isCrypto() && sent.isCash()
        val sell = type == "Trade" && sent.isCrypto() && received.isCash()
        val interest = row.isInterest() && received.isCrypto()
        val asset = if (sell) sent else received
        val feeAsset = row.asset("of the fee")
        val incoming = row.number("Amount received")
        val outgoing = row.number("Amount sent")
        val fee = row.number("Fee")
        val receivedUsdPrice = row.number("USD price of asset received")
        if (incoming == null || outgoing == null || fee == null || (interest && receivedUsdPrice == null)) {
            warnings += NeverlessWarning(NeverlessIssue.INVALID_NUMBER, row.lineNumber, date)
            return
        }
        val cashFee = if (feeAsset.isCash()) fee else ZERO
        val month = YearMonth.from(date)
        last = maxOf(last, date)
        cash[month] = (cash[month] ?: ZERO) + (if (received.isCash()) incoming else ZERO) -
            (if (sent.isCash()) outgoing else ZERO) - cashFee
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
        val movementType = if (sell) "venta" else "compra"
        if (!seen.add(id to movementType)) {
            warnings += NeverlessWarning(NeverlessIssue.REPEATED_ROW, row.lineNumber, date, asset, movementType)
            return
        }
        val ticker = "$asset-EUR"
        val product = products.firstOrNull {
            it.identifier.equals(ticker, true) || it.code.equals(ticker, true)
        }
        if (product == null) {
            missing += ticker
            return
        }
        val amount = when {
            buy -> outgoing + cashFee
            sell -> incoming - cashFee
            else -> {
                val usd = incoming * (receivedUsdPrice ?: ZERO)
                val rate = rates.neverlessRateOn(date)
                if (rate == null && usd.signum() != 0) {
                    warnings += NeverlessWarning(NeverlessIssue.MISSING_RATE, row.lineNumber, date, asset)
                    return
                }
                usd * (rate ?: ZERO)
            }
        }
        val operation = NeverlessOperation(
            row.lineNumber, id, movementType, product.id, date,
            quantity.abs(), amount.abs().minor(), cashFee.abs().minor().takeIf { !interest && it != 0L },
            if (interest) "Interés Neverless en $asset" else null, asset,
        )
        candidates += operation
        if (interest) candidates += operation.copy(type = "dividendo", units = ZERO)
    }

    fun finish(accountId: String, existing: List<NeverlessMovement>, balances: Map<LocalDate, Long>): NeverlessPlan {
        val known = existing.mapNotNull { movement ->
            movement.neverlessId?.let { (it to movement.row.tipo) to movement.row }
        }.toMap()
        var duplicates = 0
        var changed = 0
        val fresh = mutableListOf<NeverlessOperation>()
        val movements = existing.mapTo(mutableListOf()) { it.row }
        val chronological = compareBy<NeverlessOperation>({ it.date }, { InvestmentMovementRules.typeOrder.getValue(it.type) })
        for (op in candidates.sortedWith(chronological)) {
            val previous = known[op.neverlessId to op.type]
            if (previous != null) {
                duplicates++
                if (!previous.matches(op, accountId)) changed++
                continue
            }
            val product = products.first { it.id == op.productId }
            val type = InvestmentMovementType.fromWireName(op.type)
            val available = if (product.quoted && type == InvestmentMovementType.SALE) {
                InvestmentMovementRules.unitsAt(op.productId, op.date, movements)
            } else null
            val quantity = available?.let { InvestmentMovementRules.clampSaleUnits(op.units, it) } ?: op.units
            val error = when {
                !InvestmentMovementRules.supportsMovement(type, product.type) -> NeverlessIssue.INVALID_PRODUCT
                op.amountMinor <= 0 -> NeverlessIssue.INVALID_AMOUNT
                (op.feeMinor ?: 0L) >= op.amountMinor -> NeverlessIssue.INVALID_FEE
                product.quoted && type != InvestmentMovementType.DIVIDEND && op.units.signum() == 0 -> NeverlessIssue.INVALID_UNITS
                available != null && (quantity > available || quantity.signum() < 0) -> NeverlessIssue.INSUFFICIENT_UNITS
                else -> null
            }
            if (error != null) {
                warnings += NeverlessWarning(error, op.line, op.date, op.asset, op.type)
                continue
            }
            val accepted = op.copy(units = quantity.setScale(8, RoundingMode.HALF_EVEN), accountId = accountId)
            fresh += accepted
            movements += accepted.toMovement("csv:${op.line}:${op.type}", "", "")
        }
        val newBalances = linkedMapOf<LocalDate, Long>()
        var total = ZERO
        var skipped = 0
        var different = 0
        // Con una fila ilegible el saldo calculado sería falso.
        val reliableCash = if (warnings.any { it.kind == NeverlessIssue.INVALID_NUMBER }) emptyMap() else cash
        for ((month, delta) in reliableCash) {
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

private fun SyncMovimientoEntity.matches(candidate: NeverlessOperation, account: String) =
    productoId == candidate.productId && fecha == candidate.date.toEpochDay() &&
        unidades.toBigDecimal().compareTo(candidate.units) == 0 && importeMinor == candidate.amountMinor &&
        (comisionMinor ?: 0L) == (candidate.feeMinor ?: 0L) && nota.orEmpty() == candidate.note.orEmpty() &&
        cuentaId == account
