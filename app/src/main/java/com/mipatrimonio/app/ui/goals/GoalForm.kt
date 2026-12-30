package com.mipatrimonio.app.ui.goals

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mipatrimonio.app.R
import com.mipatrimonio.app.data.sync.Goals
import com.mipatrimonio.app.domain.model.Currencies
import com.mipatrimonio.app.domain.model.MoneyMath
import com.mipatrimonio.app.ui.common.AmountField
import com.mipatrimonio.app.ui.common.ConfirmDialog
import com.mipatrimonio.app.ui.common.FormError
import com.mipatrimonio.app.ui.common.LoadingBox
import com.mipatrimonio.app.ui.common.unreadableNumber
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
        if (state.goals == null) FormError(stringResource(R.string.goal_load_failed)) else content(state.goals)
    }
}

/** Guardar y, si ya había un objetivo, quitarlo tras preguntar. */
@Composable
internal fun GoalActions(
    state: GoalsState, canSave: Boolean, onSave: () -> Unit,
    @StringRes remove: Int? = null, onRemove: (() -> Unit)? = null,
) {
    var asking by rememberSaveable { mutableStateOf(false) }
    state.error?.let { FormError(it.ifEmpty { stringResource(R.string.goal_save_failed) }) }
    Button(onSave, Modifier.fillMaxWidth(), enabled = canSave && !state.saving) { Text(stringResource(R.string.common_save)) }
    if (remove == null || onRemove == null) return
    TextButton({ asking = true }, Modifier.fillMaxWidth(), enabled = !state.saving) { Text(stringResource(remove)) }
    if (asking) ConfirmDialog(
        stringResource(remove), stringResource(R.string.goal_remove_text),
        onConfirm = { asking = false; onRemove() }, onDismiss = { asking = false },
        confirmLabel = stringResource(R.string.goal_remove_confirm),
    )
}

/** Un número del formulario; lo ilegible se marca y [readable] impide guardarlo. */
@Composable
internal fun GoalNumber(label: String, text: String, onChange: (String) -> Unit, modifier: Modifier = Modifier, suffix: String? = null) =
    AmountField(label, text, onChange, modifier, suffix = suffix, isError = unreadableNumber(text))

internal fun readable(vararg texts: String) = texts.none(::unreadableNumber)

internal fun decimalOf(text: String): BigDecimal = MoneyMath.parse(text) ?: BigDecimal.ZERO

/** Un importe que no cabe cuenta como cero: las reglas ya explican qué falta. */
internal fun euroCents(text: String): Long =
    runCatching { MoneyMath.toMinor(decimalOf(text), Currencies.EUR) }.getOrDefault(0L)
