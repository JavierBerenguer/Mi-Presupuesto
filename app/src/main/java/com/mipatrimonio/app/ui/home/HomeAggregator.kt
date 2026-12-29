package com.mipatrimonio.app.ui.home

import com.mipatrimonio.app.data.sync.PortfolioSummary
import com.mipatrimonio.app.data.sync.PortfolioHistoryPoint
import com.mipatrimonio.app.domain.calc.AccountBalance
import com.mipatrimonio.app.domain.calc.AccountShare
import com.mipatrimonio.app.domain.calc.BalanceCalculator
import com.mipatrimonio.app.domain.calc.BudgetCalculator
import com.mipatrimonio.app.domain.calc.CategorySpend
import com.mipatrimonio.app.domain.calc.LiquidityBalanceCalculator
import com.mipatrimonio.app.domain.calc.LiquidityMovement
import com.mipatrimonio.app.domain.calc.InvestmentCashFlow
import com.mipatrimonio.app.domain.calc.InvestmentStats
import com.mipatrimonio.app.domain.calc.MonthTotals
import com.mipatrimonio.app.domain.calc.NetWorth
import com.mipatrimonio.app.domain.calc.NetWorthCalculator
import com.mipatrimonio.app.domain.calc.PeriodTotals
import com.mipatrimonio.app.domain.calc.StatsCalculator
import com.mipatrimonio.app.domain.calc.RoundUpCalculator
import com.mipatrimonio.app.domain.calc.prepareStatisticsTransactions
import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.AccountBalanceRecord
import com.mipatrimonio.app.domain.model.Budget
import com.mipatrimonio.app.domain.model.BudgetPeriod
import com.mipatrimonio.app.domain.model.MoneyMath
import com.mipatrimonio.app.domain.model.Category
import com.mipatrimonio.app.domain.model.InvestmentKind
import com.mipatrimonio.app.domain.model.Transaction
import com.mipatrimonio.app.domain.model.Transfer
import com.mipatrimonio.app.domain.notifications.NotificationRecord
import com.mipatrimonio.app.domain.notifications.NotificationStructure
import com.mipatrimonio.app.domain.usecase.HistoryCalculator
import com.mipatrimonio.app.domain.usecase.NetWorthPoint
import com.mipatrimonio.app.domain.usecase.Period
import com.mipatrimonio.app.ui.portfolio.PortfolioPeriod
import com.mipatrimonio.app.ui.portfolio.buildPortfolioComparison
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.Normalizer
import java.time.LocalDate
import java.time.Instant
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import java.util.Locale

data class BudgetRemaining(val remainingMinor: Long, val currency: String)

data class InvestmentClassSummary(val name: String, val valueMinor: Long, val weightPercent: Int)

data class InvestmentSummary(
    val valueMinor: Long,
    val gainMinor: Long,
    val returnRate: BigDecimal?,
    val irr: BigDecimal?,
    val classes: List<InvestmentClassSummary>,
    val generated: String,
    val isOwn: Boolean,
    val localPricesAt: Instant? = null,
)

data class AssetAllocation(val cashPercent: Int, val investmentsPercent: Int)

enum class EvolutionSeries { LIQUIDITY, INVESTMENT, TOTAL }

data class LiquidityCushion(
    val liquidCashMinor: Long,
    val averageLivingExpenseMinor: Long,
    val averageTotalExpenseMinor: Long,
    val coveredMonthsWithoutInvesting: BigDecimal,
    val coveredMonthsContinuingInvesting: BigDecimal?,
)

data class HomeState(
    val hasAccounts: Boolean,
    val hasFinancialData: Boolean,
    val accountCount: Int,
    val baseCurrency: String,
    val netWorth: NetWorth,
    val month: YearMonth,
    val monthTotals: PeriodTotals,
    val savingRatePercent: BigDecimal?,
    val budgetRemaining: BudgetRemaining?,
    val period: Period,
    val netWorthSeries: List<NetWorthPoint>,
    val selectedEvolutionSeries: EvolutionSeries,
    val hasInvestmentHistory: Boolean,
    val investmentHistoryUpdated: String?,
    val investmentPricesAt: Instant? = null,
    val monthlySeries: List<MonthTotals>,
    val expenseByCategory: List<CategorySpend>,
    val hideAmounts: Boolean,
    val spentIncomePercent: Int?,
    val displayedNetWorthMinor: Long,
    val displayedVariationMinor: Long,
    val investments: InvestmentSummary?,
    val allocation: AssetAllocation?,
    val liquidityCushion: LiquidityCushion?,
    /** Compras de inversión en el periodo. */
    val investedInPeriodMinor: Long = 0L,
    val withdrawnInPeriodMinor: Long = 0L,
    val returnsInPeriodMinor: Long = 0L,
    val investedThisMonthMinor: Long = 0L,
    val withdrawnThisMonthMinor: Long = 0L,
    val returnsThisMonthMinor: Long = 0L,
    val displayedCashMinor: Long = netWorth.cashMinor,
    val roundUpPendingMinor: Long = 0L,
    val localOnly: Boolean = false,
)

