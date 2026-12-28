package com.mipatrimonio.app.ui.goals

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mipatrimonio.app.R
import com.mipatrimonio.app.data.sync.Goals
import com.mipatrimonio.app.domain.model.Currencies
import com.mipatrimonio.app.domain.model.MoneyMath
import com.mipatrimonio.app.ui.common.ConfirmDialog
import com.mipatrimonio.app.ui.common.LoadingBox
import com.mipatrimonio.app.ui.components.WealthNote
import java.math.BigDecimal

/** El armazón de los editores de objetivos: cargar, avisar del fallo y volver al guardar. */
@Composable
internal fun GoalPage(state: GoalsState, onDone: () -> Unit, content: @Composable (Goals) -> Unit) {
    LaunchedEffect(state.saved) { if (state.saved) onDone() }
    if (state.goals == null && !state.loadFailed) { LoadingBox(); return }
    Column(
        Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (state.goals == null) GoalError(stringResource(R.string.goal_load_failed)) else content(state.goals)
    }
}

@Composable
private fun GoalError(message: String) {
    Text(message, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
}

/** Guardar y, si ya había un objetivo, quitarlo tras preguntar. */
@Composable
internal fun GoalActions(state: GoalsState, onSave: () -> Unit, @StringRes remove: Int, onRemove: (() -> Unit)?) {
    var asking by rememberSaveable { mutableStateOf(false) }
    state.error?.let { GoalError(it.ifEmpty { stringResource(R.string.goal_save_failed) }) }
    Button(onSave, Modifier.fillMaxWidth(), enabled = !state.saving) { Text(stringResource(R.string.common_save)) }
    if (onRemove == null) return
    TextButton({ asking = true }, Modifier.fillMaxWidth(), enabled = !state.saving) { Text(stringResource(remove)) }
    if (asking) ConfirmDialog(
        stringResource(remove), stringResource(R.string.goal_remove_text),
        onConfirm = { asking = false; onRemove() }, onDismiss = { asking = false },
        confirmLabel = stringResource(R.string.goal_remove_confirm),
    )
}

@Composable
internal fun GoalSwitch(label: String, checked: Boolean, note: String? = null, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, role = Role.Switch, onValueChange = onChange),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label)
            note?.let { WealthNote(it) }
        }
        Switch(checked, onCheckedChange = null)
    }
}

internal fun decimalOf(text: String): BigDecimal = MoneyMath.parse(text) ?: BigDecimal.ZERO

/** Lo ilegible o imposible cuenta como cero: las reglas ya explican qué falta. */
internal fun euroCents(text: String): Long =
    runCatching { MoneyMath.toMinor(decimalOf(text), Currencies.EUR) }.getOrDefault(0L)

internal fun BigDecimal.toInput(): String = stripTrailingZeros().toPlainString()
