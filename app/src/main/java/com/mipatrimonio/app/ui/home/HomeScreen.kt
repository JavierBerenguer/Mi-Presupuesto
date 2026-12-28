package com.mipatrimonio.app.ui.home

import com.mipatrimonio.app.data.repository.UndefinedAutomation
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mipatrimonio.app.R
import com.mipatrimonio.app.domain.model.Category
import com.mipatrimonio.app.domain.model.MoneyMath
import com.mipatrimonio.app.domain.usecase.Period
import com.mipatrimonio.app.ui.common.EmptyState
import com.mipatrimonio.app.ui.common.LoadingBox
import com.mipatrimonio.app.ui.common.MoneyColors
import com.mipatrimonio.app.ui.common.NetWorthNotices
import com.mipatrimonio.app.ui.common.appViewModel
import com.mipatrimonio.app.ui.common.label
import com.mipatrimonio.app.ui.common.charts.BarGroup
import com.mipatrimonio.app.ui.common.charts.ChartFormHeader
import com.mipatrimonio.app.ui.common.charts.ChartPoint
import com.mipatrimonio.app.ui.common.charts.LineChart
import com.mipatrimonio.app.ui.common.charts.TreemapChart
import com.mipatrimonio.app.ui.common.pointLabel
import com.mipatrimonio.app.ui.common.charts.DonutChart
import com.mipatrimonio.app.ui.common.charts.DonutSlice
import com.mipatrimonio.app.ui.common.charts.GroupedBarChart
import com.mipatrimonio.app.ui.common.compactAmount
import com.mipatrimonio.app.ui.common.formatDecimal
import com.mipatrimonio.app.ui.common.monthLabel
import com.mipatrimonio.app.ui.common.monthName
import com.mipatrimonio.app.ui.portfolio.formatDesktopTime
import com.mipatrimonio.app.ui.portfolio.formatPortfolioPriceTime
import com.mipatrimonio.app.ui.portfolio.percentSign
import com.mipatrimonio.app.ui.portfolio.signedPercent
import com.mipatrimonio.app.ui.portfolio.variationPercent
import com.mipatrimonio.app.ui.common.resolvedIconKey
import com.mipatrimonio.app.ui.components.SegmentedControl
import com.mipatrimonio.app.ui.components.RoundHeaderButton
import com.mipatrimonio.app.ui.components.VariationBadge
import com.mipatrimonio.app.ui.components.VariationText
import com.mipatrimonio.app.ui.components.MainAmount
import com.mipatrimonio.app.ui.components.ProgressBar
import com.mipatrimonio.app.ui.components.SectionCard
import java.math.BigDecimal
import java.math.RoundingMode

private val NO_CATEGORY_COLOR = Color(0xFF8D99AE)

@Composable
fun HomeScreen(
    onOpenAccounts: () -> Unit,
    onOpenPortfolio: () -> Unit,
    onOpenSync: () -> Unit,
    onOpenAutomation: (UndefinedAutomation) -> Unit = {},
    onOpenFund: () -> Unit = {},
    viewModel: HomeViewModel = appViewModel { c ->
        HomeViewModel(c.ledger, c.settings, c.sync, c.notifications.undefinedAutomation, c.prices)
    },
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val categories by viewModel.categories.collectAsStateWithLifecycle()
    val automation by viewModel.automation.collectAsStateWithLifecycle()
    val s = state ?: run { LoadingBox(); return }
    val refreshing by viewModel.isRefreshing.collectAsStateWithLifecycle()
    PullToRefreshBox(isRefreshing = refreshing, onRefresh = viewModel::refresh) {
        HomeContent(s, categories, onOpenAccounts, onOpenPortfolio, onOpenSync, { onOpenAutomation(automation) },
            viewModel::setHideAmounts, viewModel::selectPeriod, viewModel::selectEvolutionSeries, automation, onOpenFund)
    }
}

