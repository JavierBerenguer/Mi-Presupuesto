package com.mipatrimonio.app.ui.portfolio

import androidx.annotation.StringRes
import com.mipatrimonio.app.R
import com.mipatrimonio.app.data.sync.ExposureFraction
import com.mipatrimonio.app.data.sync.PortfolioExposure
import com.mipatrimonio.app.data.sync.PortfolioSummary
import com.mipatrimonio.app.domain.calc.PortfolioReturn
import com.mipatrimonio.app.domain.calc.portfolioReturn
import com.mipatrimonio.app.domain.model.MoneyMath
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

/** [inside] es lo que agrupa «Otros», de mayor a menor; [smaller], cuántos no llegan a [MINIMUM_SHARE]. */
internal data class ExposureGroup(
    val name: String,
    val valueMinor: Long,
    val inside: List<ExposureShare> = emptyList(),
    val smaller: Int = 0,
)

/** [percentage] va sobre todo lo invertido. */
internal data class ExposureShare(val name: String, val valueMinor: Long, val percentage: BigDecimal)

/** Lo que un producto ya traía como «Otros», dentro del grupo «Otros». */
internal const val UNDETAILED_EXPOSURE = "Sin detallar"
private val MINIMUM_SHARE = BigDecimal("0.05")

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
    val grouped = ranked.drop(9)
    val undetailed = amounts.getOrDefault(OTHER_EXPOSURE, BigDecimal.ZERO)
    fun share(name: String, amount: BigDecimal) = ExposureShare(
        name, MoneyMath.toMinor(amount, summary.currency), amount.movePointRight(2).divide(invested, 4, RoundingMode.HALF_UP),
    ).takeIf { it.percentage >= MINIMUM_SHARE }
    val shares = grouped.mapNotNull { share(it, amounts.getValue(it)) }
    val inside = if (grouped.isEmpty()) emptyList() else shares + listOfNotNull(share(UNDETAILED_EXPOSURE, undetailed))
    amounts[OTHER_EXPOSURE] = undetailed + grouped.sumOf(amounts::getValue)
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
        when {
            minor <= 0L || percentage.signum() <= 0 -> null
            name == OTHER_EXPOSURE -> ExposureGroup(name, minor, inside, grouped.size - shares.size)
            else -> ExposureGroup(name, minor)
        }
    }
}

/** Periodos de Inversiones: los mismos que en la web y con el mismo primer día. */
enum class PortfolioPeriod(@StringRes val label: Int, private val days: Long? = null) {
    SEMANA(R.string.cartera_period_1w, 7),
    MES(R.string.ini_period_1m, 30),
    TRES_MESES(R.string.ini_period_3m, 91),
    SEIS_MESES(R.string.ini_period_6m, 182),
    ANIO_ACTUAL(R.string.cartera_period_year),
    ANIO(R.string.ini_period_1y, 365),
    TODO(R.string.ini_period_max),
    ;

    /** Se cuenta desde el último dato; el año empieza con el cierre del 31 de diciembre. */
    fun start(last: LocalDate): LocalDate = when {
        days != null -> last.minusDays(days)
        this == ANIO_ACTUAL -> LocalDate.of(last.year - 1, 12, 31)
        else -> LocalDate.MIN
    }
}

internal fun buildPortfolioComparison(
    summary: PortfolioSummary,
    period: PortfolioPeriod,
): PortfolioReturn? {
    val comparison = summary.comparison ?: return null
    val firstDay = period.start(comparison.dates.last())
    val start = comparison.dates.indexOfFirst { it >= firstDay }
    val values = comparison.comparableValues.toMutableList()
    // Lo que ha cambiado la cabecera con los precios del móvil desde que la web publicó.
    values[values.lastIndex] += MoneyMath.toDecimal(summary.total.valueMinor, summary.currency) - comparison.publishedValue
    return portfolioReturn(
        comparison.dates, values, comparison.flows, start,
        comparison.indices.associate { it.id to it.levels },
    )
}
