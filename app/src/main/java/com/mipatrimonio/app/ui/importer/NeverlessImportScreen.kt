package com.mipatrimonio.app.ui.importer

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mipatrimonio.app.R
import com.mipatrimonio.app.data.importer.NeverlessIssue
import com.mipatrimonio.app.data.importer.NeverlessOperation
import com.mipatrimonio.app.data.importer.NeverlessPlan
import com.mipatrimonio.app.data.importer.NeverlessWarning
import com.mipatrimonio.app.data.repository.SettingsRepository
import com.mipatrimonio.app.domain.model.Currencies
import com.mipatrimonio.app.domain.model.MoneyMath
import com.mipatrimonio.app.ui.common.LocalOnly
import com.mipatrimonio.app.ui.common.PortfolioEditable
import com.mipatrimonio.app.ui.common.appViewModel
import com.mipatrimonio.app.ui.common.formatDate
import com.mipatrimonio.app.ui.components.ButtonShape
import com.mipatrimonio.app.ui.components.SectionCard
import com.mipatrimonio.app.ui.theme.extras
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import java.time.LocalDate

@Composable
fun NeverlessImportScreen(
    viewModel: NeverlessImportViewModel = appViewModel { c ->
        NeverlessImportViewModel(c.neverlessDocuments::read, c.neverless::preview, c.neverless::confirm)
    },
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(viewModel::chooseFile)
    }
    NeverlessImportContent(
        state,
        onChooseFile = { launcher.launch(arrayOf("text/*", "text/csv", "application/csv", "application/vnd.ms-excel")) },
        onConfirm = viewModel::confirm,
        hideAmounts = importHideAmounts(),
    )
}

private class ImportPrivacyViewModel(settings: SettingsRepository) : ViewModel() {
    val hideAmounts = settings.settings.map { it.hideAmounts }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)
}

@Composable
internal fun importHideAmounts(): Boolean {
    val model: ImportPrivacyViewModel = appViewModel { ImportPrivacyViewModel(it.settings) }
    return model.hideAmounts.collectAsStateWithLifecycle().value
}

