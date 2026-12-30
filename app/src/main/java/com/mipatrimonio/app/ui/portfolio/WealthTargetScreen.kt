package com.mipatrimonio.app.ui.portfolio

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mipatrimonio.app.R
import com.mipatrimonio.app.data.sync.WealthTarget
import com.mipatrimonio.app.domain.model.Currencies
import com.mipatrimonio.app.domain.model.MoneyMath
import com.mipatrimonio.app.ui.common.FormError
import com.mipatrimonio.app.ui.common.SwitchRow
import com.mipatrimonio.app.ui.common.appViewModel
import com.mipatrimonio.app.ui.components.SectionCard
import com.mipatrimonio.app.ui.goals.GoalNumber
import com.mipatrimonio.app.ui.goals.GoalPage
import com.mipatrimonio.app.ui.goals.GoalsState
import com.mipatrimonio.app.ui.goals.GoalsViewModel
import com.mipatrimonio.app.ui.goals.euroCents
import com.mipatrimonio.app.ui.goals.readable

@Composable
internal fun WealthTargetScreen(
    onDone: () -> Unit,
    viewModel: GoalsViewModel = appViewModel { c -> GoalsViewModel(c.sync.portfolioEditor.goals) },
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    GoalPage(state, onDone) { goals ->
        WealthTargetContent(goals.target?.takeIf { it.active }, state) { goal ->
            viewModel.save { saveTarget(goal) }
        }
    }
}

@Composable
internal fun WealthTargetContent(target: WealthTarget?, state: GoalsState, onSave: (WealthTarget) -> Unit) {
    var active by rememberSaveable { mutableStateOf(target != null) }
    var amount by rememberSaveable {
        mutableStateOf(target?.amountMinor?.let { MoneyMath.toInput(it, Currencies.EUR) }.orEmpty())
    }
    var name by rememberSaveable { mutableStateOf(target?.label.orEmpty()) }
    SectionCard {
        SwitchRow(stringResource(R.string.wealth_target_switch), active, stringResource(R.string.wealth_target_hint)) {
            active = it
        }
        if (active) {
            GoalNumber(stringResource(R.string.wealth_target_amount), amount, { amount = it }, suffix = Currencies.EUR)
            OutlinedTextField(
                name, { name = it.take(60) }, Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.wealth_target_label)) }, singleLine = true,
            )
        }
    }
    val invalid = active && !readable(amount)
    if (invalid) FormError(stringResource(R.string.wealth_target_invalid, amount))
    else state.error?.let { FormError(it.ifEmpty { stringResource(R.string.goal_save_failed) }) }
    Button(
        onClick = {
            val cents = amount.takeIf { it.isNotBlank() }?.let(::euroCents)?.takeIf { active || it > 0 }
            onSave(WealthTarget(active, cents, name))
        },
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        enabled = !invalid && !state.saving && !state.saved,
    ) { Text(stringResource(R.string.common_save)) }
}