fun budgetRemaining(
    budgets: List<Budget>,
    transactions: List<Transaction>,
    categories: List<Category>,
    baseCurrency: String,
    today: LocalDate,
): BudgetRemaining? {
    val monthly = budgets.filter { !it.archived && it.period == BudgetPeriod.MENSUAL && it.currency == baseCurrency }
    val statuses = monthly.map { BudgetCalculator.status(it, transactions, categories, today, today) }
        .filter { it.applies }
    if (statuses.isEmpty()) return null
    val global = statuses.firstOrNull { it.budget.categoryRules.isEmpty() }
    val remaining = global?.remainingMinor ?: statuses.fold(0L) { sum, status ->
        Math.addExact(sum, status.remainingMinor)
    }
    return BudgetRemaining(remaining, baseCurrency)
}

@Suppress("LongParameterList")
fun buildHomeState(
    baseCurrency: String,
    accounts: List<Account>,
    transactions: List<Transaction>,
    transfers: List<Transfer>,
    categories: List<Category>,
    budgets: List<Budget>,
    today: LocalDate,
    period: Period,
    hideAmounts: Boolean = false,
    liquidityMovements: List<LiquidityMovement> = emptyList(),
    investmentCashFlows: List<InvestmentCashFlow> = emptyList(),
    portfolioSummary: PortfolioSummary? = null,
    accountBalanceRecords: List<AccountBalanceRecord> = emptyList(),
    evolutionSeries: EvolutionSeries = EvolutionSeries.TOTAL,
    roundUpRecords: List<NotificationRecord> = emptyList(),
    roundUpStructures: List<NotificationStructure> = emptyList(),
    localOnly: Boolean = false,
): HomeState {
    val balances = accounts.map { account ->
        AccountBalance(
            account,
            BalanceCalculator.balance(
                account, transactions, transfers, today, liquidityMovements, accountBalanceRecords,
            ),
        )
    }
    val netWorth = NetWorthCalculator.compute(baseCurrency, balances)
    val pendingByAccount = RoundUpCalculator.pendingByAccount(accounts, transactions, roundUpRecords, roundUpStructures)
    val roundUpPending = if (baseCurrency == "EUR") accounts.asSequence()
        .filter { !it.archived && it.useInApp && it.currency == baseCurrency }
        .fold(0L) { total, account -> Math.addExact(
            total, AccountShare.applyShare(pendingByAccount[account.id] ?: 0L, account.shareBasisPoints),
        ) }
    else 0L
    val displayedCash = Math.subtractExact(netWorth.cashMinor, roundUpPending)
    val firstActivity = (
        transactions.map { it.date } + transfers.map { it.date } + liquidityMovements.map { it.date } +
            investmentCashFlows.map { it.date } +
            accountBalanceRecords.map { it.date }
        ).minOrNull()
    val thisMonth = YearMonth.from(today)
    val includedAccountIds = accounts.filter { !it.archived && it.useInApp && it.currency == baseCurrency }
        .mapTo(hashSetOf(), Account::id)
    val includedAccountShares = accounts.filter { !it.archived && it.useInApp && it.currency == baseCurrency }
        .associate { it.id to it.shareBasisPoints }
    val statisticsTransactions = prepareStatisticsTransactions(transactions, accounts, investmentCashFlows, categories)
    val filteredSeries = HistoryCalculator.netWorthSeries(
        baseCurrency,
        accounts,
        transactions,
        transfers,
        HistoryCalculator.sampleDates(period, today, firstActivity),
        today,
        accountBalanceRecords,
    ).map { point ->
        point.copy(
            totalMinor = Math.addExact(
                point.totalMinor,
                LiquidityBalanceCalculator.total(liquidityMovements, includedAccountShares, point.date),
            ),
        )
    }
    val monthTotals = StatsCalculator.totals(
        statisticsTransactions, baseCurrency, StatsCalculator.monthRange(thisMonth), today, categories,
    )
    val portfolio = portfolioSummary?.takeUnless { localOnly && it.products.isEmpty() }
    val investments = portfolio?.toInvestmentSummary()
    val investmentHistory = portfolio?.history
    val selectedSeries = if (investmentHistory == null && evolutionSeries == EvolutionSeries.INVESTMENT) {
        EvolutionSeries.TOTAL
    } else {
        evolutionSeries
    }
    val displayedSeries = buildEvolutionSeries(filteredSeries, investmentHistory, selectedSeries)
    val periodInvestments = InvestmentStats.breakdownMinor(
        investmentCashFlows, period.range(today, firstActivity), includedAccountIds,
    )
    val monthInvestments = InvestmentStats.breakdownMinor(
        investmentCashFlows, StatsCalculator.monthRange(thisMonth), includedAccountIds,
    )
    val dividendTransactions = statisticsTransactions.filter { it.investmentKind == InvestmentKind.DIVIDENDO }
    val monthReturns = StatsCalculator.totals(
        dividendTransactions, baseCurrency, StatsCalculator.monthRange(thisMonth), today, categories,
    ).incomeMinor
    val periodReturns = StatsCalculator.totals(
        dividendTransactions, baseCurrency, period.range(today, firstActivity), today, categories,
    ).incomeMinor
    return HomeState(
        hasAccounts = accounts.any { !it.archived },
        hasFinancialData = accounts.any { !it.archived } || investments != null,
        accountCount = accounts.count { !it.archived },
        baseCurrency = baseCurrency,
        netWorth = netWorth,
        month = thisMonth,
        monthTotals = monthTotals,
        savingRatePercent = savingRate(monthTotals),
        budgetRemaining = budgetRemaining(
            budgets, BudgetCalculator.prepareTransactions(transactions, accounts, investmentCashFlows, categories),
            categories, baseCurrency, today,
        ),
        period = period,
        netWorthSeries = displayedSeries,
        selectedEvolutionSeries = selectedSeries,
        hasInvestmentHistory = investmentHistory != null,
        investmentHistoryUpdated = portfolio?.generated?.substringBefore('T'),
        investmentPricesAt = portfolio?.localPricesAt,
        monthlySeries = StatsCalculator.monthlySeries(
            statisticsTransactions, baseCurrency, thisMonth, period.barMonths(today, firstActivity), today, categories,
        ),
        expenseByCategory = StatsCalculator.expenseByCategory(
            statisticsTransactions, categories, baseCurrency, period.range(today, firstActivity), today,
        ),
        hideAmounts = hideAmounts,
        localOnly = localOnly,
        spentIncomePercent = percentage(monthTotals.expenseMinor, monthTotals.incomeMinor),
        displayedNetWorthMinor = Math.addExact(displayedCash, investments?.valueMinor ?: 0L),
        displayedVariationMinor = if (displayedSeries.size < 2) 0L else
            Math.subtractExact(displayedSeries.last().totalMinor, displayedSeries.first().totalMinor),
        investments = investments,
        allocation = assetAllocation(displayedCash, investments?.valueMinor),
        liquidityCushion = liquidityCushion(
            baseCurrency, accounts, balances, statisticsTransactions, categories, today, investmentCashFlows,
        )
            ?.withPendingRoundUp(roundUpPending),
        investedInPeriodMinor = periodInvestments.investedMinor,
        withdrawnInPeriodMinor = periodInvestments.withdrawnMinor,
        returnsInPeriodMinor = periodReturns,
        investedThisMonthMinor = monthInvestments.investedMinor,
        withdrawnThisMonthMinor = monthInvestments.withdrawnMinor,
        returnsThisMonthMinor = monthReturns,
        displayedCashMinor = displayedCash,
        roundUpPendingMinor = roundUpPending,
    )
}

