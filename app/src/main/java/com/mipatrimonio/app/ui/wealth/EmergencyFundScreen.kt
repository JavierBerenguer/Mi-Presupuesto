package com.mipatrimonio.app.ui.wealth

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mipatrimonio.app.R
import com.mipatrimonio.app.data.sync.EmergencyFund
import com.mipatrimonio.app.data.sync.EmergencyFundAccount
import com.mipatrimonio.app.data.sync.EmergencyFundMode
import com.mipatrimonio.app.data.sync.PortfolioSummary
import com.mipatrimonio.app.ui.common.appViewModel
import com.mipatrimonio.app.ui.common.formatDecimal
import com.mipatrimonio.app.ui.components.ProgressBar
import com.mipatrimonio.app.ui.components.SectionCard
import com.mipatrimonio.app.ui.components.MissingWealthBlock
import com.mipatrimonio.app.ui.components.WealthAmounts
import com.mipatrimonio.app.ui.components.WealthNote
import com.mipatrimonio.app.ui.components.WealthPage
import com.mipatrimonio.app.ui.components.WealthRow
import com.mipatrimonio.app.ui.components.WealthRows
import com.mipatrimonio.app.ui.components.WealthViewModel
import com.mipatrimonio.app.ui.components.amountColor
import com.mipatrimonio.app.ui.home.HomeViewModel
import com.mipatrimonio.app.ui.home.LiquidityCushion
import com.mipatrimonio.app.ui.home.monthsCovered
import java.math.BigDecimal
import java.math.RoundingMode

@Composable
internal fun EmergencyFundScreen(
    onConnect: () -> Unit,
    onEditGoal: () -> Unit,
    homeViewModel: HomeViewModel = appViewModel { c -> HomeViewModel(c.ledger, c.settings, c.sync) },
    viewModel: WealthViewModel = appViewModel { c -> WealthViewModel(c.sync, c.settings, c.prices) },
) {
    val home by homeViewModel.state.collectAsStateWithLifecycle()
    WealthPage(R.string.wealth_fund, viewModel, onConnect) { summary, amounts ->
        EmergencyFundContent(summary, amounts, home?.liquidityCushion, home?.baseCurrency ?: WEALTH_CURRENCY, onEditGoal)
    }
}

@Composable
internal fun EmergencyFundContent(
    summary: PortfolioSummary,
    amounts: WealthAmounts,
    cushion: LiquidityCushion?,
    baseCurrency: String,
    onEditGoal: () -> Unit = {},
) {
    val detail = summary.detail
    val fund = detail?.fund
    if (detail == null || fund == null) {
        MissingWealthBlock(amounts)
        if (amounts.canEditPortfolio) EditFundButton(R.string.goal_fund_set, onEditGoal)
    } else {
        FundHeadline(fund, cushion?.averageLivingExpenseMinor?.takeIf { baseCurrency == WEALTH_CURRENCY }, amounts, onEditGoal)
        FundAccounts(fund, detail.names, amounts)
        AverageExpense(fund, cushion, baseCurrency, amounts)
    }
}

@Composable
private fun FundHeadline(fund: EmergencyFund, averageExpenseMinor: Long?, amounts: WealthAmounts, onEditGoal: () -> Unit) {
    val goal = fund.goal
    val coverage = fundCoverage(fund, averageExpenseMinor)
    SectionCard {
        WealthNote(stringResource(if (coverage == null) R.string.wealth_fund_liquid else R.string.wealth_fund_coverage))
        Text(
            coverage?.let { monthsLabel(it) } ?: amounts.money(fund.liquidityMinor),
            style = MaterialTheme.typography.headlineLarge,
        )
        val progress = fundProgress(fund)
        if (goal != null && progress != null) {
            ProgressBar(progress.coerceIn(BigDecimal.ZERO, BigDecimal.ONE).toFloat())
            val objective = amounts.money(goal.amountMinor)
            val months = goal.months
            val objectiveLabel = if (goal.mode == EmergencyFundMode.MONTHS && months != null) {
                stringResource(R.string.wealth_fund_goal_months, monthsLabel(months), objective)
            } else {
                stringResource(R.string.wealth_fund_goal, objective)
            }
            val percentage = progress.movePointRight(2).setScale(0, RoundingMode.HALF_UP)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                WealthNote(objectiveLabel, Modifier.weight(1f))
                WealthNote(stringResource(R.string.wealth_percent, formatDecimal(percentage, 0)))
            }
            val surplus = Math.subtractExact(fund.liquidityMinor, goal.amountMinor)
            WealthRow(
                stringResource(if (surplus >= 0L) R.string.wealth_fund_surplus else R.string.wealth_fund_shortfall),
                amounts.money(kotlin.math.abs(surplus)),
                valueColor = amountColor(surplus, amounts.hidden),
            )
            if (!amounts.canEditPortfolio) WealthNote(stringResource(R.string.wealth_fund_edit_goal))
        } else if (!amounts.canEditPortfolio) {
            WealthNote(stringResource(R.string.wealth_fund_set_goal))
        }
        if (amounts.canEditPortfolio) EditFundButton(if (goal == null) R.string.goal_fund_set else R.string.goal_fund_edit, onEditGoal)
    }
}

@Composable
private fun EditFundButton(label: Int, onClick: () -> Unit) = TextButton(onClick) { Text(stringResource(label)) }

@Composable
private fun FundAccounts(fund: EmergencyFund, names: Map<String, String>, amounts: WealthAmounts) {
    SectionCard(title = stringResource(R.string.wealth_fund_where)) {
        if (fund.accounts.isEmpty()) {
            WealthNote(stringResource(R.string.wealth_fund_no_accounts))
        } else {
            val accounts = remember(fund.accounts) { fund.accounts.sortedByDescending(EmergencyFundAccount::valueMinor) }
            WealthRows {
                accounts.forEachIndexed { index, account ->
                    if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    WealthRow(
                        names[account.id] ?: account.id,
                        amounts.money(account.valueMinor),
                        note = stringResource(R.string.wealth_fund_available),
                    )
                }
            }
        }
        WealthNote(stringResource(if (amounts.canEditPortfolio) R.string.wealth_fund_edit_accounts_local else R.string.wealth_fund_edit_accounts))
    }
}

@Composable
private fun AverageExpense(fund: EmergencyFund, cushion: LiquidityCushion?, currency: String, amounts: WealthAmounts) {
    SectionCard(title = stringResource(R.string.wealth_expense)) {
        if (cushion == null) {
            WealthNote(stringResource(R.string.wealth_expense_none))
        } else {
            val matchingCurrency = currency == WEALTH_CURRENCY
            val living = cushion.averageLivingExpenseMinor
            val total = cushion.averageTotalExpenseMinor
            WealthRows {
                WealthRow(
                    stringResource(R.string.wealth_expense_living),
                    amounts.money(living, currency),
                    note = if (matchingCurrency) monthsCovered(fund.liquidityMinor, living)?.let { monthsLabel(it) } else null,
                )
                if (total != living) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    WealthRow(
                        stringResource(R.string.wealth_expense_investing),
                        amounts.money(total, currency),
                        note = if (matchingCurrency) monthsCovered(fund.liquidityMinor, total)?.let { monthsLabel(it) } else null,
                    )
                }
            }
        }
    }
}

@Composable
private fun monthsLabel(months: BigDecimal): String =
    stringResource(R.string.wealth_months, formatDecimal(months, 1))
