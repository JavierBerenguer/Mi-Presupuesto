package com.mipatrimonio.app.ui.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mipatrimonio.app.R
import com.mipatrimonio.app.data.prices.DataProvider
import com.mipatrimonio.app.data.prices.ProviderError
import com.mipatrimonio.app.data.prices.ProviderFailure
import com.mipatrimonio.app.data.prices.ProviderKey
import com.mipatrimonio.app.ui.common.ConfirmDialog
import com.mipatrimonio.app.ui.common.DropdownField
import com.mipatrimonio.app.ui.common.LocalOnly
import com.mipatrimonio.app.ui.common.LoadingBox
import com.mipatrimonio.app.ui.common.appViewModel
import com.mipatrimonio.app.ui.components.SectionCard

@Composable
fun PriceProvidersScreen(
    viewModel: PriceProvidersViewModel = appViewModel { c -> PriceProvidersViewModel(c.priceProviders, c.settings) },
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val preferences by viewModel.preferences.collectAsStateWithLifecycle(initialValue = null)
    if (state.screen.loading || preferences == null) {
        LoadingBox()
        return
    }
    PriceProvidersContent(
        state, onActive = viewModel::setActive, onTest = viewModel::test, onMove = viewModel::move,
        onRemoveKey = viewModel::removeKey, onOpenKeyDialog = viewModel::openKeyDialog,
    )
    if (preferences?.pricesNoticeSeen == false) {
        AlertDialog(
            onDismissRequest = {},
            text = { Text(stringResource(R.string.local_prices_notice)) },
            confirmButton = {
                TextButton(onClick = viewModel::acknowledgeNotice) { Text(stringResource(R.string.local_prices_ok)) }
            },
        )
    } else if (state.screen.keyDialog.isNotEmpty()) {
        KeyDialog(state.screen.keyDialog, state.screen.busy != null, state.screen.error, viewModel::saveKey, viewModel::closeKeyDialog)
    }
}

