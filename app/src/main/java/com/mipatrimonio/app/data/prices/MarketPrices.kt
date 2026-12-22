package com.mipatrimonio.app.data.prices

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

data class MarketQuote(val date: LocalDate, val price: BigDecimal, val currency: String, val source: String)
data class SourcedPrice(val price: BigDecimal, val source: String)

enum class PriceSource(val id: String) { YAHOO("yahoo"), MORNINGSTAR("morningstar"), COINGECKO("coingecko") }
data class SeriesKey(val source: PriceSource, val code: String)
data class ProductSeries(val principal: SeriesKey, val complementary: SeriesKey?, val backup: SeriesKey?) {
    val all: Set<SeriesKey> get() = listOfNotNull(principal, complementary, backup).toSet()
}

data class MarketProduct(
    val id: String,
    val source: PriceSource,
    val code: String,
    val currency: String,
    val backup: String? = null,
    val backupCurrency: String = "EUR",
)

fun MarketProduct.series(): ProductSeries = ProductSeries(
    SeriesKey(source, code),
    if (source == PriceSource.MORNINGSTAR && code.startsWith("0P")) SeriesKey(PriceSource.YAHOO, "$code.F") else null,
    backup?.let { SeriesKey(PriceSource.YAHOO, it) },
)

internal fun positiveDecimal(value: Any?): BigDecimal? = runCatching {
    if (value == null || value == JSONObject.NULL) null else BigDecimal(value.toString()).takeIf { it.signum() > 0 }
}.getOrNull()

fun parseYahoo(body: String, zone: ZoneId = ZoneId.systemDefault()): Map<LocalDate, BigDecimal> {
    val result = JSONObject(body).getJSONObject("chart").getJSONArray("result").getJSONObject(0)
    if ((result.optJSONObject("meta")?.optString("dataGranularity", "1d") ?: "1d") != "1d") return emptyMap()
    val dates = result.getJSONArray("timestamp")
    val closes = result.getJSONObject("indicators").getJSONArray("quote").getJSONObject(0).getJSONArray("close")
    return (0 until minOf(dates.length(), closes.length())).mapNotNull { index ->
        positiveDecimal(closes.opt(index))?.let { price ->
            Instant.ofEpochSecond(dates.getLong(index)).atZone(zone).toLocalDate() to price
        }
    }.toMap()
}

fun parseMorningstar(body: String): Map<LocalDate, BigDecimal> {
    val rows = JSONArray(body)
    val result = mutableMapOf<LocalDate, BigDecimal>()
    val weekends = mutableListOf<Pair<LocalDate, BigDecimal>>()
    for (index in 0 until rows.length()) {
        val row = rows.optJSONArray(index) ?: continue
        val value = positiveDecimal(row.opt(1)) ?: continue
        val date = Instant.ofEpochMilli(row.getLong(0)).atZone(ZoneOffset.UTC).toLocalDate()
        if (date.dayOfWeek.value < DayOfWeek.SATURDAY.value) result[date] = value
        else weekends += date to value
    }
    weekends.forEach { (date, value) -> result.putIfAbsent(date.minusDays((date.dayOfWeek.value - 5).toLong()), value) }
    return result
}

fun parseCoinGecko(body: String): Map<LocalDate, BigDecimal> {
    val rows = JSONObject(body).getJSONArray("prices")
    return (0 until rows.length()).mapNotNull { index ->
        val row = rows.optJSONArray(index) ?: return@mapNotNull null
        positiveDecimal(row.opt(1))?.let { value ->
            Instant.ofEpochMilli(row.getLong(0)).atZone(ZoneOffset.UTC).toLocalDate() to value
        }
    }.toMap()
}

fun combineMorningstar(morningstar: Map<LocalDate, BigDecimal>, yahoo: Map<LocalDate, BigDecimal>): Map<LocalDate, SourcedPrice> =
    (morningstar.keys + yahoo.keys).associateWith { date ->
        val m = morningstar[date]
        val y = yahoo[date]
        if (m != null && y != null && (m - y).abs() <= MORNINGSTAR_TOLERANCE) SourcedPrice(y, PriceSource.YAHOO.id)
        else if (m != null) SourcedPrice(m, PriceSource.MORNINGSTAR.id) else SourcedPrice(requireNotNull(y), PriceSource.YAHOO.id)
    }

private val MORNINGSTAR_TOLERANCE = BigDecimal("0.0006")
private val BACKUP_DIFFERENCE = BigDecimal("0.03")
private val SINGLE_SOURCE_JUMP = BigDecimal("0.15")
private const val RATE_LOOKBACK_DAYS = 5L

private fun isPence(currency: String) = currency == "GBp" || currency == "GBX"
fun normalizedCurrency(currency: String): String = if (isPence(currency)) "GBP" else currency.uppercase(Locale.ROOT)

fun normalizedQuote(date: LocalDate, price: BigDecimal, currency: String, source: String): MarketQuote =
    MarketQuote(date, if (isPence(currency)) price.movePointLeft(2) else price, normalizedCurrency(currency), source)

fun euroValue(quote: MarketQuote, rates: Map<String, Map<LocalDate, BigDecimal>>): BigDecimal? {
    if (quote.currency == "EUR") return quote.price
    val rate = rates[quote.currency].orEmpty().filterKeys { it <= quote.date && it >= quote.date.minusDays(RATE_LOOKBACK_DAYS) }.maxByOrNull { it.key }?.value
    return rate?.let { quote.price.multiply(it) }
}

fun acceptedQuotes(
    principal: Map<LocalDate, SourcedPrice>, backup: Map<LocalDate, BigDecimal>,
    product: MarketProduct, rates: Map<String, Map<LocalDate, BigDecimal>>,
): List<MarketQuote> {
    val mainQuotes = principal.mapValues { (date, value) -> normalizedQuote(date, value.price, product.currency, value.source) }
    val backupQuotes = backup.mapValues { (date, price) -> normalizedQuote(date, price, product.backupCurrency, PriceSource.YAHOO.id) }
    var lastEuro: BigDecimal? = null
    val accepted = mutableListOf<MarketQuote>()
    for (date in (mainQuotes.keys + backupQuotes.keys).sorted()) {
        val main = mainQuotes[date]
        val reserve = backupQuotes[date]
        val selected = when {
            main == null -> reserve
            reserve == null -> {
                val euro = euroValue(main, rates)
                if (backup.isNotEmpty() && lastEuro != null && euro != null &&
                    (euro.divide(lastEuro, 12, RoundingMode.HALF_UP) - BigDecimal.ONE).abs() > SINGLE_SOURCE_JUMP) null else main
            }
            else -> {
                val mainEuro = euroValue(main, rates)
                val reserveEuro = euroValue(reserve, rates)
                if (mainEuro != null && reserveEuro != null &&
                    (mainEuro.divide(reserveEuro, 12, RoundingMode.HALF_UP) - BigDecimal.ONE).abs() > BACKUP_DIFFERENCE) reserve else main
            }
        }
        if (selected != null) {
            accepted += selected
            lastEuro = euroValue(selected, rates)
        }
    }
    return accepted
}
