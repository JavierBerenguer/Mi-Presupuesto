package com.mipatrimonio.app.ui.importer

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mipatrimonio.app.R
import com.mipatrimonio.app.data.importer.NeverlessIssue
import com.mipatrimonio.app.data.importer.NeverlessOperation
import com.mipatrimonio.app.data.importer.NeverlessPlan
import com.mipatrimonio.app.data.importer.NeverlessWarning
import com.mipatrimonio.app.domain.model.Currencies
import com.mipatrimonio.app.domain.model.MoneyMath
import com.mipatrimonio.app.ui.common.appViewModel
import com.mipatrimonio.app.ui.common.formatDate
import com.mipatrimonio.app.ui.components.SectionCard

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
    if (state.busy) {
        Column(
            Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        ) {
            CircularProgressIndicator()
            Text(stringResource(if (state.preview == null) R.string.neverless_reviewing else R.string.neverless_saving))
        }
        return
    }

    val plan = state.preview?.plan ?: state.result
    var details by remember(plan) { mutableStateOf(false) }
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        LazyColumn(
            Modifier.widthIn(max = 640.dp).fillMaxWidth(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 88.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                if (plan == null) Text(stringResource(R.string.neverless_intro))
                state.error?.let {
                    Text(
                        stringResource(it), color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(vertical = 12.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
                OutlinedButton(
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                    onClick = { launcher.launch(arrayOf("text/*", "text/csv", "application/csv", "application/vnd.ms-excel")) },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.import_tr_choose_file)) }
            }
            if (plan == null) return@LazyColumn
            item { NeverlessSummary(plan, state.preview?.accountName) }
            if (plan.missingProducts.isNotEmpty()) {
                item { Text(stringResource(R.string.neverless_missing)) }
                items(plan.missingProducts.toList()) { Text(it, style = MaterialTheme.typography.titleMedium) }
            }
            if (plan.warnings.isNotEmpty()) {
                item { PlanHeading(stringResource(R.string.neverless_warnings, plan.warnings.size)) }
                items(plan.warnings) { Text(warningText(it)) }
            }
            if (plan.units.isNotEmpty()) {
                item { PlanHeading(stringResource(R.string.neverless_units)) }
                items(plan.units.entries.toList()) { (asset, units) ->
                    Text(stringResource(R.string.neverless_asset, MoneyMath.formatQuantity(units), asset))
                }
            }
            if (state.canConfirm) {
                item {
                    Button(onClick = viewModel::confirm, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.import_tr_confirm))
                    }
                }
            }
            if (plan.operations.isNotEmpty() || plan.balances.isNotEmpty()) {
                item {
                    TextButton(onClick = { details = !details }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(if (details) R.string.neverless_hide_details else R.string.neverless_show_details))
                    }
                }
                if (details) {
                    items(plan.balances.entries.toList()) { (date, minor) ->
                        Text(stringResource(R.string.neverless_balance, formatDate(date), MoneyMath.format(minor, Currencies.EUR)))
                    }
                    items(plan.operations) { OperationDetails(it) }
                }
            }
        }
    }
}

@Composable
private fun PlanHeading(label: String) {
    Text(label, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
}

@Composable
private fun NeverlessSummary(plan: NeverlessPlan, accountName: String?) {
    SectionCard {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val hasNew = plan.operations.isNotEmpty() || plan.balances.isNotEmpty()
            if (accountName == null) {
                PlanHeading(stringResource(if (hasNew) R.string.neverless_result else R.string.neverless_up_to_date))
                if (hasNew) Text(stringResource(R.string.neverless_sync))
            } else {
                PlanHeading(stringResource(R.string.import_tr_preview))
                Text(stringResource(R.string.neverless_account, accountName))
            }
            Text(stringResource(R.string.neverless_operations, plan.operations.size))
            Text(stringResource(R.string.neverless_existing, plan.duplicates, plan.changed))
            Text(stringResource(R.string.neverless_balances, plan.balances.size))
            Text(stringResource(R.string.neverless_existing_balances, plan.existingBalances, plan.changedBalances))
            if (plan.changed > 0 || plan.changedBalances > 0) Text(stringResource(R.string.neverless_keep))
            if (!hasNew) Text(stringResource(R.string.neverless_empty))
        }
    }
}

@Composable
private fun OperationDetails(operation: NeverlessOperation) {
    val label = when (operation.type) {
        "compra" -> R.string.neverless_buy
        "venta" -> R.string.neverless_sell
        else -> R.string.neverless_dividend
    }
    Column {
        Text(stringResource(
            R.string.neverless_operation, formatDate(operation.date), stringResource(label),
            operation.asset, MoneyMath.format(operation.amountMinor, Currencies.EUR),
        ))
        if (operation.units.signum() != 0) {
            Text(stringResource(R.string.neverless_asset, MoneyMath.formatQuantity(operation.units), operation.asset))
        }
        operation.feeMinor?.let { Text(stringResource(R.string.neverless_fee, MoneyMath.format(it, Currencies.EUR))) }
        operation.note?.let { Text(it) }
    }
}

@Composable
private fun warningText(warning: NeverlessWarning): String {
    val date = warning.date?.let(::formatDate).orEmpty()
    val asset = warning.asset.ifBlank { stringResource(R.string.neverless_no_asset) }
    val message = when (warning.kind) {
        NeverlessIssue.INVALID_ROW -> stringResource(R.string.neverless_invalid_row)
        NeverlessIssue.INVALID_DATE -> stringResource(R.string.neverless_invalid_date)
        NeverlessIssue.INVALID_PRODUCT -> stringResource(R.string.neverless_invalid_product, asset)
        NeverlessIssue.REPEATED_ROW -> stringResource(R.string.neverless_repeated_row)
        NeverlessIssue.NETWORK -> stringResource(
            R.string.neverless_network, MoneyMath.formatQuantity(warning.amount), asset, date,
        )
        NeverlessIssue.UNKNOWN -> stringResource(R.string.neverless_unknown, warning.type, asset, date)
        NeverlessIssue.NEGATIVE_BALANCE -> stringResource(
            R.string.neverless_negative, date, MoneyMath.format(MoneyMath.toMinor(warning.amount, Currencies.EUR), Currencies.EUR),
        )
        NeverlessIssue.MISSING_RATE -> stringResource(R.string.neverless_rate, date)
        NeverlessIssue.INVALID_AMOUNT -> stringResource(R.string.neverless_invalid_amount)
        NeverlessIssue.INVALID_UNITS -> stringResource(R.string.neverless_invalid_units)
        NeverlessIssue.INVALID_FEE -> stringResource(R.string.neverless_invalid_fee)
        NeverlessIssue.INSUFFICIENT_UNITS -> stringResource(R.string.neverless_insufficient, asset)
    }
    return if (warning.line > 0) stringResource(R.string.import_tr_issue, warning.line, message) else message
}