private fun LiquidityCushion.withPendingRoundUp(pendingMinor: Long): LiquidityCushion {
    if (pendingMinor == 0L) return this
    val displayedCash = Math.subtractExact(liquidCashMinor, pendingMinor)
    val withoutInvesting = monthsCovered(displayedCash, averageLivingExpenseMinor) ?: return this
    val continuing = monthsCovered(displayedCash, averageTotalExpenseMinor)
        ?.takeIf { it.compareTo(withoutInvesting) != 0 }
    return copy(
        liquidCashMinor = displayedCash,
        coveredMonthsWithoutInvesting = withoutInvesting,
        coveredMonthsContinuingInvesting = continuing,
    )
}

internal fun buildEvolutionSeries(
    liquidity: List<NetWorthPoint>,
    investmentHistory: List<PortfolioHistoryPoint>?,
    selected: EvolutionSeries,
): List<NetWorthPoint> {
    if (selected == EvolutionSeries.LIQUIDITY || investmentHistory == null) return liquidity
    var historyIndex = 0
    var lastInvestment = 0L
    return liquidity.map { point ->
        while (historyIndex < investmentHistory.size && !investmentHistory[historyIndex].date.isAfter(point.date)) {
            lastInvestment = investmentHistory[historyIndex].investmentMinor
            historyIndex++
        }
        NetWorthPoint(
            point.date,
            if (selected == EvolutionSeries.INVESTMENT) lastInvestment else Math.addExact(point.totalMinor, lastInvestment),
        )
    }
}

