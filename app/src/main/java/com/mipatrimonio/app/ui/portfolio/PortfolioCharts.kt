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
/** Lo que un producto ya trae como «Otros»: «Otros» es solo lo que se agrupa por pequeño. */
internal const val UNDETAILED_EXPOSURE = "Sin detallar"
private val trailingGroups = listOf(UNDETAILED_EXPOSURE, GLOBAL_EXPOSURE, UNCLASSIFIED_EXPOSURE)

/** Porcentaje por debajo del cual se agrupa. */
private val GROUPED_BELOW = BigDecimal.ONE

internal enum class ExposureAxis(val fractions: (PortfolioExposure) -> List<ExposureFraction>) {
    REGION(PortfolioExposure::regions),
    COUNTRY(PortfolioExposure::countries),
    SECTOR(PortfolioExposure::sectors),
}

/** [inside] es lo que agrupa «Otros», de mayor a menor. */
internal data class ExposureGroup(val name: String, val valueMinor: Long, val inside: List<ExposureGroup> = emptyList())

/** Lo invertido que se reparte, incluido lo que no llega a un céntimo. */
internal fun exposureInvestedMinor(summary: PortfolioSummary): Long =
    summary.products.filter { it.exposure != null && it.valueMinor > 0L }.sumOf { it.valueMinor }

/** Todos los grupos, de mayor a menor; con [groupSmall], los menores del 1 % van juntos en «Otros». */
internal fun aggregateExposure(summary: PortfolioSummary, axis: ExposureAxis, groupSmall: Boolean = false): List<ExposureGroup> {
    val amounts = mutableMapOf<String, BigDecimal>()
    var invested = BigDecimal.ZERO
    for (product in summary.products) {
        val exposure = product.exposure ?: continue
        if (product.valueMinor <= 0L) continue
        val value = MoneyMath.toDecimal(product.valueMinor, summary.currency)
        invested += value
        for ((published, fraction) in axis.fractions(exposure)) {
            val name = if (published == OTHER_EXPOSURE) UNDETAILED_EXPOSURE else published
            amounts[name] = amounts.getOrDefault(name, BigDecimal.ZERO) + value * fraction
        }
    }
    if (invested.signum() == 0) return emptyList()

    val groups = amounts.map { (name, amount) -> name to amount }
        .sortedWith(compareBy<Pair<String, BigDecimal>> { trailingGroups.indexOf(it.first) }.thenByDescending { it.second })
        .map { (name, amount) -> ExposureGroup(name, MoneyMath.toMinor(amount, summary.currency)) to amount }
        .filter { (group, _) -> group.valueMinor > 0L }
    // Se decide con el porcentaje tal como se enseña, igual que en la web.
    val (small, large) = groups.partition { (_, amount) ->
        groupSmall && amount.movePointRight(2).divide(invested, 2, RoundingMode.HALF_UP) < GROUPED_BELOW
    }
    val shown = large.map { it.first }
    if (small.isEmpty()) return shown
    val other = ExposureGroup(
        OTHER_EXPOSURE, MoneyMath.toMinor(small.sumOf { it.second }, summary.currency), small.map { it.first },
    )
    val end = shown.indexOfFirst { it.name in trailingGroups }.takeIf { it >= 0 } ?: shown.size
    return shown.take(end) + other + shown.drop(end)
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
