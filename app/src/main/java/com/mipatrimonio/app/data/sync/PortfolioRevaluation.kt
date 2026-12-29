package com.mipatrimonio.app.data.sync

import com.mipatrimonio.app.data.db.SyncPrecioEntity
import com.mipatrimonio.app.data.db.SyncProductoEntity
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
    summary: PortfolioSummary, prices: List<SyncPrecioEntity>, products: List<SyncProductoEntity>,
    zone: ZoneId = ZoneId.systemDefault(),
): PortfolioSummary {
    val publishedAt = parseSummaryTime(summary.pricesUpdated ?: summary.generated, zone) ?: return summary
    val catalog = products.associateBy(SyncProductoEntity::id)
    val candidates = prices.mapNotNull { price ->
        val downloadedAt = runCatching { OffsetDateTime.parse(price.descargadoAt).toInstant() }.getOrNull()
            ?: return@mapNotNull null
        val product = catalog[price.productoId] ?: return@mapNotNull null
        val editedAt = parseSummaryTime(product.updatedAt, zone) ?: return@mapNotNull null
        if (product.deletedAt != null || product.fuente.isNullOrBlank() || product.fuente.equals("manual", ignoreCase = true) || editedAt.isAfter(downloadedAt)) return@mapNotNull null
        val marketDate = runCatching { LocalDate.parse(price.fecha) }.getOrNull() ?: return@mapNotNull null
        val euro = price.precioEur.toBigDecimalOrNull()?.takeIf { it.signum() > 0 } ?: return@mapNotNull null
        if (!downloadedAt.isAfter(publishedAt)) return@mapNotNull null
        price.productoId to AcceptedPrice(price, downloadedAt, marketDate, euro)
    }.toMap()
    if (candidates.isEmpty()) return summary

    val updates = summary.products.mapNotNull { product ->
        val price = candidates[product.id]?.takeIf { product.units.signum() > 0 && !product.id.startsWith("cuenta_app:") }
            ?: return@mapNotNull null
        val newValue = runCatching { MoneyMath.toMinor(product.units.multiply(price.euro), "EUR") }.getOrNull()
            ?: return@mapNotNull null
        val delta = Math.subtractExact(newValue, product.valueMinor)
        val gain = Math.addExact(product.gainMinor, delta)
        val updated = product.copy(
            valueMinor = newValue, gainMinor = gain,
            returnRate = if (product.contributedMinor > 0) rate(gain, product.contributedMinor) else product.returnRate,
            priceMinor = MoneyMath.toMinor(price.euro, "EUR"), price = price.euro,
        )
        ProductUpdate(updated, delta, price.row.clase.trim().ifEmpty { "Otros" }, price)
    }
    if (updates.isEmpty()) return summary
    val byId = updates.associateBy { it.product.id }
    val totalDelta = updates.fold(0L) { sum, update -> Math.addExact(sum, update.delta) }
    val gainDelta = updates.filter { it.product.contributedMinor > 0 }
        .fold(0L) { sum, update -> Math.addExact(sum, update.delta) }
    val totalValue = Math.addExact(summary.total.valueMinor, totalDelta)
    val totalGain = Math.addExact(summary.total.gainMinor, gainDelta)
    val classDeltas = updates.groupBy { it.className.lowercase(Locale.ROOT) }
        .mapValues { (_, grouped) -> grouped.fold(0L) { sum, update -> Math.addExact(sum, update.delta) } }
    val originalNames = summary.classes.map { it.name.trim().lowercase(Locale.ROOT) }.toSet()
    val classes = summary.classes.map { original ->
        original.copy(valueMinor = Math.addExact(original.valueMinor, classDeltas[original.name.trim().lowercase(Locale.ROOT)] ?: 0L))
    } + classDeltas.filterKeys { it !in originalNames }.map { (key, delta) ->
        PortfolioClass(updates.first { it.className.lowercase(Locale.ROOT) == key }.className, delta, BigDecimal.ZERO)
    }
    val latest = updates.maxOf { it.price.downloadedAt }
    val day = latest.atZone(zone).toLocalDate()
    val history = summary.history?.let { points ->
        val lastDay = if (summary.pendingOperations == 0) day else maxOf(day, points.lastOrNull()?.date ?: day)
        points.filter { it.date.isBefore(lastDay) } + PortfolioHistoryPoint(lastDay, totalValue)
    }
    val result = summary.copy(
        total = summary.total.copy(
            valueMinor = totalValue, gainMinor = totalGain,
            returnRate = if (summary.total.contributedMinor > 0) rate(totalGain, summary.total.contributedMinor) else summary.total.returnRate,
        ),
        products = summary.products.map { (byId[it.id]?.product ?: it).let { product ->
            product.copy(weight = PortfolioSummaryParser.weight(product.valueMinor, totalValue))
        } },
        classes = classes.map { it.copy(weight = PortfolioSummaryParser.weight(it.valueMinor, totalValue)) }
            .sortedByDescending(PortfolioClass::valueMinor),
        portfolios = summary.portfolios.map { it.copy(summary = revaluePortfolio(it.summary, prices, products, zone)) },
        history = history, localPricesAt = latest, localMarketDates = updates.associate { it.product.id to it.price.marketDate },
    )
    return result.balanceBrokers(updates.associate { it.product.id to it.className })
}

private data class ProductUpdate(val product: PortfolioProduct, val delta: Long, val className: String, val price: AcceptedPrice)
private data class AcceptedPrice(val row: SyncPrecioEntity, val downloadedAt: Instant, val marketDate: LocalDate, val euro: BigDecimal)

internal fun parseSummaryTime(value: String, zone: ZoneId = ZoneId.systemDefault()): Instant? {
    val normalized = value.trim().replace(' ', 'T')
    return runCatching { OffsetDateTime.parse(normalized).toInstant() }.getOrNull()
        ?: runCatching { LocalDateTime.parse(normalized).atZone(zone).toInstant() }.getOrNull()
}

private fun rate(gain: Long, contributed: Long) = BigDecimal.valueOf(gain)
    .divide(BigDecimal.valueOf(contributed), 4, RoundingMode.HALF_EVEN)
