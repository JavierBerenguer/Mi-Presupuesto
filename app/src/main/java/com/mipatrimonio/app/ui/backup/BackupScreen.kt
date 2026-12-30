package com.mipatrimonio.app.ui.backup

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mipatrimonio.app.R
import com.mipatrimonio.app.data.backup.BackupSummary
import com.mipatrimonio.app.ui.common.PortfolioEditable
import com.mipatrimonio.app.ui.common.appViewModel
import com.mipatrimonio.app.ui.components.SectionCard
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
fun BackupScreen(
    viewModel: BackupViewModel = appViewModel { c ->
        BackupViewModel(c.backup, c.backupFiles, c.csvExport, c.csvExportFiles, c.cloudBackup,
            createExcel = c.investmentExcelExport::create)
    },
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val cloudState by viewModel.cloudState.collectAsStateWithLifecycle()
    var createPassword by remember { mutableStateOf("") }
    var createConfirmation by remember { mutableStateOf("") }
    var restorePassword by remember { mutableStateOf("") }
    var cloudCreatePassword by remember { mutableStateOf("") }
    var cloudCreateConfirmation by remember { mutableStateOf("") }
    var cloudRestorePassword by remember { mutableStateOf("") }
    val createLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        if (uri == null) viewModel.cancelPendingCreate()
        else viewModel.writeAndVerify(uri, createPassword)
        createPassword = ""
        createConfirmation = ""
    }
    val restoreLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(viewModel::chooseRestore)
    }
    val onExportResult: (Uri?) -> Unit = { uri ->
        if (uri == null) viewModel.cancelExport() else viewModel.writeExport(uri)
    }
    val csvLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip"),
        onResult = onExportResult,
    )
    val excelLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
        onResult = onExportResult,
    )
    LaunchedEffect(state.pendingCreate) {
        if (state.pendingCreate) {
            viewModel.createPickerOpened()
            createLauncher.launch(BackupViewModel.suggestedFileName())
        }
    }
    LaunchedEffect(state.pendingExport) {
        state.pendingExport?.let { format ->
            viewModel.exportPickerOpened()
            when (format) {
                BackupExportFormat.CSV -> csvLauncher.launch(BackupViewModel.suggestedCsvFileName())
                BackupExportFormat.EXCEL -> excelLauncher.launch(BackupViewModel.suggestedExcelFileName())
            }
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(stringResource(R.string.backup_intro), style = MaterialTheme.typography.bodyLarge)
        SectionCard {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.FileUpload, contentDescription = null)
                    Text(stringResource(R.string.backup_create_title), style = MaterialTheme.typography.titleLarge)
                }
                Text(stringResource(R.string.backup_create_description))
                Button(onClick = viewModel::openCreatePassword, enabled = !state.busy) {
                    Text(stringResource(R.string.backup_create_action))
                }
                if (state.operation == BackupOperation.CREATING) OperationProgress(R.string.backup_creating)
                if (cloudState.encrypted && cloudState.availability != CloudBackupAvailability.LOCKED) {
                    Text(stringResource(R.string.backup_cloud_encrypted))
                }
                OutlinedButton(
                    onClick = viewModel::requestCloudUpload,
                    enabled = !state.busy && cloudState.canUpload,
                ) {
                    Text(stringResource(R.string.backup_cloud_send_action))
                }
                if (cloudState.operation == CloudBackupOperation.UPLOADING) {
                    OperationProgress(R.string.backup_cloud_sending)
                }
                Text(cloudStatusText(cloudState))
                if (cloudState.operation == CloudBackupOperation.CHECKING) {
                    CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally))
                }
                if (cloudState.canRetry) TextButton(onClick = viewModel::refreshCloudStatus) {
                    Text(stringResource(R.string.backup_cloud_retry))
                }
            }
        }
        SectionCard {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.FileDownload, contentDescription = null)
                    Text(stringResource(R.string.backup_restore_title), style = MaterialTheme.typography.titleLarge)
                }
                Text(stringResource(R.string.backup_restore_description))
                OutlinedButton(
                    onClick = { restoreLauncher.launch(arrayOf("application/octet-stream", "*/*")) },
                    enabled = !state.busy,
                ) { Text(stringResource(R.string.backup_restore_action)) }
                if (state.operation == BackupOperation.RESTORING) OperationProgress(R.string.backup_restoring)
                OutlinedButton(
                    onClick = viewModel::requestCloudRestore,
                    enabled = !state.busy && cloudState.canRestore,
                ) { Text(stringResource(R.string.backup_cloud_restore_action)) }
                if (cloudState.operation == CloudBackupOperation.DOWNLOADING) {
                    OperationProgress(R.string.backup_cloud_downloading)
                }
            }
        }
        ExportCard(
            state, BackupExportFormat.CSV, R.string.backup_csv_title, R.string.backup_csv_description,
            R.string.backup_csv_action, R.string.backup_csv_exporting, viewModel::openExportWarning,
        )
        if (PortfolioEditable.current) {
            ExportCard(
                state, BackupExportFormat.EXCEL, R.string.backup_excel_title, R.string.backup_excel_description,
                R.string.backup_excel_action, R.string.backup_excel_exporting, viewModel::openExportWarning,
            )
        }
    }

    state.exportWarning?.let { format ->
        val warning = when (format) {
            BackupExportFormat.CSV -> R.string.backup_csv_warning
            BackupExportFormat.EXCEL -> R.string.backup_excel_warning
        }
        AlertDialog(
            onDismissRequest = viewModel::dismissExportWarning,
            title = { Text(stringResource(R.string.backup_csv_warning_title)) },
            text = { Text(stringResource(warning)) },
            confirmButton = {
                TextButton(onClick = viewModel::prepareExport) { Text(stringResource(R.string.backup_csv_continue)) }
            },
            dismissButton = {
                TextButton(onClick = viewModel::dismissExportWarning) { Text(stringResource(R.string.common_cancel)) }
            },
        )
    }

    if (state.showCreatePassword) PasswordDialog(
        title = stringResource(R.string.backup_password_create_title),
        explanation = stringResource(R.string.backup_password_explanation),
        password = createPassword,
        onPasswordChange = { createPassword = it },
        confirmation = createConfirmation,
        onConfirmationChange = { createConfirmation = it },
        error = state.passwordError,
        onDismiss = {
            createPassword = ""
            createConfirmation = ""
            viewModel.dismissDialog()
        },
        onConfirm = { viewModel.prepareCreate(createPassword, createConfirmation) },
    )
    if (cloudState.showReplacementConfirmation) AlertDialog(
        onDismissRequest = viewModel::dismissCloudDialog,
        title = { Text(stringResource(R.string.backup_cloud_replace_title)) },
        text = {
            Text(
                cloudState.uploadedAt?.let {
                    stringResource(R.string.backup_cloud_replace_message, formatUploadedAt(it))
                } ?: stringResource(R.string.backup_cloud_replace_message_unknown_date),
            )
        },
        confirmButton = {
            TextButton(onClick = viewModel::confirmCloudReplacement) {
                Text(stringResource(R.string.backup_cloud_replace_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = viewModel::dismissCloudDialog) { Text(stringResource(R.string.common_cancel)) }
        },
    )
    if (cloudState.showCreatePassword) PasswordDialog(
        title = stringResource(R.string.backup_password_create_title),
        explanation = stringResource(R.string.backup_cloud_password_explanation),
        password = cloudCreatePassword,
        onPasswordChange = { cloudCreatePassword = it },
        confirmation = cloudCreateConfirmation,
        onConfirmationChange = { cloudCreateConfirmation = it },
        error = cloudState.passwordError,
        onDismiss = {
            cloudCreatePassword = ""
            cloudCreateConfirmation = ""
            viewModel.dismissCloudDialog()
        },
        onConfirm = {
            viewModel.prepareCloudUpload(cloudCreatePassword, cloudCreateConfirmation)
            cloudCreatePassword = ""
            cloudCreateConfirmation = ""
        },
    )
    if (cloudState.showRestorePassword) PasswordDialog(
        title = stringResource(R.string.backup_password_restore_title),
        explanation = stringResource(R.string.backup_password_restore_explanation),
        password = cloudRestorePassword,
        onPasswordChange = { cloudRestorePassword = it },
        error = cloudState.passwordError,
        onDismiss = {
            cloudRestorePassword = ""
            viewModel.dismissCloudDialog()
        },
        onConfirm = {
            viewModel.inspectCloudRestore(cloudRestorePassword)
            cloudRestorePassword = ""
        },
    )
    if (state.restoreUri != null) PasswordDialog(
        title = stringResource(R.string.backup_password_restore_title),
        explanation = stringResource(R.string.backup_password_restore_explanation),
        password = restorePassword,
        onPasswordChange = { restorePassword = it },
        error = state.passwordError,
        onDismiss = {
            restorePassword = ""
            viewModel.dismissDialog()
        },
        onConfirm = {
            viewModel.inspectRestore(restorePassword)
            restorePassword = ""
        },
    )
    state.restorePreview?.takeIf { state.showRestoreConfirmation }?.let { preview ->
        RestoreConfirmationDialog(
            summary = preview,
            onDismiss = viewModel::dismissDialog,
            onConfirm = viewModel::confirmRestore,
        )
    }
    state.notice?.let { notice ->
        AlertDialog(
            onDismissRequest = viewModel::clearMessage,
            title = {
                Text(stringResource(if (notice == BackupNotice.NO_INVESTMENTS) {
                    R.string.backup_excel_title
                } else R.string.backup_success_title))
            },
            text = {
                Text(
                    when (notice) {
                        BackupNotice.CREATED -> stringResource(R.string.backup_created_success, state.createdRecordCount)
                        BackupNotice.RESTORED -> stringResource(R.string.backup_restored_success)
                        BackupNotice.CSV_EXPORTED -> csvExportSummary(state.csvRowCounts)
                        BackupNotice.EXCEL_EXPORTED -> stringResource(R.string.backup_excel_success)
                        BackupNotice.NO_INVESTMENTS -> stringResource(R.string.backup_excel_empty)
                    },
                )
            },
            confirmButton = {
                TextButton(onClick = viewModel::clearMessage) { Text(stringResource(R.string.common_accept)) }
            },
        )
    }
    state.error?.let { error ->
        AlertDialog(
            onDismissRequest = viewModel::clearMessage,
            title = { Text(stringResource(R.string.common_operation_error_title)) },
            text = { Text(error.ifBlank { stringResource(R.string.backup_generic_error) }) },
            confirmButton = {
                TextButton(onClick = viewModel::clearMessage) { Text(stringResource(R.string.common_accept)) }
            },
        )
    }
    cloudState.message?.let { message ->
        AlertDialog(
            onDismissRequest = viewModel::clearCloudMessage,
            title = {
                Text(stringResource(
                    if (message == CloudBackupMessage.SENT_UNVERIFIED) R.string.backup_cloud_unverified_title
                    else R.string.common_operation_error_title,
                ))
            },
            text = {
                Text(
                    cloudState.storageErrorCode?.takeIf { message == CloudBackupMessage.STORAGE_ERROR }
                        ?.let { stringResource(R.string.backup_cloud_storage_error_code, it) }
                        ?: stringResource(message.stringResource()),
                )
            },
            confirmButton = {
                TextButton(onClick = viewModel::clearCloudMessage) { Text(stringResource(R.string.common_accept)) }
            },
        )
    }
    cloudState.sentRecordCount?.let { count ->
        AlertDialog(
            onDismissRequest = viewModel::clearCloudMessage,
            title = { Text(stringResource(R.string.backup_success_title)) },
            text = { Text(stringResource(R.string.backup_cloud_sent_success, count)) },
            confirmButton = {
                TextButton(onClick = viewModel::clearCloudMessage) { Text(stringResource(R.string.common_accept)) }
            },
        )
    }
}

@Composable
private fun ExportCard(
    state: BackupUiState,
    format: BackupExportFormat,
    title: Int,
    description: Int,
    action: Int,
    progress: Int,
    onExport: (BackupExportFormat) -> Unit,
) {
    SectionCard {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.FileUpload, contentDescription = null)
                Text(stringResource(title), style = MaterialTheme.typography.titleLarge)
            }
            Text(stringResource(description))
            OutlinedButton(onClick = { onExport(format) }, enabled = !state.busy) {
                Text(stringResource(action))
            }
            if (state.operation == BackupOperation.EXPORTING && state.activeExport == format) {
                OperationProgress(progress)
            }
        }
    }
}

