package com.mipatrimonio.app.ui.sync

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mipatrimonio.app.R
import com.mipatrimonio.app.data.sync.LedgerPhase
import com.mipatrimonio.app.data.sync.LocalPortfolioOffer
import com.mipatrimonio.app.ui.common.ConfirmDialog
import com.mipatrimonio.app.ui.common.appViewModel
import com.mipatrimonio.app.data.sync.DevicePrompt
import com.mipatrimonio.app.data.sync.DeviceStep
import kotlinx.coroutines.delay
import java.text.DateFormat
import java.util.Date

@Composable
fun SyncScreen(viewModel: SyncViewModel = appViewModel { c -> SyncViewModel(c.sync, c.settings) }) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var url by remember(state.projectUrl) { mutableStateOf(state.projectUrl) }
    var key by remember(state.publishableKey) { mutableStateOf(state.publishableKey) }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirmSignOut by remember { mutableStateOf(false) }
    if (state.loading) { Box(Modifier.fillMaxSize(), contentAlignment = androidx.compose.ui.Alignment.Center) { CircularProgressIndicator() }; return }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!state.connected) {
            OutlinedTextField(url, { url = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.sync_project_url)) }, singleLine = true)
            OutlinedTextField(key, { key = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.sync_publishable_key)) }, singleLine = true, visualTransformation = PasswordVisualTransformation(), keyboardOptions = passwordKeyboard)
            OutlinedTextField(email, { email = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.sync_email)) }, singleLine = true)
            OutlinedTextField(password, { password = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.sync_password)) }, singleLine = true, visualTransformation = PasswordVisualTransformation(), keyboardOptions = passwordKeyboard)
            Button(
                onClick = {
                    viewModel.signIn(url, key, email, password)
                    password = ""
                },
                enabled = !state.busy && url.isNotBlank() && key.isNotBlank() && email.isNotBlank() && password.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(R.string.sync_sign_in)) }
            if (state.otherAccount) {
                OutlinedButton(onClick = { confirmSignOut = true }, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.sync_sign_out))
                }
            }
        } else {
            Text(stringResource(R.string.sync_connected_as, state.email ?: email), style = MaterialTheme.typography.titleMedium)
            val prompt = state.prompt
            if (prompt != null) {
                DeviceAuthorization(prompt, state.busy, state.errorResource == null, viewModel)
            } else {
                Text(state.lastSyncAt?.let { stringResource(R.string.sync_last_sync, DateFormat.getDateTimeInstance().format(Date(it))) } ?: stringResource(R.string.sync_never_synced))
                state.profiles.firstOrNull { it.id == state.selectedProfileId }?.let { profile ->
                    Text(stringResource(R.string.sync_profile_principal, profile.nombre), style = MaterialTheme.typography.bodyMedium)
                }
                Button(onClick = viewModel::synchronize, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.sync_now)) }
                state.localPortfolio?.let { LocalPortfolioCard(it, viewModel::uploadLocalPortfolio) }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text(stringResource(R.string.sync_ledger_switch), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    Switch(checked = state.ledgerEnabled, onCheckedChange = viewModel::setLedgerEnabled, enabled = !state.busy)
                }
                Text(stringResource(R.string.sync_ledger_warning), style = MaterialTheme.typography.bodySmall)
                if (state.ledgerEnabled) {
                    val ledger = state.ledger
                    if (ledger.phase == LedgerPhase.RECEIVING) Text(stringResource(R.string.sync_ledger_receiving, ledger.table ?: ""))
                    else if (ledger.phase == LedgerPhase.SENDING) Text(stringResource(R.string.sync_ledger_progress, ledger.table ?: "", ledger.sent))
                    if (ledger.waiting > 0) Text(stringResource(R.string.sync_ledger_waiting, ledger.waiting))
                    if (ledger.errors > 0) Text(
                        stringResource(R.string.sync_ledger_errors, ledger.errors, ledger.lastError.orEmpty()),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
            OutlinedButton(onClick = { confirmSignOut = true }, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.sync_sign_out)) }
            if (state.pending.isNotEmpty()) {
                Text(stringResource(R.string.sync_pending_count, state.pending.size))
                if (state.pending.any { isMissingWithholdingColumnError(it.ultimoError) }) {
                    Text(
                        stringResource(R.string.sync_missing_withholding_column),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                state.pending.filter { it.ultimoError != null }.forEach { Text(it.ultimoError.orEmpty(), color = MaterialTheme.colorScheme.error) }
            }
        }
        if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
    (state.errorResource?.let { stringResource(it) } ?: state.error)?.let { error ->
        AlertDialog(
            onDismissRequest = viewModel::clearError,
            title = { Text(stringResource(R.string.common_operation_error_title)) },
            text = { Text(error) },
            confirmButton = { TextButton(onClick = viewModel::clearError) { Text(stringResource(R.string.common_accept)) } },
        )
    }
    if (confirmSignOut) AlertDialog(
        onDismissRequest = { confirmSignOut = false },
        title = { Text(stringResource(R.string.sync_sign_out_confirm_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.sync_sign_out_confirm_body))
                if (state.encrypted) Text(stringResource(R.string.cloud_sign_out))
            }
        },
        confirmButton = {
            TextButton(onClick = { confirmSignOut = false; viewModel.signOut() }) {
                Text(stringResource(R.string.sync_sign_out))
            }
        },
        dismissButton = {
            TextButton(onClick = { confirmSignOut = false }) { Text(stringResource(R.string.common_cancel)) }
        },
    )
}