internal fun PortfolioSummary.toInvestmentSummary(): InvestmentSummary {
    // Los mismos euros y el mismo porcentaje que la cabecera de Inversiones.
    val sinceStart = buildPortfolioComparison(copy(comparison = comparison?.copy(indices = emptyList())), PortfolioPeriod.TODO)
        ?.takeIf { it.rates.last() != null }
    val withContributed = products.filter { it.contributedMinor > 0L }
    val gain = withContributed.fold(0L) { sum, product -> Math.addExact(sum, product.gainMinor) }
    val contributed = withContributed.fold(0L) { sum, product -> Math.addExact(sum, product.contributedMinor) }
    val includedClasses = classes.filterNot { it.name.normalized() == "efectivo" }
        .sortedByDescending { it.valueMinor }
    val includedValue = includedClasses.fold(0L) { sum, item -> Math.addExact(sum, item.valueMinor) }
    return InvestmentSummary(
        valueMinor = total.valueMinor,
        gainMinor = sinceStart?.let { MoneyMath.toMinor(it.gain, currency) } ?: gain,
        returnRate = sinceStart?.rates?.last() ?: if (contributed <= 0L) null else BigDecimal.valueOf(gain)
            .divide(BigDecimal.valueOf(contributed), 10, RoundingMode.HALF_UP),
        irr = total.irr,
        classes = includedClasses.take(4).map { item ->
            InvestmentClassSummary(item.name, item.valueMinor, percentage(item.valueMinor, includedValue) ?: 0)
        },
        generated = generated,
        isOwn = isOwn,
        localPricesAt = localPricesAt,
    )
}

internal fun savingRate(totals: PeriodTotals): BigDecimal? = if (totals.incomeMinor <= 0L) null else
    BigDecimal.valueOf(Math.subtractExact(totals.incomeMinor, totals.expenseMinor))
        .multiply(HUNDRED)
        .divide(BigDecimal.valueOf(totals.incomeMinor), 1, RoundingMode.HALF_UP)

internal fun assetAllocation(cashMinor: Long, investmentsMinor: Long?): AssetAllocation? {
    if (investmentsMinor == null || cashMinor <= 0L || investmentsMinor <= 0L) return null
    val total = Math.addExact(cashMinor, investmentsMinor)
    val cashPercent = percentage(cashMinor, total) ?: return null
    return AssetAllocation(cashPercent, 100 - cashPercent)
}

