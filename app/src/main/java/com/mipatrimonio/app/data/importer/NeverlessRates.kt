package com.mipatrimonio.app.data.importer

import com.mipatrimonio.app.data.prices.MarketHttp
import com.mipatrimonio.app.data.prices.RestrictedMarketHttp
import com.mipatrimonio.app.data.prices.fxKey
import com.mipatrimonio.app.data.prices.positiveDecimal
import com.mipatrimonio.app.data.sync.SyncAuthClient
import java.math.BigDecimal
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.temporal.TemporalAdjusters
import kotlinx.coroutines.CancellationException

private const val LOOKBACK_DAYS = 6L

private fun Map<LocalDate, BigDecimal>.preferredRate(date: LocalDate): BigDecimal? =
    get(date) ?: when (date.dayOfWeek) {
        DayOfWeek.SATURDAY, DayOfWeek.SUNDAY -> get(date.with(TemporalAdjusters.previous(DayOfWeek.FRIDAY)))
        else -> null
    }

internal fun Map<LocalDate, BigDecimal>.neverlessRateOn(date: LocalDate): BigDecimal? =
    preferredRate(date) ?: (1L..LOOKBACK_DAYS).firstNotNullOfOrNull { get(date.minusDays(it)) }

internal suspend fun neverlessRates(
    client: SyncAuthClient,
    dates: Collection<LocalDate>,
    market: MarketHttp = RestrictedMarketHttp(),
): Map<LocalDate, BigDecimal> {
    if (dates.isEmpty()) return emptyMap()
    val first = dates.min().minusDays(LOOKBACK_DAYS)
    val path = "/rest/v1/tipos_cambio?select=fecha,tipo::text&moneda=eq.USD" +
        "&fecha=gte.$first&fecha=lte.${dates.max()}&order=fecha.asc"
    val rates = mutableMapOf<LocalDate, BigDecimal>()
    for (row in neverlessPages(client, path)) {
        val rate = requireNotNull(positiveDecimal(row.opt("tipo")))
        rates[LocalDate.parse(row.getString("fecha"))] = rate
    }

    val missing = dates.toSortedSet().filter { rates.preferredRate(it) == null }
    val key = fxKey("USD")
    var index = 0
    while (index < missing.size) {
        val start = missing[index].minusDays(LOOKBACK_DAYS)
        var end = missing[index++]
        while (index < missing.size && missing[index] <= end.plusDays(LOOKBACK_DAYS + 1)) {
            end = missing[index++]
        }
        val until = end.plusDays(1)
        val url = key.source.url(key.code, until.atStartOfDay(ZoneOffset.UTC).toInstant(), until.toEpochDay() - start.toEpochDay())
        val series = try {
            key.source.read(market.get(url))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            continue
        }
        for ((date, rate) in series) {
            if (date in start..end) rates.putIfAbsent(date, rate)
        }
    }
    return rates
}