@Composable
private fun OperationProgress(label: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator()
        Text(stringResource(label))
    }
}

@Composable
private fun cloudStatusText(state: CloudBackupUiState): String = when (state.availability) {
    CloudBackupAvailability.LOADING -> stringResource(R.string.backup_cloud_checking)
    CloudBackupAvailability.NO_SESSION -> stringResource(R.string.backup_cloud_no_session)
    CloudBackupAvailability.OFFLINE -> stringResource(R.string.backup_cloud_offline)
    CloudBackupAvailability.LOCKED -> stringResource(state.accessReason ?: R.string.cloud_locked)
    CloudBackupAvailability.MISSING -> stringResource(R.string.backup_cloud_missing)
    CloudBackupAvailability.PRESENT -> state.uploadedAt?.let {
        stringResource(R.string.backup_cloud_last_date, formatUploadedAt(it))
    } ?: stringResource(R.string.backup_cloud_present)
    CloudBackupAvailability.ERROR -> stringResource(R.string.backup_cloud_check_error)
}

private fun CloudBackupMessage.stringResource(): Int = when (this) {
    CloudBackupMessage.SESSION_EXPIRED -> R.string.backup_cloud_session_expired
    CloudBackupMessage.STORAGE_ERROR -> R.string.backup_cloud_storage_error
    CloudBackupMessage.MISSING -> R.string.backup_cloud_missing
    CloudBackupMessage.DAMAGED -> R.string.backup_cloud_damaged
    CloudBackupMessage.TOO_LARGE -> R.string.backup_cloud_too_large
    CloudBackupMessage.SENT_UNVERIFIED -> R.string.backup_cloud_sent_unverified
}

