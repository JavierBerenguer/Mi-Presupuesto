package com.mipatrimonio.app.ui.portfolio

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mipatrimonio.app.R
import com.mipatrimonio.app.domain.model.MoneyMath
import com.mipatrimonio.app.ui.common.ConfirmDialog
import com.mipatrimonio.app.ui.common.DropdownField
import com.mipatrimonio.app.ui.common.LoadingBox
import com.mipatrimonio.app.ui.common.appViewModel
import com.mipatrimonio.app.ui.common.formatDate
import com.mipatrimonio.app.ui.common.monthName
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.coroutines.launch

@Composable
internal fun MonthlyReturnsScreen(
    productId: String,
    hideAmounts: Boolean,
    viewModel: MonthlyReturnsViewModel = appViewModel { MonthlyReturnsViewModel(it.sync.portfolioEditor, productId) },
) {
    val history by viewModel.history.collectAsStateWithLifecycle()
    val edit by viewModel.form.collectAsStateWithLifecycle()
    val data = history
    if (data == null) { LoadingBox(); return }
    MonthlyReturnsContent(ReturnState(data, edit), hideAmounts, viewModel::update, viewModel::save, viewModel::delete)
}

@Composable
internal fun MonthlyReturnsContent(
    current: ReturnState,
    hideAmounts: Boolean,
    update: (ReturnDraft) -> Unit,
    save: (ReturnDraft) -> Unit,
    delete: (YearMonth) -> Unit,
) {
    val history = current.history
    val enabled = !current.edit.busy
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var deleting by remember { mutableStateOf<YearMonth?>(null) }
    LaunchedEffect(current.edit.done, current.edit.failed) {
        if (current.edit.done != null || current.edit.failed) list.scrollToItem(0)
    }
    LazyColumn(
        Modifier.fillMaxSize().imePadding(), state = list,
        contentPadding = PaddingValues(16.dp, 12.dp, 16.dp, 88.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text(history.product.nombre, style = MaterialTheme.typography.titleMedium)
            val notice = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            current.edit.done?.let {
                Text(stringResource(if (current.edit.deleted) R.string.pe_deleted else R.string.pe_saved, period(it)), notice)
            }
            if (current.edit.failed) Text(
                current.edit.error ?: stringResource(R.string.pe_failed), notice, color = MaterialTheme.colorScheme.error,
            )
        }
        item {
            val draft = current.draft
            val missing = history.missing
            when {
                draft != null -> ReturnForm(history, draft, hideAmounts, enabled, current.edit.error, update, save)
                missing != null -> Text(stringResource(
                    R.string.pe_missing, missing.tipo, formatDate(LocalDate.ofEpochDay(missing.fecha)),
                ))
                history.firstPurchase == null -> Text(stringResource(R.string.pe_purchase))
                else -> Text(stringResource(R.string.pe_wait))
            }
        }
        history.byYear.forEach { (year, months) ->
            item { Text(year.toString(), style = MaterialTheme.typography.titleLarge) }
            items(months, key = { it.toString() }) { month ->
                val label = period(month)
                val editLabel = stringResource(R.string.pe_edit_month, label)
                val deleteLabel = stringResource(R.string.pe_delete_month, label)
                HorizontalDivider()
                Text(monthName(month), style = MaterialTheme.typography.titleMedium)
                history.rates[month]?.let { Text(stringResource(R.string.pe_percent_value, MoneyMath.formatQuantity(it))) }
                history.totals[month]?.let {
                    Text(if (hideAmounts) stringResource(R.string.common_hidden_amount) else MoneyMath.format(it, "EUR"))
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    if (month in history.months) TextButton(
                        onClick = {
                            update(history.draft(month))
                            scope.launch { list.scrollToItem(0) }
                        },
                        enabled = enabled,
                        modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = editLabel },
                    ) { Text(stringResource(R.string.common_edit)) }
                    TextButton(
                        onClick = { deleting = month }, enabled = enabled,
                        modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = deleteLabel },
                    ) { Text(stringResource(R.string.pe_delete)) }
                }
            }
        }
    }
    deleting?.let { month ->
        ConfirmDialog(
            title = stringResource(R.string.pe_delete_month, period(month)),
            text = stringResource(R.string.pe_confirm, period(month)),
            onConfirm = { deleting = null; delete(month) },
            onDismiss = { deleting = null },
            confirmLabel = stringResource(R.string.pe_delete),
        )
    }
}

@Composable
private fun period(month: YearMonth) = stringResource(R.string.pe_period, monthName(month).lowercase(), month.year)

@Composable
private fun ReturnForm(
    history: ReturnHistory,
    draft: ReturnDraft,
    hideAmounts: Boolean,
    enabled: Boolean,
    savedError: String?,
    update: (ReturnDraft) -> Unit,
    save: (ReturnDraft) -> Unit,
) {
    val month = draft.month
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        DropdownField(
            stringResource(R.string.common_range_anio), history.years, month.year, { it.toString() },
            { year -> if (year != null) update(history.draft(history.monthInYear(month, year))) }, enabled = enabled,
        )
        DropdownField(
            stringResource(R.string.common_range_mes), history.months.filter { it.year == month.year }, month,
            { monthName(it) }, { if (it != null) update(history.draft(it)) }, enabled = enabled,
        )
        OutlinedTextField(
            draft.percentage, { update(draft.copy(percentage = it)) }, Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.pe_percent)) }, singleLine = true, enabled = enabled,
        )
        Text(stringResource(R.string.pe_total))
        OutlinedTextField(
            draft.total, { update(draft.copy(total = it)) }, Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            visualTransformation = if (hideAmounts) PasswordVisualTransformation() else VisualTransformation.None,
            label = { Text(stringResource(R.string.pe_optional)) }, singleLine = true, enabled = enabled,
        )
        Text(
            stringResource(if (history.rates.isEmpty()) R.string.pe_first else R.string.pe_hint),
            style = MaterialTheme.typography.bodyMedium,
        )
        val preview = remember(history, draft) { history.preview(draft) }
        if (draft.percentage.isNotBlank() && preview.error != null && preview.error != savedError) {
            Text(preview.error, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
        }
        if (!hideAmounts && preview.total != null && preview.unit != null) {
            Text(stringResource(R.string.pe_preview, MoneyMath.format(preview.total, "EUR"), MoneyMath.format(preview.unit, "EUR")))
            preview.estimate?.let { amount -> Text(stringResource(R.string.pe_different, MoneyMath.format(amount, "EUR"))) }
        } else if (preview.estimate != null) Text(stringResource(R.string.pe_different_hidden))
        preview.replaced.forEach {
            Text(stringResource(R.string.pe_replace, formatDate(LocalDate.parse(it.fecha))), color = MaterialTheme.colorScheme.primary)
        }
        Button(onClick = { save(draft) }, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text(stringResource(R.string.pe_save))
        }
    }
}
