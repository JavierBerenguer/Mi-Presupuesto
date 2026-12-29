package com.mipatrimonio.app.ui.goals

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mipatrimonio.app.R
import com.mipatrimonio.app.data.sync.AllocationGoal
import com.mipatrimonio.app.data.sync.GoalRules
import com.mipatrimonio.app.domain.calc.motor.CandidatoReparto
import com.mipatrimonio.app.domain.calc.motor.TIPOS_REPARTO
import com.mipatrimonio.app.domain.model.MoneyMath
import com.mipatrimonio.app.ui.common.SwitchRow
import com.mipatrimonio.app.ui.common.appViewModel
import com.mipatrimonio.app.ui.components.Disclosure
import com.mipatrimonio.app.ui.components.SectionCard
import com.mipatrimonio.app.ui.components.SegmentedControl
import com.mipatrimonio.app.ui.components.WealthNote
import java.math.BigDecimal

@Composable
internal fun AllocationGoalScreen(
    onDone: () -> Unit,
    viewModel: GoalsViewModel = appViewModel { c ->
        GoalsViewModel(c.sync.localInvestments.goals, c.sync.localPortfolio::allocationCandidates)
    },
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    GoalPage(state, onDone) { goals ->
        AllocationGoalContent(goals.allocation, state) { goal -> viewModel.save { saveAllocation(goal) } }
    }
}

/** Los grupos que se pueden repartir, con lo que hay en cada uno; también los que tienen % y ya no tienen nada. */
internal fun allocationGroups(
    candidates: List<CandidatoReparto>, byProduct: Boolean, saved: Set<String>,
): List<Pair<String, List<CandidatoReparto>>> {
    val groups = candidates.sortedByDescending { it.valor }.groupBy { it.grupo(byProduct) }
    val all = groups + (saved - groups.keys).associateWith { emptyList() }
    return if (byProduct) all.toList() else all.toList().sortedBy { (name, _) -> TIPOS_REPARTO.indexOf(name) }
}

/** Solo lo que se aparta de la regla general: así, al cambiar los porcentajes, lo demás la sigue. */
internal fun allocationChoices(
    candidates: List<CandidatoReparto>, chosen: Map<String, Boolean>, byProduct: Boolean, withWeight: Set<String>, includeAll: Boolean,
): Map<String, Boolean> = candidates.mapNotNull { item ->
    chosen[item.id]?.takeIf { it != item.cuentaPorDefecto(byProduct, withWeight, includeAll) }?.let { item.id to it }
}.toMap()

@Composable
internal fun AllocationGoalContent(goal: AllocationGoal?, state: GoalsState, onSave: (AllocationGoal?) -> Unit) {
    val start = remember(goal) { goal ?: AllocationGoal() }
    var byProduct by rememberSaveable { mutableStateOf(start.byProduct) }
    // Los porcentajes de cada modo por separado: cambiar de uno a otro no los mezcla ni los pierde.
    fun saved(mode: Boolean) = HashMap(if (mode == start.byProduct) start.weights.mapValues { MoneyMath.toInput(it.value) } else emptyMap())
    var typedByClass by rememberSaveable { mutableStateOf(saved(false)) }
    var typedByProduct by rememberSaveable { mutableStateOf(saved(true)) }
    val typed = if (byProduct) typedByProduct else typedByClass
    var chosen by rememberSaveable { mutableStateOf(HashMap(start.counts)) }
    var watch by rememberSaveable { mutableStateOf(MoneyMath.toInput(start.watch)) }
    var rebalance by rememberSaveable { mutableStateOf(MoneyMath.toInput(start.rebalance)) }
    var includeAll by rememberSaveable { mutableStateOf(start.includeAll) }

    // Se puede querer un tipo de activo que todavía no se tiene.
    var allClasses by rememberSaveable { mutableStateOf(false) }
    val groups = remember(state.candidates, byProduct, allClasses, start) {
        val saved = start.weights.keys.takeIf { byProduct == start.byProduct }.orEmpty()
        allocationGroups(state.candidates, byProduct, if (allClasses && !byProduct) saved + TIPOS_REPARTO else saved)
    }
    fun type(group: String, text: String) {
        val changed = HashMap(typed).apply { put(group, text) }
        if (byProduct) typedByProduct = changed else typedByClass = changed
    }
    val weights = groups.associate { (name, _) -> name to decimalOf(typed[name].orEmpty()) }
    val withWeight = weights.filterValues { it.signum() > 0 }.keys

    WealthNote(stringResource(R.string.goal_alloc_intro))
    SegmentedControl(
        listOf(stringResource(R.string.goal_alloc_by_class), stringResource(R.string.goal_alloc_by_product)),
        if (byProduct) 1 else 0, { byProduct = it == 1 },
    )
    if (groups.isEmpty()) WealthNote(stringResource(R.string.goal_alloc_empty))
    for ((name, items) in groups) SectionCard {
        GoalNumber(name, typed[name].orEmpty(), { type(name, it) }, suffix = "%")
        for (item in items) SwitchRow(
            if (byProduct) stringResource(R.string.goal_alloc_counts) else item.nombre,
            chosen[item.id] ?: item.cuentaPorDefecto(byProduct, withWeight, includeAll),
        ) { chosen = HashMap(chosen).apply { put(item.id, it) } }
    }
    if (!byProduct && !allClasses && TIPOS_REPARTO.any { type -> groups.none { it.first == type } }) {
        TextButton({ allClasses = true }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.goal_alloc_more)) }
    }
    val sum = weights.values.fold(BigDecimal.ZERO, BigDecimal::add)
    Text(stringResource(R.string.goal_alloc_sum, MoneyMath.formatQuantity(sum)), style = MaterialTheme.typography.titleMedium)
    WealthNote(stringResource(R.string.goal_alloc_sum_note))
    SectionCard { Disclosure(stringResource(R.string.goal_alloc_margins)) {
        GoalNumber(stringResource(R.string.goal_alloc_watch), watch, { watch = it })
        GoalNumber(stringResource(R.string.goal_alloc_rebalance), rebalance, { rebalance = it })
        SwitchRow(stringResource(R.string.goal_alloc_all), includeAll, stringResource(R.string.goal_alloc_all_note)) { includeAll = it }
    } }
    GoalActions(
        state,
        canSave = GoalRules.sumsHundred(sum) && readable(watch, rebalance, *groups.map { typed[it.first].orEmpty() }.toTypedArray()),
        onSave = {
            onSave(AllocationGoal(
                byProduct, weights.filterValues { it.signum() != 0 }, decimalOf(watch), decimalOf(rebalance), includeAll,
                allocationChoices(state.candidates, chosen, byProduct, withWeight, includeAll),
            ))
        },
        remove = R.string.goal_alloc_remove, onRemove = goal?.let { { onSave(null) } },
    )
}
