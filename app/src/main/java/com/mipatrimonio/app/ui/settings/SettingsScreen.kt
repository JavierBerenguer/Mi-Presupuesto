package com.mipatrimonio.app.ui.settings

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mipatrimonio.app.R
import com.mipatrimonio.app.domain.model.Currencies
import com.mipatrimonio.app.ui.common.ConfirmDialog
import com.mipatrimonio.app.ui.common.DropdownField
import com.mipatrimonio.app.ui.common.LoadingBox
import com.mipatrimonio.app.ui.common.LocalOnly
import com.mipatrimonio.app.ui.common.SwitchRow
import com.mipatrimonio.app.ui.navigation.Rutas
import com.mipatrimonio.app.ui.components.SectionCard
import com.mipatrimonio.app.ui.common.appViewModel
import com.mipatrimonio.app.ui.navigation.SettingsDestination

@Composable
fun SettingsScreen(
    onNavigate: (String) -> Unit,
    viewModel: SettingsViewModel = appViewModel { c -> SettingsViewModel(c.settings, c.notifications) },
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    if (state.isLoading) {
        LoadingBox()
        return
    }

    val context = LocalContext.current
    val appName = remember(context) {
        context.packageManager.getApplicationLabel(context.applicationInfo).toString()
    }
    val versionName = remember(context) { readVersionName(context) }
    var pendingCurrency by remember { mutableStateOf<String?>(null) }
    val localOnly = LocalOnly.current

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            SectionCard(title = stringResource(R.string.aj_bank_automation)) {
                SettingsDestination.entries
                    .filterNot { it == SettingsDestination.PROPUESTAS && !state.showLegacyPendingProposals }
                    .forEach { destination ->
                        SettingsNavigationRow(
                            label = stringResource(destination.title),
                            icon = { Icon(destination.icon, contentDescription = null) },
                            onClick = { onNavigate(destination.route) },
                        )
                    }
            }
        }
        item {
            SectionCard(title = stringResource(R.string.aj_preferences)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(stringResource(R.string.aj_dark_mode), modifier = Modifier.weight(1f))
                    Switch(checked = state.darkMode, onCheckedChange = viewModel::setDarkMode)
                }
                if (state.signedIn) {
                    SwitchRow(
                        label = stringResource(R.string.aj_lite_mode),
                        checked = state.liteMode,
                        note = stringResource(R.string.aj_lite_mode_note),
                        onChange = viewModel::setLiteMode,
                    )
                }
                DropdownField(
                    label = stringResource(R.string.aj_base_currency),
                    options = Currencies.comunes,
                    selected = state.baseCurrency,
                    optionLabel = { it },
                    onSelected = { currency ->
                        if (currency != null && currency != state.baseCurrency) pendingCurrency = currency
                    },
                )
                state.errorMessage?.takeIf(String::isNotBlank)?.let { error ->
                    Text(error, color = MaterialTheme.colorScheme.error)
                }
            }
        }
        if (localOnly) {
            item { ClearInvestmentsRow(onBackup = { onNavigate(Rutas.COPIAS) }) }
        }
        item {
            SectionCard(title = stringResource(R.string.aj_about)) {
                Text(appName, style = MaterialTheme.typography.titleMedium)
                Text(
                    stringResource(
                        R.string.aj_version,
                        versionName.ifBlank { stringResource(R.string.aj_unknown_version) },
                    ),
                )
                Text(stringResource(if (state.signedIn) R.string.aj_privacy_synced else R.string.aj_privacy_local))
            }
        }
    }

    pendingCurrency?.let { currency ->
        ConfirmDialog(
            title = stringResource(R.string.aj_change_currency_title),
            text = stringResource(R.string.aj_change_currency_message, currency),
            confirmLabel = stringResource(R.string.common_change),
            onConfirm = {
                viewModel.setBaseCurrency(currency)
                pendingCurrency = null
            },
            onDismiss = { pendingCurrency = null },
        )
    }
}

@Composable
private fun SecretEditor(
    label: String,
    configured: Boolean,
    value: String,
    onValueChange: (String) -> Unit,
    onSave: () -> Unit,
    onDelete: () -> Unit,
) {
    Text(if (configured) stringResource(R.string.aj_key_configured) else stringResource(R.string.aj_key_not_configured))
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        visualTransformation = PasswordVisualTransformation(),
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = onSave, enabled = value.isNotBlank()) { Text(stringResource(R.string.common_save)) }
        if (configured) TextButton(onClick = onDelete) { Text(stringResource(R.string.common_delete)) }
    }
}

@Composable
private fun SettingsNavigationRow(
    label: String,
    icon: @Composable () -> Unit,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        icon()
        Text(label, modifier = Modifier.weight(1f))
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
    }
}

@Suppress("DEPRECATION")
private fun readVersionName(context: Context): String = runCatching {
    context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
}.getOrDefault("")