@Composable
private fun csvExportSummary(counts: Map<String, Int>): String {
    val order = listOf(
        "cuentas.csv", "categorias.csv", "movimientos.csv", "transferencias.csv", "presupuestos.csv",
        "carteras.csv", "activos.csv", "operaciones.csv", "dividendos.csv", "precios.csv",
    )
    val title = stringResource(R.string.backup_csv_success)
    val lines = mutableListOf<String>()
    for (file in order) {
        lines += stringResource(R.string.backup_csv_count_line, file, counts[file] ?: 0)
    }
    return (listOf(title) + lines).joinToString("\n")
}

@Composable
private fun PasswordDialog(
    title: String,
    explanation: String,
    password: String,
    onPasswordChange: (String) -> Unit,
    error: BackupPasswordError?,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    confirmation: String? = null,
    onConfirmationChange: (String) -> Unit = {},
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(explanation)
                OutlinedTextField(
                    value = password,
                    onValueChange = onPasswordChange,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.backup_password)) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                )
                if (confirmation != null) OutlinedTextField(
                    value = confirmation,
                    onValueChange = onConfirmationChange,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.backup_password_confirm)) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                )
                error?.let {
                    Text(
                        stringResource(
                            if (it == BackupPasswordError.TOO_SHORT) R.string.backup_password_too_short
                            else R.string.backup_password_mismatch,
                        ),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text(stringResource(R.string.backup_continue)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } },
    )
}

