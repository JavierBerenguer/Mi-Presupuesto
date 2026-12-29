package com.mipatrimonio.app.data.prices

import com.mipatrimonio.app.data.sync.encodePathSegment
import java.io.IOException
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

// Una fuente nueva define aquí su destino y lector; series() decide cuándo consultarla.
// Una alternativa debe cotizar en la moneda del producto; una fuente principal nueva también exige ampliar productos_fuente_check en la base.
enum class PriceSource(val provider: DataProvider, val fixedCurrency: String? = null) {
    YAHOO(DataProvider.YAHOO) {
        override fun url(code: String, instant: Instant, days: Long): String {
            val end = instant.epochSecond
            return "https://$host/v8/finance/chart/${encodePathSegment(code)}?period1=${end - days * 86400}&period2=$end&interval=1d"
        }

        override fun read(body: String) = parseYahoo(body)
    },
    MORNINGSTAR(DataProvider.MORNINGSTAR, "EUR") {
        override fun url(code: String, instant: Instant, days: Long): String {
            val today = instant.atZone(ZoneOffset.UTC).toLocalDate()
            return "https://$host/api/rest.svc/timeseries_price/t92wz0sj7c?currencyId=EUR&idtype=Morningstar&frequency=daily&startDate=${today.minusDays(days)}&endDate=$today&outputType=COMPACTJSON&id=${encodePathSegment(code + "]2]0]FOESP\$\$ALL")}"
        }

        override fun read(body: String) = parseMorningstar(body)
    },
    COINGECKO(DataProvider.COINGECKO, "EUR") {
        override fun url(code: String, instant: Instant, days: Long) =
            "https://$host/api/v3/coins/${encodePathSegment(code)}/market_chart?vs_currency=eur&days=$days&interval=daily"

        override fun read(body: String) = parseCoinGecko(body)
    };

    val id = provider.id
    val host = provider.host

    abstract fun url(code: String, instant: Instant, days: Long): String
    abstract fun read(body: String): Map<LocalDate, BigDecimal>
}
data class SeriesKey(val source: PriceSource, val code: String)
data class ProductSeries(val principal: SeriesKey, val alternatives: List<SeriesKey>, val backup: SeriesKey?) {
    val all: Set<SeriesKey> get() = (listOf(principal) + alternatives + listOfNotNull(backup)).toSet()
}

data class MarketProduct(
    val id: String,
    val source: PriceSource,
    val code: String,
    val currency: String,
    val backup: String? = null,
    val backupCurrency: String = "EUR",
    val productClass: String = "",
    val type: String = "",
)

fun MarketProduct.series(): ProductSeries = ProductSeries(
    SeriesKey(source, code),
    if (source == PriceSource.MORNINGSTAR && code.startsWith("0P")) listOf(SeriesKey(PriceSource.YAHOO, "$code.F")) else emptyList(),
    backup?.let { SeriesKey(PriceSource.YAHOO, it) },
)

/** Descarga y lee una serie; cualquier fallo llega como [ProviderException], sin direcciones ni claves. */
internal suspend fun MarketHttp.series(
    source: PriceSource, code: String, instant: Instant, days: Long, secret: ProviderSecret?,
): Map<LocalDate, BigDecimal> = closes(source.url(code, instant, days), source.provider, secret, source::read)

internal suspend fun MarketHttp.closes(
    url: String, provider: DataProvider, secret: ProviderSecret?, read: (String) -> Map<LocalDate, BigDecimal>,
): Map<LocalDate, BigDecimal> {
    val body = try { get(url, provider, secret) } catch (error: MarketHttpException) {
        throw ProviderException(failureOf(error.status), error.status)
    } catch (_: IOException) { throw ProviderException(ProviderFailure.NETWORK) }
    return runCatching { read(body) }.getOrNull()?.takeIf { it.isNotEmpty() } ?: throw ProviderException(failureOf(body))
}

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

fun combineSeries(
    principal: PriceSource,
    main: Map<LocalDate, BigDecimal>,
    alternatives: List<Pair<SeriesKey, Map<LocalDate, BigDecimal>>>,
): Map<LocalDate, SourcedPrice> =
    (main.keys + alternatives.flatMap { it.second.keys }).associateWith { date ->
        val mainPrice = main[date]
        val alternative = alternatives.firstNotNullOfOrNull { (key, values) -> values[date]?.let { key.source to it } }
        when {
            mainPrice == null -> SourcedPrice(requireNotNull(alternative).second, alternative.first.id)
            alternative?.first == PriceSource.YAHOO && principal == PriceSource.MORNINGSTAR &&
                (mainPrice - alternative.second).abs() <= MORNINGSTAR_TOLERANCE -> SourcedPrice(alternative.second, alternative.first.id)
            else -> SourcedPrice(mainPrice, principal.id)
        }
    }

private val MORNINGSTAR_TOLERANCE = BigDecimal("0.0006")
private val BACKUP_DIFFERENCE = BigDecimal("0.03")
private val SINGLE_SOURCE_JUMP = BigDecimal("0.15")
private const val RATE_LOOKBACK_DAYS = 5L

internal fun isPence(currency: String) = currency == "GBp" || currency == "GBX"
fun normalizedCurrency(currency: String): String = if (isPence(currency)) "GBP" else currency.uppercase(Locale.ROOT)

fun normalizedQuote(date: LocalDate, price: BigDecimal, currency: String, source: String): MarketQuote =
    MarketQuote(date, if (isPence(currency)) price.movePointLeft(2) else price, normalizedCurrency(currency), source)

fun euroValue(quote: MarketQuote, rates: Map<String, Map<LocalDate, BigDecimal>>): BigDecimal? {
    if (quote.currency == "EUR") return quote.price
    val known = rates[quote.currency].orEmpty()
    val rate = (0L..RATE_LOOKBACK_DAYS).firstNotNullOfOrNull { known[quote.date.minusDays(it)] }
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

/** Cierres del proveedor principal; sin la serie de comparación no se da por bueno ninguno. */
internal fun mainQuotes(
    product: MarketProduct, downloaded: Map<SeriesKey, Map<LocalDate, BigDecimal>>,
    rates: Map<String, Map<LocalDate, BigDecimal>>,
): ProductQuotes {
    val series = product.series()
    val mainValues = downloaded[series.principal].orEmpty()
    val principal = combineSeries(series.principal.source, mainValues, series.alternatives.map { it to downloaded[it].orEmpty() })
    val backup = series.backup?.let { downloaded[it] }.orEmpty()
    val missingComparisonRate = series.backup != null && (
        principal.any { (date, value) -> euroValue(normalizedQuote(date, value.price, product.currency, value.source), rates) == null } ||
            backup.any { (date, value) -> euroValue(normalizedQuote(date, value, product.backupCurrency, PriceSource.YAHOO.id), rates) == null }
        )
    if ((series.backup != null && backup.isEmpty()) || missingComparisonRate) {
        return ProductQuotes(product, emptyList(), unverified = principal.isNotEmpty())
    }
    return ProductQuotes(product, acceptedQuotes(principal, backup, product, rates))
}