internal fun liquidityCushion(
    baseCurrency: String,
    accounts: List<Account>,
    balances: List<AccountBalance>,
    transactions: List<Transaction>,
    categories: List<Category>,
    today: LocalDate,
    investmentCashFlows: List<InvestmentCashFlow> = emptyList(),
): LiquidityCushion? {
    val previousMonth = YearMonth.from(today).minusMonths(1)
    val firstActivityMonth = transactions.asSequence()
        .filter { !it.date.isAfter(today) }
        .map { YearMonth.from(it.date) }
        .minOrNull()
        ?: return null
    if (firstActivityMonth.isAfter(previousMonth)) return null
    val availableMonths = ChronoUnit.MONTHS.between(firstActivityMonth, previousMonth) + 1L
    val months = minOf(6L, availableMonths).toInt()
    val totalSeries = StatsCalculator.monthlySeries(
        transactions, baseCurrency, previousMonth, months, today, categories,
    )
    val livingSeries = StatsCalculator.monthlySeries(
        transactions, baseCurrency, previousMonth, months, today, categories,
        StatsCalculator.investmentRootIds(categories),
    )
    val averageLivingExpense = averageExpense(livingSeries, months)
    // «Si sigues invirtiendo»: gasto total y compras menos ventas, de media en los mismos meses.
    val liquidityIds = accounts.filter { !it.archived && it.liquidity && it.currency == baseCurrency }.mapTo(hashSetOf(), Account::id)
    val window = previousMonth.minusMonths(months.toLong() - 1).atDay(1)..previousMonth.atEndOfMonth()
    val netInvested = InvestmentStats.netInvestedMinor(investmentCashFlows, window, liquidityIds)
    val averageInvested = BigDecimal.valueOf(maxOf(0L, netInvested))
        .divide(BigDecimal.valueOf(months.toLong()), 0, RoundingMode.HALF_UP).longValueExact()
    val averageTotalExpense = Math.addExact(averageExpense(totalSeries, months), averageInvested)
    if (averageLivingExpense <= 0L) return null
    val balancesByAccount = balances.associateBy { it.account.id }
    val liquidCash = accounts.asSequence()
        .filter { !it.archived && it.liquidity && it.currency == baseCurrency }
        .fold(0L) { sum, account ->
            Math.addExact(
                sum,
                AccountShare.applyShare(balancesByAccount.getValue(account.id).balanceMinor, account.shareBasisPoints),
            )
        }
    val coveredWithoutInvesting = monthsCovered(liquidCash, averageLivingExpense) ?: return null
    val coveredContinuing = monthsCovered(liquidCash, averageTotalExpense)
        ?.takeIf { it.compareTo(coveredWithoutInvesting) != 0 }
    return LiquidityCushion(
        liquidCash, averageLivingExpense, averageTotalExpense, coveredWithoutInvesting, coveredContinuing,
    )
}

internal fun monthsCovered(liquidityMinor: Long, monthlyExpenseMinor: Long): BigDecimal? =
    monthlyExpenseMinor.takeIf { it > 0L }?.let {
        liquidityMinor.toBigDecimal().divide(it.toBigDecimal(), 1, RoundingMode.HALF_UP)
    }

private fun averageExpense(series: List<MonthTotals>, months: Int): Long {
    val totalExpense = series.fold(0L) { sum, month -> Math.addExact(sum, month.expenseMinor) }
    return BigDecimal.valueOf(totalExpense)
        .divide(BigDecimal.valueOf(months.toLong()), 0, RoundingMode.HALF_UP)
        .longValueExact()
}

private fun percentage(part: Long, total: Long): Int? = if (total <= 0L) null else
    BigDecimal.valueOf(part).multiply(HUNDRED)
        .divide(BigDecimal.valueOf(total), 0, RoundingMode.HALF_UP)
        .intValueExact()

private fun String.normalized(): String = Normalizer.normalize(this, Normalizer.Form.NFD)
    .replace("\\p{M}+".toRegex(), "")
    .lowercase(Locale.ROOT)

private val HUNDRED = BigDecimal.valueOf(100L)

/**
 * Con la vista «Liquidez», las compras cuentan como gasto en la categoría
 * Inversiones (se suma a su porción o se crea). En el resto de vistas no es gasto: sigue siendo patrimonio.
 */
internal fun expenseWithInvesting(
    spends: List<CategorySpend>,
    investedMinor: Long,
    categories: List<Category>,
): List<CategorySpend> {
    if (investedMinor <= 0L) return spends
    val roots = StatsCalculator.investmentRootIds(categories)
    val rootId = categories.firstOrNull { it.id in roots && it.parentId == null }?.id ?: roots.first()
    val existing = spends.firstOrNull { it.categoryId == rootId }
    val merged = if (existing == null) spends + CategorySpend(rootId, investedMinor) else
        spends.map { if (it === existing) it.copy(amountMinor = Math.addExact(it.amountMinor, investedMinor)) else it }
    return merged.sortedByDescending { it.amountMinor }
}