@Composable
private fun RestoreConfirmationDialog(summary: BackupSummary, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.backup_confirm_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.backup_copy_date, formatBackupDate(summary.createdAt)))
                BackupCounts(summary)
                Text(
                    stringResource(R.string.backup_destructive_warning),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text(stringResource(R.string.backup_confirm_action)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } },
    )
}

@Composable
private fun BackupCounts(summary: BackupSummary) {
    val labels = mapOf(
        "account" to R.string.backup_count_accounts,
        "category" to R.string.backup_count_categories,
        "txn" to R.string.backup_count_transactions,
        "transfer" to R.string.backup_count_transfers,
        "budget" to R.string.backup_count_budgets,
        "budget_category" to R.string.backup_count_budget_rules,
        "recurring_rule" to R.string.backup_count_recurring,
        "notification_authorization" to R.string.backup_count_authorizations,
        "pending_proposal" to R.string.backup_count_proposals,
        "investment_product" to R.string.backup_count_products,
        "investment_movement" to R.string.backup_count_operations,
        "investment_valuation" to R.string.backup_count_valuations,
    )
    summary.counts.forEach { (table, count) ->
        labels[table]?.let { Text(stringResource(R.string.backup_count_line, stringResource(it), count)) }
    }
}

private fun formatBackupDate(epochMillis: Long): String = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm")
    .format(Instant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault()))

private fun formatUploadedAt(value: String): String = runCatching {
    val instant = runCatching { Instant.parse(value) }
        .getOrElse { java.time.OffsetDateTime.parse(value).toInstant() }
    DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm", java.util.Locale.forLanguageTag("es-ES"))
        .format(instant.atZone(ZoneId.systemDefault()))
}.getOrDefault(value)