@Composable
internal fun NeverlessImportContent(
    state: NeverlessImportUiState,
    onChooseFile: () -> Unit = {},
    onConfirm: () -> Unit = {},
    hideAmounts: Boolean = false,
) {
    if (state.busy) {
        Column(
            Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        ) {
            CircularProgressIndicator()
            Text(
                stringResource(if (state.preview == null) R.string.neverless_reviewing else R.string.neverless_saving),
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        return
    }

    val plan = state.preview?.plan ?: state.result
    val localOnly = LocalOnly.current
    val editable = PortfolioEditable.current
    var details by remember(plan) { mutableStateOf(false) }
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        LazyColumn(
            Modifier.widthIn(max = 640.dp).fillMaxWidth(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 88.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (plan == null || state.error != null) item {
                if (plan == null) Text(stringResource(if (localOnly) R.string.neverless_intro_local else R.string.neverless_intro))
                state.errorForMode(localOnly)?.let {
                    Text(
                        stringResource(it), color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(vertical = 12.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
                if (plan == null) Button(
                    onClick = onChooseFile,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = ButtonShape,
                ) { Text(stringResource(R.string.import_tr_choose_file)) }
            }
            if (plan == null) return@LazyColumn
            item { NeverlessSummary(plan, state) }
            if (plan.missingProducts.isNotEmpty()) {
                item {
                    SectionCard {
                        PlanHeading(stringResource(if (editable) R.string.neverless_missing_editable else R.string.neverless_missing))
                        plan.missingProducts.forEach { Text(it, style = MaterialTheme.typography.titleMedium) }
                    }
                }
            }
            if (plan.rateFailed || plan.warnings.isNotEmpty()) {
                item {
                    val warnings = remember(plan) {
                        if (plan.rateFailed) plan.warnings.filterNot {
                            it.kind == NeverlessIssue.MISSING_RATE && it.date in plan.failedRateDates
                        }
                        else plan.warnings
                    }
                    SectionCard {
                        val count = warnings.size + if (plan.rateFailed) 1 else 0
                        PlanHeading(stringResource(R.string.neverless_warnings, count))
                        if (plan.rateFailed) Text(stringResource(R.string.neverless_rate_failed))
                        warnings.forEach { Text(warningText(it, hideAmounts)) }
                    }
                }
            }
            if (plan.operations.isNotEmpty()) {
                item {
                    SectionCard {
                        PlanHeading(stringResource(if (state.preview != null) R.string.neverless_additions else R.string.neverless_saved_operations))
                        val operations = if (details) plan.operations else plan.operations.take(5)
                        operations.forEach { operation ->
                            HorizontalDivider()
                            OperationDetails(operation, hideAmounts)
                        }
                        if (plan.operations.size > 5) {
                            TextButton(onClick = { details = !details }, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text(stringResource(if (details) R.string.neverless_show_less else R.string.neverless_show_all))
                            }
                        }
                    }
                }
            }
            if (plan.balances.isNotEmpty()) {
                item {
                    SectionCard {
                        PlanHeading(stringResource(R.string.neverless_balance_heading))
                        plan.balances.forEach { (date, minor) ->
                            Text(stringResource(R.string.neverless_balance, formatDate(date), importAmount(minor, Currencies.EUR, hideAmounts)))
                        }
                    }
                }
            }
            if (plan.units.isNotEmpty()) {
                item {
                    SectionCard {
                        PlanHeading(stringResource(R.string.neverless_units))
                        plan.units.forEach { (asset, units) ->
                            Text(stringResource(R.string.neverless_asset, if (hideAmounts) stringResource(R.string.common_hidden_amount) else MoneyMath.formatQuantity(units), asset))
                        }
                    }
                }
            }
            if (state.canConfirm) {
                if (!localOnly) item {
                    Text(
                        stringResource(R.string.neverless_confirm_sync),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                item {
                    Button(onClick = onConfirm, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp), shape = ButtonShape) {
                        Text(if (plan.operations.isEmpty()) stringResource(R.string.import_tr_confirm)
                        else pluralStringResource(R.plurals.neverless_confirm_operations, plan.operations.size, plan.operations.size))
                    }
                }
            }
            item {
                OutlinedButton(onClick = onChooseFile, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = ButtonShape) {
                    Text(stringResource(R.string.import_tr_choose_file))
                }
            }
        }
    }
}

@Composable
private fun PlanHeading(label: String, summary: Boolean = false) {
    val style = if (summary) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge.copy(fontSize = 18.sp)
    Text(label, Modifier.semantics { heading() }, style = style)
}

@Composable
private fun NeverlessSummary(plan: NeverlessPlan, state: NeverlessImportUiState) {
    SectionCard {
        Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val hasNew = plan.operations.isNotEmpty() || plan.balances.isNotEmpty()
            val preview = state.preview
            if (preview == null) {
                PlanHeading(stringResource(if (hasNew) R.string.neverless_result else R.string.neverless_up_to_date), summary = true)
                if (hasNew && !LocalOnly.current) Text(stringResource(R.string.neverless_sync))
            } else {
                PlanHeading(stringResource(R.string.neverless_statement), summary = true)
                val latestDate = remember(preview) {
                    preview.table.rows.mapNotNull { row ->
                        runCatching { LocalDate.parse(row["Date"].take(10)) }.getOrNull()
                    }.maxOrNull()
                }
                Text(if (latestDate == null) pluralStringResource(R.plurals.neverless_rows, preview.table.rows.size, preview.table.rows.size)
                    else pluralStringResource(R.plurals.neverless_rows_until, preview.table.rows.size, preview.table.rows.size, formatDate(latestDate)),
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                SummaryLine(stringResource(R.string.neverless_account, preview.accountName))
            }
            ImportCounters(plan.operations.size, plan.duplicates,
                stringResource(R.string.neverless_new_label), stringResource(R.string.neverless_existing_label))
            SummaryLine(stringResource(R.string.neverless_changed_operations, plan.changed))
            SummaryLine(stringResource(R.string.neverless_balances, plan.balances.size))
            SummaryLine(stringResource(R.string.neverless_existing_balances, plan.existingBalances, plan.changedBalances))
            if (plan.changed > 0 || plan.changedBalances > 0) Text(stringResource(R.string.neverless_keep))
            if (!hasNew) Text(stringResource(R.string.neverless_empty))
        }
    }
}

@Composable
private fun SummaryLine(text: String) =
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun OperationDetails(operation: NeverlessOperation, hideAmounts: Boolean) {
    val label = when (operation.type) {
        "compra" -> R.string.neverless_buy
        "venta" -> R.string.neverless_sell
        else -> R.string.neverless_dividend
    }
    val color = if (operation.type == "venta") MaterialTheme.extras.chartAccent else MaterialTheme.colorScheme.primary
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val compact = maxWidth < 290.dp || LocalDensity.current.fontScale > 1.15f
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(40.dp).background(color.copy(alpha = 0.15f), CircleShape), contentAlignment = Alignment.Center) {
                Icon(when (operation.type) {
                    "compra" -> Icons.Outlined.ArrowUpward
                    "venta" -> Icons.Outlined.ArrowDownward
                    else -> Icons.Outlined.Add
                }, null, tint = color)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(stringResource(R.string.neverless_operation_title, stringResource(label), operation.asset),
                    style = MaterialTheme.typography.titleMedium)
                Text(if (operation.units.signum() == 0) formatDate(operation.date)
                    else stringResource(R.string.neverless_operation_metadata, formatDate(operation.date),
                        if (hideAmounts) stringResource(R.string.common_hidden_amount) else MoneyMath.formatQuantity(operation.units)),
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                operation.feeMinor?.let { Text(stringResource(R.string.neverless_fee, importAmount(it, Currencies.EUR, hideAmounts))) }
                operation.note?.let {
                    Text(if (hideAmounts && it != "Interés Neverless en ${operation.asset}") stringResource(R.string.common_hidden_amount) else it)
                }
                if (compact) Text(importAmount(operation.amountMinor, Currencies.EUR, hideAmounts), style = MaterialTheme.typography.titleMedium)
            }
            if (!compact) Text(importAmount(operation.amountMinor, Currencies.EUR, hideAmounts), Modifier.weight(0.65f),
                style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.End)
        }
    }
}

@Composable
internal fun ImportCounters(new: Int, existing: Int, newLabel: String, existingLabel: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        listOf(new to newLabel, existing to existingLabel).forEachIndexed { index, (count, label) ->
            Column(
                Modifier.weight(1f).background(MaterialTheme.extras.track, RoundedCornerShape(14.dp)).padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(count.toString(), style = MaterialTheme.typography.titleLarge.copy(fontSize = 28.sp, lineHeight = 34.sp),
                    color = if (index == 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
internal fun importAmount(minor: Long, currency: String, hideAmounts: Boolean): String =
    if (hideAmounts) stringResource(R.string.common_hidden_amount) else MoneyMath.format(minor, currency)

@Composable
private fun warningText(warning: NeverlessWarning, hideAmounts: Boolean): String {
    val date = warning.date?.let(::formatDate).orEmpty()
    val asset = warning.asset.ifBlank { stringResource(R.string.neverless_no_asset) }
    val message = when (warning.kind) {
        NeverlessIssue.INVALID_ROW -> stringResource(R.string.neverless_invalid_row)
        NeverlessIssue.INVALID_NUMBER -> stringResource(R.string.neverless_invalid_number)
        NeverlessIssue.INVALID_DATE -> stringResource(R.string.neverless_invalid_date)
        NeverlessIssue.INVALID_PRODUCT -> stringResource(R.string.neverless_invalid_product, asset)
        NeverlessIssue.REPEATED_ROW -> stringResource(R.string.neverless_repeated_row)
        NeverlessIssue.NETWORK -> stringResource(
            R.string.neverless_network, if (hideAmounts) stringResource(R.string.common_hidden_amount) else MoneyMath.formatQuantity(warning.amount), asset, date,
        )
        NeverlessIssue.UNKNOWN -> stringResource(R.string.neverless_unknown, warning.type, asset, date)
        NeverlessIssue.NEGATIVE_BALANCE -> stringResource(
            R.string.neverless_negative, date, importAmount(MoneyMath.toMinor(warning.amount, Currencies.EUR), Currencies.EUR, hideAmounts),
        )
        NeverlessIssue.MISSING_RATE -> stringResource(R.string.neverless_rate, date)
        NeverlessIssue.INVALID_AMOUNT -> stringResource(R.string.neverless_invalid_amount)
        NeverlessIssue.INVALID_UNITS -> stringResource(R.string.neverless_invalid_units)
        NeverlessIssue.INVALID_FEE -> stringResource(R.string.neverless_invalid_fee)
        NeverlessIssue.INSUFFICIENT_UNITS -> stringResource(R.string.neverless_insufficient, asset)
    }
    return if (warning.line > 0) stringResource(R.string.import_tr_issue, warning.line, message) else message
}
