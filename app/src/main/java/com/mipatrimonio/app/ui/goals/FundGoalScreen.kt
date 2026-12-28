package com.mipatrimonio.app.ui.goals

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mipatrimonio.app.R
import com.mipatrimonio.app.data.sync.FundGoal
import com.mipatrimonio.app.domain.model.Currencies
import com.mipatrimonio.app.domain.model.MoneyMath
import com.mipatrimonio.app.ui.common.AmountField
import com.mipatrimonio.app.ui.common.appViewModel
import com.mipatrimonio.app.ui.components.SectionCard
import com.mipatrimonio.app.ui.components.SegmentedControl
import com.mipatrimonio.app.ui.components.WealthNote
import com.mipatrimonio.app.ui.home.HomeViewModel
import com.mipatrimonio.app.ui.home.LiquidityCushion

@Composable
internal fun FundGoalScreen(
    onDone: () -> Unit,
    homeViewModel: HomeViewModel = appViewModel { c -> HomeViewModel(c.ledger, c.settings, c.sync) },
    viewModel: GoalsViewModel = appViewModel { c -> GoalsViewModel(c.sync.localInvestments.goals) },
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val home by homeViewModel.state.collectAsStateWithLifecycle()
    GoalPage(state, onDone) { goals ->
        FundGoalContent(goals.fund, state, home?.takeIf { it.baseCurrency == Currencies.EUR }?.liquidityCushion) { goal ->
            viewModel.save { saveFund(goal) }
        }
    }
}

@Composable
internal fun FundGoalContent(goal: FundGoal?, state: GoalsState, cushion: LiquidityCushion?, onSave: (FundGoal?) -> Unit) {
    val savedMonths = goal as? FundGoal.Months
    var byAmount by rememberSaveable { mutableStateOf(goal is FundGoal.Amount) }
    var months by rememberSaveable { mutableStateOf(savedMonths?.months?.toInput() ?: "6") }
    var expense by rememberSaveable { mutableStateOf(savedMonths?.let { MoneyMath.toInput(it.monthlyMinor, Currencies.EUR) }.orEmpty()) }
    var amount by rememberSaveable {
        mutableStateOf((goal as? FundGoal.Amount)?.let { MoneyMath.toInput(it.amountMinor, Currencies.EUR) }.orEmpty())
    }
    WealthNote(stringResource(R.string.goal_fund_intro))
    SectionCard {
        SegmentedControl(
            listOf(stringResource(R.string.goal_fund_by_months), stringResource(R.string.goal_fund_by_amount)),
            if (byAmount) 1 else 0, { byAmount = it == 1 },
        )
        val totalMinor = if (byAmount) {
            AmountField(stringResource(R.string.goal_fund_amount), amount, { amount = it }, suffix = Currencies.EUR)
            euroCents(amount)
        } else {
            AmountField(stringResource(R.string.goal_fund_months), months, { months = it })
            AmountField(stringResource(R.string.goal_fund_expense), expense, { expense = it }, suffix = Currencies.EUR)
            if (cushion != null) AverageExpense(cushion) { expense = MoneyMath.toInput(it, Currencies.EUR) }
            MoneyMath.toMinor(decimalOf(months) * MoneyMath.toDecimal(euroCents(expense), Currencies.EUR), Currencies.EUR)
        }
        if (totalMinor > 0) Text(
            stringResource(R.string.goal_fund_total, MoneyMath.format(totalMinor, Currencies.EUR)),
            style = MaterialTheme.typography.titleMedium,
        )
    }
    GoalActions(
        state,
        onSave = { onSave(if (byAmount) FundGoal.Amount(euroCents(amount)) else FundGoal.Months(decimalOf(months), euroCents(expense))) },
        remove = R.string.goal_fund_remove, onRemove = goal?.let { { onSave(null) } },
    )
}

/** Lo que ya sabe la app de sus gastos, para no calcularlo a mano. */
@Composable
private fun AverageExpense(cushion: LiquidityCushion, onUse: (Long) -> Unit) {
    val options = listOf(
        R.string.goal_fund_average_living to cushion.averageLivingExpenseMinor,
        R.string.goal_fund_average_total to cushion.averageTotalExpenseMinor,
    ).filter { it.second > 0 }.distinctBy { it.second }
    if (options.isEmpty()) return
    WealthNote(stringResource(R.string.goal_fund_average))
    options.forEach { (label, value) ->
        TextButton({ onUse(value) }) { Text(stringResource(label, MoneyMath.format(value, Currencies.EUR))) }
    }
}
