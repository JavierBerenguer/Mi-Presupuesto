package com.mipatrimonio.app.ui.portfolio

import com.mipatrimonio.app.data.sync.ExposureFraction
import com.mipatrimonio.app.data.sync.PortfolioComparison
import com.mipatrimonio.app.data.sync.PortfolioExposure
import com.mipatrimonio.app.data.sync.PortfolioSummary
import com.mipatrimonio.app.domain.model.MoneyMath
import com.mipatrimonio.app.domain.usecase.Period
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate

internal const val OTHER_EXPOSURE = "Otros"
internal const val GLOBAL_EXPOSURE = "Global"
internal const val UNCLASSIFIED_EXPOSURE = "Sin clasificar"
private val trailingGroups = listOf(OTHER_EXPOSURE, GLOBAL_EXPOSURE, UNCLASSIFIED_EXPOSURE)

internal enum class ExposureAxis(val fractions: (PortfolioExposure) -> List<ExposureFraction>) {
    REGION(PortfolioExposure::regions),
    COUNTRY(PortfolioExposure::countries),
    SECTOR(PortfolioExposure::sectors),
}

internal data class ExposureGroup(val name: String, val valueMinor: Long)

internal fun aggregateExposure(summary: PortfolioSummary, axis: ExposureAxis): List<ExposureGroup> {
    val amounts = mutableMapOf<String, BigDecimal>()
    var invested = BigDecimal.ZERO
    for (product in summary.products) {
        val exposure = product.exposure ?: continue
        if (product.valueMinor <= 0L) continue
        val value = MoneyMath.toDecimal(product.valueMinor, summary.currency)
        invested += value
        for ((name, fraction) in axis.fractions(exposure)) {
            amounts[name] = amounts.getOrDefault(name, BigDecimal.ZERO) + value * fraction
        }
    }
    if (invested.signum() == 0) return emptyList()

    val ranked = amounts.keys.filterNot { it in trailingGroups }.sortedByDescending(amounts::getValue)
    amounts[OTHER_EXPOSURE] = amounts.getOrDefault(OTHER_EXPOSURE, BigDecimal.ZERO) +
        ranked.drop(9).sumOf(amounts::getValue)
    val groups = (ranked.take(9) + trailingGroups.filter { amounts.getOrDefault(it, BigDecimal.ZERO) > BigDecimal("0.005") })
        .map { it to amounts.getValue(it) }
    val percentages = groups.map { (_, amount) ->
        amount.movePointRight(2).divide(invested, 1, RoundingMode.HALF_UP)
    }
    // La web ajusta la última fila por redondeo antes de ocultar las de 0 %.
    val adjustment = BigDecimal(100) - percentages.sumOf { it }
    return groups.mapIndexedNotNull { index, (name, amount) ->
        val percentage = percentages[index] + if (index == groups.lastIndex && adjustment.abs() <= BigDecimal("0.5")) {
            adjustment
        } else BigDecimal.ZERO
        val minor = MoneyMath.toMinor(amount, summary.currency)
        if (minor > 0L && percentage.signum() > 0) ExposureGroup(name, minor) else null
    }
}

data class ComparisonReturn(val date: LocalDate, val portfolio: BigDecimal, val reference: BigDecimal)

internal fun buildPortfolioComparison(
    comparison: PortfolioComparison,
    period: Period,
    today: LocalDate,
): List<ComparisonReturn> {
    val range = period.range(today, comparison.points.firstOrNull()?.date)
    val common = comparison.points.mapNotNull { point ->
        val portfolio = point.portfolioIndex ?: return@mapNotNull null
        val reference = point.referenceIndex ?: return@mapNotNull null
        if (point.date in range) ComparisonReturn(point.date, portfolio, reference) else null
    }
    if (common.size < 2) return emptyList()
    val base = common.first()
    if (base.portfolio.signum() == 0 || base.reference.signum() == 0) return emptyList()
    return common.map {
        ComparisonReturn(it.date, rebasedRate(it.portfolio, base.portfolio), rebasedRate(it.reference, base.reference))
    }
}

private fun rebasedRate(value: BigDecimal, base: BigDecimal): BigDecimal =
    (value - base).divide(base, MoneyMath.CONTEXT)
