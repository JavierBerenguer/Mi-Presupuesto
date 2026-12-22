package com.mipatrimonio.app.data.prices

import com.mipatrimonio.app.data.db.SyncPrecioEntity
import com.mipatrimonio.app.data.sync.PortfolioClass
import com.mipatrimonio.app.data.sync.PortfolioHistoryPoint
import com.mipatrimonio.app.data.sync.PortfolioSummary
import com.mipatrimonio.app.domain.model.MoneyMath
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.Locale

fun revaluePortfolio(
    summary: PortfolioSummary, prices: List<SyncPrecioEntity>, zone: ZoneId = ZoneId.systemDefault(),
): PortfolioSummary {
    val publishedAt = parseSummaryTime(summary.pricesUpdated ?: summary.generated, zone) ?: return summary
    val candidates = prices.mapNotNull { price ->
        val downloadedAt = runCatching { OffsetDateTime.parse(price.descargadoAt).toInstant() }.getOrNull()
            ?: return@mapNotNull null
        val marketDate = runCatching { LocalDate.parse(price.fecha) }.getOrNull() ?: return@mapNotNull null
        val euro = price.precioEur.toBigDecimalOrNull()?.takeIf { it.signum() > 0 } ?: return@mapNotNull null
        if (!downloadedAt.isAfter(publishedAt)) return@mapNotNull null
        price.productoId to AcceptedPrice(price, downloadedAt, marketDate, euro)
    }.toMap()
    if (candidates.isEmpty()) return summary
    val applied = mutableMapOf<String, AcceptedPrice>()
    var totalDelta = 0L
    var gainDelta = 0L
    val classDeltas = mutableMapOf<String, Pair<String, Long>>()
    val updatedProducts = summary.products.map { product ->
        val price = candidates[product.id]?.takeIf { product.units.signum() > 0 && !product.id.startsWith("cuenta_app:") }
            ?: return@map product
        val newValue = runCatching { MoneyMath.toMinor(product.units.multiply(price.euro), "EUR") }.getOrNull()
            ?: return@map product
        val delta = Math.subtractExact(newValue, product.valueMinor)
        totalDelta = Math.addExact(totalDelta, delta)
        if (product.contributedMinor > 0) gainDelta = Math.addExact(gainDelta, delta)
        val className = price.row.clase.trim().ifEmpty { product.type.trim() }
        val key = className.lowercase(Locale.ROOT)
        val previous = classDeltas[key]?.second ?: 0L
        classDeltas[key] = className to Math.addExact(previous, delta)
        applied[product.id] = price
        val gain = Math.addExact(product.gainMinor, delta)
        product.copy(
            valueMinor = newValue, gainMinor = gain,
            returnRate = if (product.contributedMinor > 0) rate(gain, product.contributedMinor) else product.returnRate,
            priceMinor = MoneyMath.toMinor(price.euro, "EUR"),
        )
    }
    if (applied.isEmpty()) return summary
    val totalValue = Math.addExact(summary.total.valueMinor, totalDelta)
    val totalGain = Math.addExact(summary.total.gainMinor, gainDelta)
    val classes = summary.classes.map { original ->
        val delta = classDeltas.remove(original.name.trim().lowercase(Locale.ROOT))?.second ?: 0L
        original.copy(valueMinor = Math.addExact(original.valueMinor, delta))
    } + classDeltas.values.map { (name, delta) -> PortfolioClass(name, delta, BigDecimal.ZERO) }
    val latest = applied.values.maxOf { it.downloadedAt }
    val day = latest.atZone(zone).toLocalDate()
    val history = summary.history?.let { points ->
        (points.filterNot { it.date == day } + PortfolioHistoryPoint(day, totalValue))
            .sortedBy(PortfolioHistoryPoint::date)
    }
    return summary.copy(
        total = summary.total.copy(
            valueMinor = totalValue, gainMinor = totalGain,
            returnRate = if (summary.total.contributedMinor > 0) rate(totalGain, summary.total.contributedMinor) else summary.total.returnRate,
        ),
        products = updatedProducts.map { it.copy(weight = weight(it.valueMinor, totalValue)) },
        classes = classes.map { it.copy(weight = weight(it.valueMinor, totalValue)) }.sortedByDescending { it.valueMinor },
        history = history, localPricesAt = latest, localMarketDates = applied.mapValues { it.value.marketDate },
    )
}

private data class AcceptedPrice(
    val row: SyncPrecioEntity, val downloadedAt: Instant, val marketDate: LocalDate, val euro: BigDecimal,
)

private fun parseSummaryTime(value: String, zone: ZoneId): Instant? {
    val normalized = value.trim().replace(' ', 'T')
    return runCatching { OffsetDateTime.parse(normalized).toInstant() }.getOrNull()
        ?: runCatching { LocalDateTime.parse(normalized).atZone(zone).toInstant() }.getOrNull()
}

private fun rate(gain: Long, contributed: Long) = BigDecimal.valueOf(gain)
    .divide(BigDecimal.valueOf(contributed), 4, RoundingMode.HALF_EVEN)

private fun weight(value: Long, total: Long) = if (total == 0L) BigDecimal.ZERO else
    BigDecimal.valueOf(value).divide(BigDecimal.valueOf(total), 10, RoundingMode.HALF_EVEN)
