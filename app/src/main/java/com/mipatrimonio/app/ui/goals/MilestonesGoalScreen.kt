package com.mipatrimonio.app.ui.goals

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mipatrimonio.app.R
import com.mipatrimonio.app.data.sync.GoalRules
import com.mipatrimonio.app.data.sync.Goals
import com.mipatrimonio.app.domain.model.Currencies
import com.mipatrimonio.app.domain.model.MoneyMath
import com.mipatrimonio.app.ui.common.appViewModel
import com.mipatrimonio.app.ui.components.SectionCard
import com.mipatrimonio.app.ui.components.WealthNote

@Composable
internal fun MilestonesGoalScreen(
    onDone: () -> Unit,
    viewModel: GoalsViewModel = appViewModel { c -> GoalsViewModel(c.sync.localInvestments.goals) },
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    GoalPage(state, onDone) { goals ->
        MilestonesGoalContent(goals.milestonesMinor, state) { amounts -> viewModel.save { saveMilestones(amounts) } }
    }
}

@Composable
internal fun MilestonesGoalContent(saved: List<Long>, state: GoalsState, onSave: (List<Long>?) -> Unit) {
    var texts by rememberSaveable { mutableStateOf(ArrayList(saved.map { MoneyMath.toInput(it, Currencies.EUR) })) }
    fun change(edit: MutableList<String>.() -> Unit) { texts = ArrayList(texts).apply(edit) }
    WealthNote(stringResource(R.string.goal_milestones_intro))
    SectionCard {
        texts.forEachIndexed { index, text ->
            val label = stringResource(R.string.goal_milestone, index + 1)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                GoalNumber(label, text, { change { this[index] = it } }, Modifier.weight(1f), suffix = Currencies.EUR)
                IconButton({ change { removeAt(index) } }) {
                    Icon(Icons.Filled.Close, stringResource(R.string.goal_remove_row, label))
                }
            }
        }
        if (texts.size < GoalRules.MAX_MILESTONES) TextButton({ change { add("") } }, Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.goal_milestone_add))
        }
    }
    GoalActions(
        state, canSave = readable(*texts.toTypedArray()), onSave = { onSave(texts.filter { it.isNotBlank() }.map(::euroCents)) },
        remove = R.string.goal_milestones_reset, onRemove = { onSave(null) }.takeIf { saved != Goals().milestonesMinor },
    )
}
