package com.mipatrimonio.app.data.importer

import com.mipatrimonio.app.data.prices.MarketHttp
import com.mipatrimonio.app.data.prices.RestrictedMarketHttp
import com.mipatrimonio.app.data.prices.fxKey
import com.mipatrimonio.app.data.prices.positiveDecimal
import com.mipatrimonio.app.data.sync.SyncAuthClient
import java.math.BigDecimal
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.CancellationException

private const val LOOKBACK_DAYS = 6L

/** El del propio día; en fin de semana vale el del viernes o uno posterior. */
private fun Map<LocalDate, BigDecimal>.hasRequiredRate(date: LocalDate): Boolean {
    val sinceFriday = (date.dayOfWeek.value - 5L).coerceAtLeast(0L)
    return (0L..sinceFriday).any { date.minusDays(it) in this }
}

internal fun Map<LocalDate, BigDecimal>.neverlessRateOn(date: LocalDate): BigDecimal? =
    (0L..LOOKBACK_DAYS).firstNotNullOfOrNull { get(date.minusDays(it)) }

internal suspend fun cloudRates(
    client: SyncAuthClient,
    dates: Collection<LocalDate>,
): Map<LocalDate, BigDecimal> {
    if (dates.isEmpty()) return emptyMap()
    val first = dates.min().minusDays(LOOKBACK_DAYS)
    val path = "/rest/v1/tipos_cambio?select=fecha,tipo::text&moneda=eq.USD&deleted_at=is.null" +
        "&fecha=gte.$first&fecha=lte.${dates.max()}&order=fecha.asc"
    val rates = mutableMapOf<LocalDate, BigDecimal>()
    for (row in neverlessPages(client, path)) {
        val rate = requireNotNull(positiveDecimal(row.opt("tipo")))
        rates[LocalDate.parse(row.getString("fecha"))] = rate
    }

    return rates
}

internal data class NeverlessRates(val values: Map<LocalDate, BigDecimal>, val failed: Set<LocalDate>)

internal suspend fun neverlessRates(
    saved: Map<LocalDate, BigDecimal>,
    dates: Collection<LocalDate>,
    market: MarketHttp = RestrictedMarketHttp(),
): NeverlessRates {
    val rates = saved.toMutableMap()
    val failed = mutableSetOf<LocalDate>()
    val missing = dates.toSortedSet().filter { !rates.hasRequiredRate(it) }
    val key = fxKey("USD")
    var index = 0
    while (index < missing.size) {
        val from = index
        val start = missing[index].minusDays(LOOKBACK_DAYS)
        var end = missing[index++]
        while (index < missing.size && missing[index] <= end.plusDays(LOOKBACK_DAYS + 1)) {
            end = missing[index++]
        }
        val until = end.plusDays(1)
        val url = key.source.url(key.code, until.atStartOfDay(ZoneOffset.UTC).toInstant(), until.toEpochDay() - start.toEpochDay())
        val series = try {
            market.get(url)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed.addAll(missing.subList(from, index))
            continue
        }
        val quotes = try {
            key.source.read(series)
        } catch (_: Exception) {
            continue
        }
        for ((date, rate) in quotes) {
            if (date in start..end) rates.putIfAbsent(date, rate)
        }
    }
    return NeverlessRates(rates, failed)
}
