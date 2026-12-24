package com.mipatrimonio.app.ui.portfolio

import com.mipatrimonio.app.data.sync.ExposureFraction
import com.mipatrimonio.app.data.sync.PortfolioExposure
import com.mipatrimonio.app.data.sync.PortfolioSummary
import com.mipatrimonio.app.domain.calc.PortfolioReturn
import com.mipatrimonio.app.domain.calc.portfolioReturn
import com.mipatrimonio.app.domain.model.MoneyMath
import com.mipatrimonio.app.domain.usecase.Period
import java.math.BigDecimal
import java.math.RoundingMode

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

/** Lo invertido que se reparte, incluidos los grupos que no se enseñan por redondear a 0 %. */
internal fun exposureInvestedMinor(summary: PortfolioSummary): Long =
    summary.products.filter { it.exposure != null && it.valueMinor > 0L }.sumOf { it.valueMinor }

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

/** Días contados desde el último dato, como en la web: las dos dan el mismo porcentaje. */
private val Period.comparisonDays: Long?
    get() = when (this) {
        Period.MES -> 30
        Period.TRES_MESES -> 91
        Period.SEIS_MESES -> 182
        Period.ANIO -> 365
        Period.TODO -> null
    }

internal fun buildPortfolioComparison(
    summary: PortfolioSummary,
    period: Period,
): PortfolioReturn? {
    val comparison = summary.comparison ?: return null
    val lastDate = comparison.dates.lastOrNull() ?: return null
    val start = period.comparisonDays?.let { days ->
        comparison.dates.indexOfFirst { it >= lastDate.minusDays(days) }
    } ?: 0
    val values = comparison.comparableValues.toMutableList()
    // El historial de Valor puede haber cambiado al revalorizar; aquí se usa el cierre publicado.
    values[values.lastIndex] += MoneyMath.toDecimal(summary.total.valueMinor, summary.currency) - comparison.investments.last()
    return portfolioReturn(
        comparison.dates, values, comparison.flows, start,
        comparison.indices.associate { it.id to it.levels },
    )
}