@Composable
private fun LocalPortfolioCard(portfolio: LocalPortfolioOffer, onUpload: () -> Unit) {
    val message = if (portfolio.canUpload) R.plurals.sync_local_available else R.plurals.sync_local_saved
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (portfolio.partial) Text(stringResource(R.string.sync_local_partial))
            else Text(pluralStringResource(message, portfolio.count, portfolio.count))
            if (portfolio.collisions > 0) {
                Text(pluralStringResource(R.plurals.sync_local_collisions, portfolio.collisions, portfolio.collisions))
            }
            if (portfolio.canUpload) {
                var confirm by remember(portfolio.count) { mutableStateOf(false) }
                val action = stringResource(R.string.sync_upload)
                OutlinedButton(onClick = { confirm = true }, modifier = Modifier.fillMaxWidth()) {
                    Text(action)
                }
                if (confirm) ConfirmDialog(
                    title = stringResource(R.string.sync_upload_title),
                    text = stringResource(R.string.sync_upload_body),
                    confirmLabel = action,
                    onConfirm = { confirm = false; onUpload() },
                    onDismiss = { confirm = false },
                )
            }
        }
    }
}

internal fun isMissingWithholdingColumnError(error: String?): Boolean {
    val normalized = error?.lowercase().orEmpty()
    return "retencion" in normalized && (
        "column" in normalized || "columna" in normalized || "schema cache" in normalized
    )
}

/** Con este tipo, el teclado no guarda ni sugiere lo que se escribe. */
private val passwordKeyboard = KeyboardOptions(keyboardType = KeyboardType.Password)

@Composable
private fun DeviceAuthorization(prompt: DevicePrompt, busy: Boolean, poll: Boolean, viewModel: SyncViewModel) {
    val full = Modifier.fillMaxWidth()
    when (prompt.step) {
        DeviceStep.WAIT -> {
            var seconds by remember(prompt.until) { mutableLongStateOf(0L) }
            LaunchedEffect(prompt.until, poll) {
                if (!poll) return@LaunchedEffect
                var ticks = 0
                while (true) {
                    seconds = ((prompt.until - System.currentTimeMillis() + 999) / 1000).coerceAtLeast(0)
                    if (seconds == 0L || ++ticks % 5 == 0) viewModel.refreshDevice()
                    delay(if (seconds == 0L) 5000L else 1000L)
                }
            }
            Text(stringResource(R.string.cloud_request), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.cloud_wait))
            Text(prompt.code.chunked(4).joinToString(" "), style = MaterialTheme.typography.headlineSmall)
            Text(stringResource(R.string.cloud_time, seconds / 60, seconds % 60))
        }
        DeviceStep.PASSWORD -> {
            var password by remember { mutableStateOf("") }
            Text(stringResource(R.string.cloud_authorized))
            OutlinedTextField(password, { password = it }, full, singleLine = true,
                label = { Text(stringResource(R.string.cloud_password)) },
                visualTransformation = PasswordVisualTransformation(), keyboardOptions = passwordKeyboard, enabled = !busy,
                colors = OutlinedTextFieldDefaults.colors(unfocusedBorderColor = MaterialTheme.colorScheme.onSurfaceVariant))
            Button(onClick = { viewModel.unlock(password); password = "" },
                enabled = !busy && password.isNotEmpty(), modifier = full) {
                Text(stringResource(R.string.cloud_unlock))
            }
        }
        DeviceStep.LOST -> Text(stringResource(R.string.cloud_lost))
        DeviceStep.MISSING -> {
            var confirm by remember { mutableStateOf(false) }
            Text(stringResource(R.string.cloud_missing))
            OutlinedButton(onClick = viewModel::refreshDevice, enabled = !busy, modifier = full) {
                Text(stringResource(R.string.cloud_check))
            }
            TextButton(onClick = { confirm = true }, enabled = !busy, modifier = full) {
                Text(stringResource(R.string.cloud_removed_action))
            }
            if (confirm) AlertDialog(
                onDismissRequest = { confirm = false },
                title = { Text(stringResource(R.string.cloud_removed_title)) },
                text = { Text(stringResource(R.string.cloud_removed_body)) },
                confirmButton = {
                    TextButton(onClick = { confirm = false; viewModel.acceptCloudRemoval() }) {
                        Text(stringResource(R.string.cloud_removed_confirm))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.common_cancel)) }
                },
            )
        }
        else -> {
            Text(stringResource(when (prompt.step) {
                DeviceStep.REJECTED -> R.string.cloud_rejected
                DeviceStep.EXPIRED -> R.string.cloud_expired
                DeviceStep.REVOKED -> R.string.cloud_revoked
                else -> R.string.cloud_request
            }))
            Button(onClick = viewModel::requestDevice, enabled = !busy, modifier = full) {
                Text(stringResource(R.string.cloud_request_action))
            }
        }
    }
}
