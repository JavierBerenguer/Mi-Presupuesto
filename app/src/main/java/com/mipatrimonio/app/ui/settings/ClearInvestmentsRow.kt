package com.mipatrimonio.app.ui.settings

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mipatrimonio.app.R
import com.mipatrimonio.app.data.sync.LocalInvestments
import com.mipatrimonio.app.ui.common.ConfirmDialog
import com.mipatrimonio.app.ui.common.appViewModel
import com.mipatrimonio.app.ui.components.SectionCard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal class ClearInvestmentsModel(
    private val investments: LocalInvestments, private val updateReminders: suspend () -> Unit,
) : ViewModel() {
    var effect by mutableStateOf<LocalInvestments.ClearEffect?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var message by mutableStateOf<Int?>(null)
        private set

    fun dismiss() { effect = null }

    fun review() = runAction { effect = investments.clearEffect() }

    fun confirm() {
        val expected = effect ?: return
        dismiss()
        runAction {
            investments.clear(expected)
            message = R.string.inv_cleared
            // Ya está borrado: si esto falla, los avisos se rehacen en la próxima revisión diaria.
            runCatching { updateReminders() }.onFailure { if (it is CancellationException) throw it }
        }
    }

    private fun runAction(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        message = null
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                message = R.string.inv_clear_error
            } finally {
                busy = false
            }
        }
    }
}

@Composable
internal fun ClearInvestmentsRow(
    onBackup: () -> Unit,
    model: ClearInvestmentsModel = appViewModel {
        ClearInvestmentsModel(it.sync.localInvestments, it.recurringReminderScheduler::scheduleAll)
    },
) {
    SectionCard(title = stringResource(R.string.inv_clear)) {
        Text(stringResource(R.string.inv_before))
        val modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
        TextButton(onClick = onBackup, enabled = !model.busy, modifier = modifier) {
            Text(stringResource(R.string.inv_backup))
        }
        TextButton(onClick = model::review, enabled = !model.busy, modifier = modifier) {
            Text(stringResource(R.string.inv_clear), color = MaterialTheme.colorScheme.error)
        }
        model.message?.let { Text(stringResource(it)) }
    }
    model.effect?.let { ClearInvestmentsDialog(it, model::confirm, model::dismiss) }
}

@Composable
internal fun ClearInvestmentsDialog(effect: LocalInvestments.ClearEffect, confirm: () -> Unit, dismiss: () -> Unit) {
    val linked = if (effect.linkedOperations > 0) stringResource(R.string.inv_linked, effect.linkedOperations) else ""
    val recurring = if (effect.recurringOrders > 0) stringResource(R.string.inv_recurring, effect.recurringOrders) else ""
    ConfirmDialog(
        title = stringResource(R.string.inv_clear),
        text = stringResource(R.string.inv_permanent, linked + recurring),
        confirmLabel = stringResource(R.string.inv_clear_confirm),
        onConfirm = confirm,
        onDismiss = dismiss,
    )
}