@Composable
internal fun HomeContent(
    state: HomeState,
    categories: List<Category>,
    onOpenAccounts: () -> Unit = {},
    onOpenPortfolio: () -> Unit = {},
    onOpenSync: () -> Unit = {},
    onOpenAutomation: () -> Unit = {},
    onHideChange: (Boolean) -> Unit = {},
    onSelectPeriod: (Period) -> Unit = {},
    onSelectSeries: (EvolutionSeries) -> Unit = {},
    automation: UndefinedAutomation = UndefinedAutomation(),
    onOpenFund: () -> Unit = {},
) {
    val s = state
    if (!s.hasFinancialData) {
        EmptyState(
            icon = Icons.Outlined.AccountBalanceWallet,
            message = stringResource(R.string.ini_welcome_empty),
            actionLabel = stringResource(R.string.ini_create_account),
            onAction = onOpenAccounts,
            secondaryAction = {
                if (s.localOnly) TextButton(onClick = onOpenPortfolio) { Text(stringResource(R.string.local_home_add)) }
            },
        )
        return
    }
    val hiddenAmount = stringResource(R.string.common_hidden_amount)
    val format: (Long) -> String = { amount ->
        if (s.hideAmounts) hiddenAmount else MoneyMath.format(amount, s.baseCurrency)
    }

    Column(
        Modifier.statusBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        NetWorthHeader(s, format, onHideChange)
        EvolutionCard(s, format, onSelectSeries, onSelectPeriod)
        SummaryCards(s, format, onOpenAccounts, onOpenPortfolio, onOpenSync)
        if (s.netWorth.excludedCurrencies.isNotEmpty()) NetWorthNotices(s.netWorth)
        if (!automation.isEmpty) UndefinedAutomationCard(automation, onOpenAutomation)
        MonthCard(s, format, hiddenAmount)
        s.liquidityCushion?.let { LiquidityCushionCard(it, format, onOpenFund) }
        s.investments?.let { InvestmentsCard(it, format, onOpenPortfolio, s.localOnly) }
        Text(stringResource(R.string.ini_analysis), style = MaterialTheme.typography.titleLarge)
        ExpenseDistributionCard(s, categories, format)
        IncomeExpensesCard(s, format)
        Spacer(Modifier.height(88.dp))
    }
}

@Composable
private fun NetWorthHeader(state: HomeState, format: (Long) -> String, onHideChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.ini_networth), color = MaterialTheme.colorScheme.onSurfaceVariant)
            MainAmount(format(state.displayedNetWorthMinor))
            val variation = stringResource(
                R.string.ini_variation_for_period,
                format(state.displayedVariationMinor),
                if (state.period == Period.MES) monthLabel(state.month) else state.period.label(),
            )
            VariationBadge(if (state.hideAmounts) 0L else state.displayedVariationMinor, variation)
        }
        RoundHeaderButton(onClick = { onHideChange(!state.hideAmounts) }) {
            Icon(
                if (state.hideAmounts) Icons.Outlined.Visibility else Icons.Outlined.VisibilityOff,
                contentDescription = stringResource(
                    if (state.hideAmounts) R.string.ini_show_amounts else R.string.ini_hide_amounts,
                ),
            )
        }
    }
}

@Composable
private fun AllocationBar(allocation: AssetAllocation) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(stringResource(R.string.ini_allocation_cash, allocation.cashPercent), Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                stringResource(R.string.ini_allocation_investments, allocation.investmentsPercent),
                Modifier.weight(1f),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelMedium,
                textAlign = androidx.compose.ui.text.style.TextAlign.End,
            )
        }
        Row(Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(50))) {
            if (allocation.cashPercent > 0) {
                Box(
                    Modifier.weight(allocation.cashPercent.toFloat()).fillMaxHeight()
                        .background(MaterialTheme.colorScheme.primary),
                )
            }
            if (allocation.investmentsPercent > 0) {
                Box(
                    Modifier.weight(allocation.investmentsPercent.toFloat()).fillMaxHeight()
                        .background(MaterialTheme.colorScheme.tertiary),
                )
            }
        }
    }
}