@Composable
internal fun PriceProvidersContent(
    state: PriceProvidersUiState,
    onActive: (DataProvider, Boolean) -> Unit = { _, _ -> },
    onTest: (DataProvider) -> Unit = {},
    onMove: (DataProvider, Int) -> Unit = { _, _ -> },
    onRemoveKey: (DataProvider) -> Unit = {},
    onOpenKeyDialog: (List<DataProvider>) -> Unit = {},
) {
    var removing by remember { mutableStateOf<DataProvider?>(null) }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(stringResource(if (LocalOnly.current) R.string.local_prov_intro else R.string.prov_intro), color = MaterialTheme.colorScheme.onSurfaceVariant)
        state.screen.error?.takeIf { state.screen.keyDialog.isEmpty() }?.let {
            Text(stringResource(it.text()), color = MaterialTheme.colorScheme.error)
        }

        @Composable
        fun rows(rows: List<ProviderRow>, sortable: Boolean) = rows.forEachIndexed { index, row ->
            if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outline)
            ProviderItem(
                row, busy = state.screen.busy, onActive = { onActive(row.provider, it) }, onTest = { onTest(row.provider) },
                onKey = { onOpenKeyDialog(listOf(row.provider)) }, onRemoveKey = { removing = row.provider },
                onUp = { onMove(row.provider, -1) }.takeIf { sortable && index > 0 },
                onDown = { onMove(row.provider, 1) }.takeIf { sortable && index < rows.lastIndex },
            )
        }
        SectionCard(title = stringResource(R.string.prov_main)) { rows(state.main, sortable = false) }
        SectionCard(title = stringResource(R.string.prov_reserve)) {
            Text(stringResource(R.string.prov_reserve_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            rows(state.reserves, sortable = true)
            if (state.addable.isNotEmpty()) {
                OutlinedButton(onClick = { onOpenKeyDialog(state.addable) }, modifier = Modifier.fillMaxWidth(), enabled = state.screen.busy == null) {
                    Text(stringResource(R.string.prov_add))
                }
            }
        }
    }
    removing?.let { provider ->
        ConfirmDialog(
            title = stringResource(R.string.prov_remove_title, provider.label),
            text = stringResource(if (LocalOnly.current) R.string.local_prov_remove_text else R.string.prov_remove_text),
            confirmLabel = stringResource(R.string.prov_remove_key),
            onConfirm = { removing = null; onRemoveKey(provider) },
            onDismiss = { removing = null },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProviderItem(
    row: ProviderRow, busy: DataProvider?, onActive: (Boolean) -> Unit, onTest: () -> Unit, onKey: () -> Unit,
    onRemoveKey: () -> Unit, onUp: (() -> Unit)?, onDown: (() -> Unit)?,
) {
    val provider = row.provider
    val free = busy == null
    Column {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) {
                Text(provider.label, style = MaterialTheme.typography.titleMedium)
                Text(provider.detail(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (row.hasKey) Text(stringResource(R.string.prov_with_key), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Status(row, checking = busy == provider)
            }
            val use = stringResource(R.string.prov_use, provider.label)
            Switch(checked = row.active, onCheckedChange = onActive, enabled = free, modifier = Modifier.semantics { contentDescription = use })
        }
        FlowRow(Modifier.offset(x = -ACTION_PADDING), verticalArrangement = Arrangement.Center) {
            if (row.active) Action(R.string.prov_test, free, onTest)
            if (provider.key != ProviderKey.NONE) {
                Action(if (row.hasKey) R.string.prov_change_key else R.string.prov_add_key, free, onKey)
            }
            if (row.hasKey) Action(R.string.prov_remove, free, onRemoveKey)
            onUp?.let {
                IconButton(onClick = it, enabled = free) {
                    Icon(Icons.Filled.KeyboardArrowUp, stringResource(R.string.prov_move_up, provider.label))
                }
            }
            onDown?.let {
                IconButton(onClick = it, enabled = free) {
                    Icon(Icons.Filled.KeyboardArrowDown, stringResource(R.string.prov_move_down, provider.label))
                }
            }
        }
    }
}

private val ACTION_PADDING = 8.dp

@Composable
private fun Action(@StringRes label: Int, enabled: Boolean, onClick: () -> Unit) {
    TextButton(onClick, enabled = enabled, contentPadding = PaddingValues(horizontal = ACTION_PADDING)) { Text(stringResource(label)) }
}

@Composable
private fun Status(row: ProviderRow, checking: Boolean) {
    val colors = MaterialTheme.colorScheme
    val (text, color) = when {
        checking -> R.string.prov_status_checking to colors.onSurfaceVariant
        !row.active -> R.string.prov_status_off to colors.onSurfaceVariant
        row.status == null -> R.string.prov_status_unknown to colors.onSurfaceVariant
        else -> when (row.status.failure) {
            null -> R.string.prov_status_ok to colors.primary
            ProviderFailure.KEY -> R.string.prov_status_key to colors.error
            ProviderFailure.LIMIT -> R.string.prov_status_limit to colors.error
            ProviderFailure.NETWORK -> R.string.prov_status_network to colors.error
            ProviderFailure.NO_DATA -> R.string.prov_status_no_data to colors.error
            ProviderFailure.REFUSED -> R.string.prov_status_refused to colors.error
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(8.dp).background(color, CircleShape))
        Text(stringResource(text), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
internal fun KeyDialog(
    options: List<DataProvider>, busy: Boolean, error: ProviderError?,
    onSave: (DataProvider, String) -> Unit, onDismiss: () -> Unit,
) {
    var chosen by rememberSaveable { mutableStateOf(options.first()) }
    val provider = chosen.takeIf(options::contains) ?: options.first()
    var key by remember(provider) { mutableStateOf("") }   // al girar o cambiar de proveedor se vuelve a escribir
    val links = LocalUriHandler.current
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(if (options.size > 1) stringResource(R.string.prov_add) else provider.label) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (options.size > 1) DropdownField(
                    label = stringResource(R.string.prov_provider), options = options, selected = provider,
                    optionLabel = { it.label }, onSelected = { if (it != null) chosen = it },
                )
                Text(provider.detail(), style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { runCatching { links.openUri(provider.website) } }) { Text(stringResource(R.string.prov_register)) }
                OutlinedTextField(
                    value = key, onValueChange = { key = it }, singleLine = true, enabled = !busy, isError = error != null,
                    label = { Text(stringResource(R.string.prov_key)) },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                    supportingText = error?.let { { Text(stringResource(it.text())) } },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(stringResource(if (LocalOnly.current) R.string.local_prov_key_note else R.string.prov_key_note), style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(provider, key) }, enabled = !busy && key.isNotBlank()) {
                Text(stringResource(if (busy) R.string.prov_status_checking else R.string.prov_check_and_save))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text(stringResource(R.string.common_cancel)) } },
    )
}

@Composable
private fun DataProvider.detail(): String {
    val covers = stringResource(when (this) {
        DataProvider.YAHOO -> R.string.prov_covers_yahoo
        DataProvider.MORNINGSTAR -> R.string.prov_covers_morningstar
        DataProvider.COINGECKO -> R.string.prov_covers_coingecko
        DataProvider.EODHD, DataProvider.ALPHAVANTAGE -> R.string.prov_covers_stocks
        DataProvider.FRANKFURTER -> R.string.prov_covers_currencies
    })
    return dailyLimit?.let { stringResource(R.string.prov_daily_limit, covers, it) } ?: covers
}

@StringRes
@Composable
private fun ProviderError.text(): Int = when (this) {
    ProviderError.SESSION -> if (LocalOnly.current) R.string.local_provider_error else R.string.prov_error_session
    ProviderError.CONNECTION -> R.string.prov_error_connection
    ProviderError.CHANGED_ELSEWHERE -> if (LocalOnly.current) R.string.local_provider_error else R.string.prov_error_changed
    ProviderError.REJECTED -> R.string.prov_error_rejected
    ProviderError.INVALID_KEY -> R.string.prov_error_key
}
