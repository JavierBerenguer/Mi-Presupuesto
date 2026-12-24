package com.mipatrimonio.app.domain.calc

import com.mipatrimonio.app.domain.model.MoneyMath
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate

data class PortfolioFlow(val date: LocalDate, val amount: BigDecimal)

internal data class PortfolioReturn(
    val dates: List<LocalDate>,
    val rates: List<BigDecimal?>,
    val gain: BigDecimal,
    val referenceRates: Map<String, List<BigDecimal?>>,
)

internal fun portfolioReturn(
    dates: List<LocalDate>,
    values: List<BigDecimal>,
    flows: List<PortfolioFlow>,
    startIndex: Int = 0,
    indices: Map<String, List<BigDecimal>> = emptyMap(),
): PortfolioReturn? {
    if (dates.isEmpty() || values.size != dates.size || flows.isEmpty() || startIndex !in dates.indices) return null
    val entries = flows.groupBy { minOf(it.date, dates.last()) }
        .mapValues { (_, dailyFlows) -> -dailyFlows.sumOf { it.amount } }
    val cash = dates.map { entries[it] ?: BigDecimal.ZERO }.toMutableList()
    val first = dates.indices.firstOrNull { values[it].signum() != 0 || cash[it].signum() != 0 } ?: -1
    val start = maxOf(startIndex, first)
    if (start > first) cash[start] = values[start]

    var paid = BigDecimal.ZERO
    var capital = BigDecimal.ZERO
    val days = (start..dates.lastIndex).map { index ->
        // Math.round de la web resuelve los medios céntimos hacia arriba, también en negativo.
        paid = (paid + cash[index] + BigDecimal("0.005")).setScale(2, RoundingMode.FLOOR)
        capital = maxOf(capital, paid)
        ReturnDay(index, paid, capital)
    }

    val references = indices.filterValues { it.size == dates.size && it.all { level -> level.signum() > 0 } }
        .mapValues { (_, levels) ->
            var units = BigDecimal.ZERO
            days.map { day ->
                val level = levels[day.index]
                units += cash[day.index].divide(level, MoneyMath.CONTEXT)
                day.rate(units.multiply(level, MoneyMath.CONTEXT))
            }
        }
    return PortfolioReturn(
        dates.drop(start), days.map { it.rate(values[it.index]) }, values.last() - paid, references,
    )
}

private data class ReturnDay(val index: Int, val paid: BigDecimal, val capital: BigDecimal) {
    fun rate(value: BigDecimal): BigDecimal? =
        if (capital.signum() > 0) (value - paid).divide(capital, MoneyMath.CONTEXT) else null
}