@Composable
private fun SummaryCards(
    state: HomeState,
    format: (Long) -> String,
    onOpenAccounts: () -> Unit,
    onOpenPortfolio: () -> Unit,
    onOpenSync: () -> Unit,
) {
    SectionCard {
        val investments = state.investments
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(
                Modifier.weight(1f).heightIn(min = 48.dp).clickable(onClick = if (investments == null && !state.localOnly) onOpenSync else onOpenPortfolio),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(stringResource(R.string.ini_investments), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (investments == null && state.localOnly) {
                    Text(stringResource(R.string.local_home_add), color = MaterialTheme.colorScheme.primary)
                } else if (investments == null) {
                    Text(stringResource(R.string.ini_no_rumbo_data), style = MaterialTheme.typography.titleSmall)
                    Text(
                        stringResource(R.string.ini_open_sync),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                } else {
                    Text(format(investments.valueMinor), style = cardAmountStyle())
                    InvestmentGain(investments, format, state.hideAmounts)
                }
            }
            Column(
                Modifier.weight(1f).heightIn(min = 48.dp).clickable(onClick = onOpenAccounts),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(stringResource(R.string.ini_accounts), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(format(state.displayedCashMinor), style = cardAmountStyle())
                Text(
                    pluralStringResource(R.plurals.ini_account_count, state.accountCount, state.accountCount),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        state.allocation?.let { AllocationBar(it) }
    }
}

@Composable
private fun InvestmentGain(summary: InvestmentSummary, format: (Long) -> String, hideAmounts: Boolean) {
    VariationText(if (hideAmounts) 0L else summary.gainMinor, format(summary.gainMinor))
    summary.returnRate?.let { VariationText(percentSign(it), signedPercent(it)) }
}

@Composable
private fun periodLabel(period: Period): String = stringResource(
    when (period) {
        Period.MES -> R.string.ini_period_1m
        Period.TRES_MESES -> R.string.ini_period_3m
        Period.SEIS_MESES -> R.string.ini_period_6m
        Period.ANIO -> R.string.ini_period_1y
        Period.TODO -> R.string.ini_period_max
    },
)

@Composable
private fun PeriodTabs(period: Period, onSelect: (Period) -> Unit) {
    SegmentedControl(
        options = Period.entries.map { periodLabel(it) },
        selectedIndex = Period.entries.indexOf(period),
        onSelected = { onSelect(Period.entries[it]) },
    )
}

@Composable
private fun EvolutionCard(state: HomeState, format: (Long) -> String, onSelectSeries: (EvolutionSeries) -> Unit, onSelectPeriod: (Period) -> Unit) {
    SectionCard {
        val seriesOptions = if (state.hasInvestmentHistory) EvolutionSeries.entries else
            listOf(EvolutionSeries.LIQUIDITY, EvolutionSeries.TOTAL)
        Row(Modifier.fillMaxWidth()) {
            SegmentedControl(
                options = seriesOptions.map { series ->
                    stringResource(
                        when (series) {
                            EvolutionSeries.LIQUIDITY -> R.string.ini_evolution_liquidity
                            EvolutionSeries.INVESTMENT -> R.string.ini_evolution_investment
                            EvolutionSeries.TOTAL -> R.string.ini_evolution_total
                        },
                    )
                },
                selectedIndex = seriesOptions.indexOf(state.selectedEvolutionSeries).coerceAtLeast(0),
                onSelected = { onSelectSeries(seriesOptions[it]) },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        // Con ejes, cuadrícula e importes (el mismo gráfico que tenía la antigua pantalla Patrimonio).
        LineChart(
            points = state.netWorthSeries.map { ChartPoint(pointLabel(it.date, state.period), it.totalMinor) },
            formatValue = format,
            description = stringResource(R.string.ini_chart_networth_desc),
            emptyText = stringResource(R.string.ini_no_data_period),
            formatAxis = { if (state.hideAmounts) format(it) else compactAmount(it, state.baseCurrency) },
        )
        PeriodTabs(state.period, onSelectPeriod)
        if (state.localOnly) {
            state.investmentPricesAt?.let { downloaded ->
                Text(stringResource(R.string.cartera_prices_at, formatPortfolioPriceTime(downloaded)),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else if (state.hasInvestmentHistory) {
            Text(
                state.investmentPricesAt?.let { downloaded ->
                    stringResource(R.string.ini_chart_networth_note_prices, formatDesktopTime(state.investmentHistoryUpdated), formatPortfolioPriceTime(downloaded))
                } ?: stringResource(R.string.ini_chart_networth_note, formatDesktopTime(state.investmentHistoryUpdated)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else if (state.investments != null) Text(
            stringResource(R.string.cartera_history_partial),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun UndefinedAutomationCard(automation: UndefinedAutomation, onClick: () -> Unit) {
    SectionCard(Modifier.clickable(onClick = onClick)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                if (automation.notifications > 0) Text(
                    pluralStringResource(R.plurals.ini_undefined_notifications, automation.notifications, automation.notifications),
                    style = MaterialTheme.typography.titleMedium,
                )
                if (automation.merchants > 0) Text(
                    pluralStringResource(R.plurals.ini_undefined_merchants, automation.merchants, automation.merchants),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    stringResource(R.string.ini_undefined_help),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(Icons.Outlined.ChevronRight, stringResource(R.string.ini_open_undefined))
        }
    }
}

@Composable
private fun MonthCard(state: HomeState, format: (Long) -> String, hiddenAmount: String) {
    SectionCard {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(monthName(state.month), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge.copy(fontSize = 18.sp))
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.End) {
                Text(stringResource(R.string.ini_saving), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    signedAmount(state.monthTotals.balanceMinor, state.baseCurrency, state.hideAmounts, hiddenAmount, "+"),
                    color = gainColor(state.monthTotals.balanceMinor),
                    style = MaterialTheme.typography.titleMedium,
                    textAlign = androidx.compose.ui.text.style.TextAlign.End,
                )
            }
        }
        val maximum = maxOf(state.monthTotals.incomeMinor, state.monthTotals.expenseMinor)
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            LabeledAmount(
                stringResource(R.string.ini_income),
                signedAmount(state.monthTotals.incomeMinor, state.baseCurrency, state.hideAmounts, hiddenAmount, "+"),
                MoneyColors.positive,
            )
            ProgressBar(monthBarFraction(state.monthTotals.incomeMinor, maximum))
            LabeledAmount(
                stringResource(R.string.ini_expenses),
                signedAmount(state.monthTotals.expenseMinor, state.baseCurrency, state.hideAmounts, hiddenAmount, "−"),
                MoneyColors.negative,
            )
            ProgressBar(monthBarFraction(state.monthTotals.expenseMinor, maximum), progressColor = MoneyColors.negative)
            if (state.investedThisMonthMinor != 0L) LabeledAmount(
                stringResource(R.string.ini_invested_this_month), format(state.investedThisMonthMinor), MaterialTheme.colorScheme.onSurface,
            )
            if (state.withdrawnThisMonthMinor != 0L) LabeledAmount(
                stringResource(R.string.ini_withdrawn_this_month), format(state.withdrawnThisMonthMinor), MaterialTheme.colorScheme.onSurface,
            )
            if (state.returnsThisMonthMinor != 0L) LabeledAmount(
                stringResource(R.string.ini_returns_this_month), format(state.returnsThisMonthMinor), MaterialTheme.colorScheme.onSurface,
            )
        }
        state.savingRatePercent?.let {
            Text(stringResource(R.string.ini_saving_rate, decimal(it)), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
        state.spentIncomePercent?.let { percent ->
            Text(stringResource(R.string.ini_spent_percent, percent), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
        if (state.monthTotals.excludedCount > 0) {
            Text(
                stringResource(R.string.ini_month_excluded, state.monthTotals.excludedCount),
                style = MaterialTheme.typography.bodySmall,
                color = MoneyColors.warning,
            )
        }
        state.budgetRemaining?.let {
            Text(stringResource(R.string.ini_budget_remaining), style = MaterialTheme.typography.labelMedium)
            Text(format(it.remainingMinor), style = MaterialTheme.typography.titleLarge)
        }
    }
}

@Composable
private fun LiquidityCushionCard(cushion: LiquidityCushion, format: (Long) -> String, onOpenFund: () -> Unit) {
    SectionCard(
        modifier = Modifier.clickable(onClick = onOpenFund),
        title = stringResource(R.string.ini_liquidity_cushion),
    ) {
        Text(
            cushion.coveredMonthsContinuingInvesting?.let { continuing ->
                stringResource(
                    R.string.ini_liquidity_months_double,
                    decimal(cushion.coveredMonthsWithoutInvesting),
                    decimal(continuing),
                )
            } ?: stringResource(R.string.ini_liquidity_months, decimal(cushion.coveredMonthsWithoutInvesting)),
            style = MaterialTheme.typography.titleMedium,
        )
        Text(
            stringResource(
                if (cushion.coveredMonthsContinuingInvesting == null) R.string.ini_average_expense
                else R.string.ini_average_living_expense,
                format(cushion.averageLivingExpenseMinor),
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        cushion.coveredMonthsContinuingInvesting?.let {
            Text(
                stringResource(R.string.ini_average_total_expense, format(cushion.averageTotalExpenseMinor)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun InvestmentsCard(summary: InvestmentSummary, format: (Long) -> String, onOpenPortfolio: () -> Unit, localOnly: Boolean) {
    SectionCard(title = stringResource(R.string.ini_investments_summary)) {
        if (summary.returnRate == null) {
            LabeledAmount(stringResource(R.string.ini_return), stringResource(R.string.ini_not_available), MaterialTheme.colorScheme.onSurfaceVariant)
        }
        LabeledAmount(
            stringResource(if (localOnly || summary.localPricesAt == null) R.string.ini_irr else R.string.ini_irr_desktop),
            summary.irr?.let(::variationPercent)
                ?: stringResource(R.string.ini_not_available),
            MaterialTheme.colorScheme.onSurface,
        )
        summary.classes.forEach { item ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(item.name, Modifier.weight(1f))
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.End) {
                    Text(format(item.valueMinor), style = MaterialTheme.typography.bodyMedium)
                    Text(stringResource(R.string.ini_class_weight, item.weightPercent), style = MaterialTheme.typography.labelMedium)
                }
            }
        }
        if (localOnly) summary.localPricesAt?.let {
            Text(stringResource(R.string.cartera_prices_at, formatPortfolioPriceTime(it)),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else Text(
            summary.localPricesAt?.let { downloaded ->
                stringResource(R.string.ini_rumbo_updated_prices, formatDesktopTime(summary.generated), formatPortfolioPriceTime(downloaded))
            } ?: stringResource(R.string.ini_rumbo_updated, formatDesktopTime(summary.generated)),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClick = onOpenPortfolio).padding(vertical = 10.dp),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.ini_open_portfolio), color = MaterialTheme.colorScheme.primary)
            Icon(Icons.Outlined.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
private fun ExpenseDistributionCard(state: HomeState, categories: List<Category>, format: (Long) -> String) {
    var asRing by rememberSaveable { mutableStateOf(true) }
    SectionCard {
        ChartFormHeader(stringResource(R.string.ini_chart_expense_distribution), asRing) { asRing = it }
        val noCategory = stringResource(R.string.ini_no_category)
        val liquidityView = state.selectedEvolutionSeries == EvolutionSeries.LIQUIDITY
        val spends = if (liquidityView) expenseWithInvesting(state.expenseByCategory, state.investedInPeriodMinor, categories)
            else state.expenseByCategory
        val slices = spends.map { spend ->
            val category = categories.find { it.id == spend.categoryId }
            DonutSlice(
                category?.name ?: noCategory,
                spend.amountMinor,
                category.colorOrDefault(),
                category?.resolvedIconKey(categories) ?: "other",
            )
        }
        val total = format(spends.fold(0L) { sum, item -> Math.addExact(sum, item.amountMinor) })
        val emptyText = stringResource(R.string.ini_no_data_period)
        if (asRing) {
            DonutChart(slices, total, format, stringResource(R.string.ini_chart_expense_distribution_desc), emptyText)
        } else {
            if (slices.isNotEmpty()) LabeledAmount(stringResource(R.string.ini_expenses), total, MaterialTheme.colorScheme.onSurface)
            TreemapChart(slices, format, stringResource(R.string.ini_chart_expense_squares_desc), emptyText)
        }
        if (state.investedInPeriodMinor != 0L) Text(
            stringResource(
                if (liquidityView) R.string.ini_invested_counted_as_expense else R.string.ini_invested_in_period,
                format(state.investedInPeriodMinor),
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (state.withdrawnInPeriodMinor != 0L) Text(
            stringResource(R.string.ini_withdrawn_in_period, format(state.withdrawnInPeriodMinor)),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun IncomeExpensesCard(state: HomeState, format: (Long) -> String) {
    SectionCard(title = stringResource(R.string.ini_chart_income_vs_expenses)) {
        GroupedBarChart(
            groups = state.monthlySeries.map { BarGroup(monthLabel(it.month), it.incomeMinor, it.expenseMinor) },
            incomeLabel = stringResource(R.string.ini_income),
            expenseLabel = stringResource(R.string.ini_expenses),
            formatValue = format,
            description = stringResource(R.string.ini_chart_income_vs_expenses_desc),
            emptyText = stringResource(R.string.ini_no_data_period),
        )
    }
}

@Composable
private fun LabeledAmount(
    label: String,
    amount: String,
    color: Color,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            label,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            amount,
            modifier = Modifier.weight(1f),
            color = color,
            style = MaterialTheme.typography.titleMedium,
            textAlign = androidx.compose.ui.text.style.TextAlign.End,
        )
    }
}

private fun Category?.colorOrDefault(): Color = this?.let { Color(it.colorArgb) } ?: NO_CATEGORY_COLOR

private fun signedAmount(amount: Long, currency: String, hidden: Boolean, hiddenAmount: String, sign: String): String {
    if (hidden) return hiddenAmount
    val displayedSign = if (amount >= 0L) sign else if (sign == "+") "−" else "+"
    return displayedSign + MoneyMath.format(amount, currency).removePrefix("-")
}

private fun decimal(value: BigDecimal): String = formatDecimal(value)

@Composable
private fun cardAmountStyle() = MaterialTheme.typography.titleLarge.copy(fontSize = 20.sp)

@Composable
private fun gainColor(gainMinor: Long): Color = if (gainMinor >= 0L) MoneyColors.positive else MoneyColors.negative

internal fun monthBarFraction(amount: Long, maximum: Long): Float =
    if (maximum <= 0L) 0f else BigDecimal.valueOf(amount).divide(BigDecimal.valueOf(maximum), 8, RoundingMode.HALF_UP)
        .coerceIn(BigDecimal.ZERO, BigDecimal.ONE).toFloat()
