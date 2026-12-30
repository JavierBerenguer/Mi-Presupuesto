package com.mipatrimonio.app.ui.wealth

import com.mipatrimonio.app.data.sync.EmergencyFund
import com.mipatrimonio.app.data.sync.EmergencyFundMode
import com.mipatrimonio.app.data.sync.PortfolioMilestone
import com.mipatrimonio.app.data.sync.PortfolioMonth
import com.mipatrimonio.app.data.sync.PortfolioMonthComponent
import com.mipatrimonio.app.data.sync.PortfolioProjection
import com.mipatrimonio.app.data.sync.WealthTarget
import com.mipatrimonio.app.domain.model.Currencies
import com.mipatrimonio.app.domain.model.MoneyMath
import com.mipatrimonio.app.ui.home.monthsCovered
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

internal const val WEALTH_CURRENCY = Currencies.EUR

internal data class TargetProgress(
    val label: String?,
    val amountMinor: Long,
    val fraction: BigDecimal,
    val remainingMinor: Long,
)

internal fun targetProgress(
    target: WealthTarget?, netWorth: Long, milestones: List<PortfolioMilestone>,
): TargetProgress? {
    val current = netWorth.coerceAtLeast(0L)
    val own = target?.takeIf { it.active && (it.amountMinor ?: 0L) > current }
    val amount = own?.amountMinor ?: milestones.firstOrNull { it.amountMinor > current }?.amountMinor
        ?: return null
    if (netWorth < amount - Long.MAX_VALUE) return null
    val fraction = current.toBigDecimal().divide(amount.toBigDecimal(), 8, RoundingMode.HALF_EVEN)
    return TargetProgress(own?.label, amount, fraction, amount - netWorth)
}

internal val PortfolioMonth.changeMinor: Long get() = Math.addExact(savingsMinor, marketMinor)
internal val PortfolioMonthComponent.changeMinor: Long get() = Math.subtractExact(endMinor, startMinor)

internal fun orderedComponents(month: PortfolioMonth): List<PortfolioMonthComponent> =
    month.components.filterNot(PortfolioMonthComponent::isEmpty)
        .sortedByDescending { it.changeMinor.toBigInteger().abs() }

private val PortfolioMonthComponent.isEmpty: Boolean
    get() = listOf(startMinor, endMinor, savingsMinor, marketMinor, newMinor, purchasesMinor, salesMinor).all { it == 0L }

internal enum class MonthlyMovement { PURCHASES, SALES, RETURNS }

internal fun monthlyMovements(month: PortfolioMonth): List<Pair<MonthlyMovement, Long>> {
    val amounts = listOf(
        MonthlyMovement.PURCHASES to month.purchasesMinor,
        MonthlyMovement.SALES to month.salesMinor,
        MonthlyMovement.RETURNS to month.returnsMinor,
    )
    return amounts.filter { (_, amount) -> amount != 0L }.ifEmpty { amounts.take(1) }
}

internal fun fundCoverage(fund: EmergencyFund, averageExpenseMinor: Long?): BigDecimal? {
    val goal = fund.goal
    val expense = when {
        goal == null -> averageExpenseMinor
        goal.mode == EmergencyFundMode.MONTHS -> goal.monthlyExpenseMinor
        else -> null
    }
    return expense?.let { monthsCovered(fund.liquidityMinor, it) }
}

internal fun fundProgress(fund: EmergencyFund): BigDecimal? = fund.goal?.let { goal ->
    fund.liquidityMinor.toBigDecimal().divide(goal.amountMinor.toBigDecimal(), MathContext.DECIMAL128)
}

internal const val MONTHLY_STEP_MINOR = 5_000L
internal const val MAX_MONTHLY_STEPS = 60

internal fun initialMonthlySteps(paceMinor: Long?): Int {
    val pace = paceMinor?.takeUnless { it == 0L } ?: 50_000L
    return pace.toBigDecimal()
        .divide(MONTHLY_STEP_MINOR.toBigDecimal(), 0, RoundingMode.HALF_UP)
        .coerceIn(BigDecimal.ZERO, MAX_MONTHLY_STEPS.toBigDecimal()).toInt()
}

internal data class ProjectionPoint(val valueMinor: Long, val contributedMinor: Long) {
    val marketMinor: Long get() = Math.subtractExact(valueMinor, contributedMinor)
}

internal fun projectWealth(
    start: PortfolioProjection,
    years: Int,
    annualRate: BigDecimal,
    monthlyMinor: Long,
): List<ProjectionPoint> {
    val factor = BigDecimal.ONE + annualRate.divide(12.toBigDecimal(), MathContext.DECIMAL128)
    val monthly = MoneyMath.toDecimal(monthlyMinor, WEALTH_CURRENCY)
    var value = MoneyMath.toDecimal(start.valueMinor, WEALTH_CURRENCY)
    var contributed = MoneyMath.toDecimal(start.contributedMinor, WEALTH_CURRENCY)
    return List(years * 12 + 1) {
        val point = ProjectionPoint(webProjectionMinor(value), webProjectionMinor(contributed))
        value = value.multiply(factor, MathContext.DECIMAL128) + monthly
        contributed += monthly
        point
    }
}

// La web redondea cada punto a euros, con los empates hacia arriba. La capitalización conserva la precisión.
private fun webProjectionMinor(value: BigDecimal): Long =
    MoneyMath.toMinor((value + BigDecimal("0.5")).setScale(0, RoundingMode.FLOOR), WEALTH_CURRENCY)
