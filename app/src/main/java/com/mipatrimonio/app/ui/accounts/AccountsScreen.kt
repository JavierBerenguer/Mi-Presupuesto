package com.mipatrimonio.app.ui.accounts

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mipatrimonio.app.R
import com.mipatrimonio.app.data.repository.AccountDependencies
import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.AccountBalanceRecord
import com.mipatrimonio.app.domain.model.AccountType
import com.mipatrimonio.app.domain.model.Currencies
import com.mipatrimonio.app.domain.model.MoneyMath
import com.mipatrimonio.app.domain.calc.AccountShare
import com.mipatrimonio.app.ui.common.AmountField
import com.mipatrimonio.app.ui.common.DropdownField
import com.mipatrimonio.app.ui.common.DateField
import com.mipatrimonio.app.ui.common.EmptyState
import com.mipatrimonio.app.ui.common.LoadingBox
import com.mipatrimonio.app.ui.common.appViewModel
import com.mipatrimonio.app.ui.common.label
import com.mipatrimonio.app.ui.components.SectionCard
import com.mipatrimonio.app.ui.components.SegmentedControl
import java.time.LocalDate

@Composable
fun AccountsScreen(
    viewModel: AccountsViewModel = appViewModel { c -> AccountsViewModel(c.ledger, c.settings, sync = c.sync) },
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var filter by remember { mutableStateOf(AccountFilter.ACTIVAS) }
    var editing by remember { mutableStateOf<Account?>(null) }
    var archiving by remember { mutableStateOf<ManagedAccount?>(null) }
    var deleting by remember { mutableStateOf<Account?>(null) }
    var creating by remember { mutableStateOf(false) }
    var editingBalance by remember { mutableStateOf<Pair<Account, AccountBalanceRecord?>?>(null) }
    var deletingBalance by remember { mutableStateOf<AccountBalanceRecord?>(null) }

    if (state.isLoading) return LoadingBox()
    val displayedError = state.error ?: state.errorResource?.let { stringResource(it) }
    val visible = filterAccounts(state.accounts, filter)
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            SegmentedControl(
                listOf(
                    stringResource(R.string.accounts_filter_active),
                    stringResource(R.string.accounts_filter_archived),
                    stringResource(R.string.accounts_filter_all),
                ),
                filter.ordinal,
                { filter = AccountFilter.entries[it] },
                modifier = Modifier.padding(16.dp),
            )
            if (state.totals.isNotEmpty()) {
                CurrencyTotals(
                    totals = state.totals,
                    hideAmounts = state.hideAmounts,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            if (visible.isEmpty()) {
                EmptyState(
                    icon = Icons.Default.AccountBalanceWallet,
                    message = stringResource(R.string.accounts_empty),
                    actionLabel = stringResource(R.string.accounts_new),
                    onAction = { creating = true; viewModel.clearError() },
                )
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 88.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(visible, key = { it.account.id }) { item ->
                        AccountRow(item, state.hideAmounts) {
                            viewModel.clearError()
                            viewModel.inspect(item.account.id)
                            editing = item.account
                        }
                    }
                }
            }
        }
        ExtendedFloatingActionButton(
            onClick = { creating = true; viewModel.clearError() },
            icon = { Icon(Icons.Default.Add, contentDescription = null) },
            text = { Text(stringResource(R.string.accounts_new)) },
            modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
        )
    }

    if (creating) AccountFormDialog(
        account = null,
        dependencies = null,
        error = displayedError,
        onDismiss = { creating = false },
        onSave = { n, t, c, b, s, i, color, liquidity, useInApp, roundUpMultiplier, share ->
            viewModel.save(null, n, t, c, b, s, i, color, liquidity, useInApp, roundUpMultiplier, share) { creating = false }
        },
    )
    editing?.let { account ->
        AccountFormDialog(
        account,
            state.dependencies[account.id],
            displayedError,
            { editing = null },
            { n, t, c, b, s, i, color, liquidity, useInApp, roundUpMultiplier, share ->
                viewModel.save(account, n, t, c, b, s, i, color, liquidity, useInApp, roundUpMultiplier, share) { editing = null }
            },
            { editing = null; archiving = state.accounts.firstOrNull { it.account.id == account.id } },
            { deleting = account },
            balanceRecords = state.balanceRecords.filter { it.accountId == account.id },
            onEditBalance = { editingBalance = account to it },
            onDeleteBalance = { deletingBalance = it },
        )
    }
    archiving?.let { item ->
        val archive = !item.account.archived
        AlertDialog(
            onDismissRequest = { archiving = null },
            title = { Text(stringResource(if (archive) R.string.accounts_archive_title else R.string.accounts_restore_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(if (archive) R.string.accounts_archive_message else R.string.accounts_restore_message, item.account.name))
                    if (archive && item.balanceMinor != 0L && item.account.currency == state.baseCurrency && item.account.shareBasisPoints > 0) Text(
                        stringResource(
                            R.string.accounts_archive_balance_message,
                            if (state.hideAmounts) stringResource(R.string.common_hidden_amount)
                            else MoneyMath.format(item.balanceMinor, item.account.currency),
                        ),
                        color = MaterialTheme.colorScheme.tertiary,
                    )
                }
            },
            confirmButton = { TextButton({ viewModel.setArchived(item.account, archive) { archiving = null } }) { Text(stringResource(if (archive) R.string.common_archive else R.string.common_restore)) } },
            dismissButton = { TextButton({ archiving = null }) { Text(stringResource(R.string.common_cancel)) } },
        )
    }
    deleting?.let { account ->
        DeleteAccountDialog(
            account,
            state.dependencies[account.id],
            { deleting = null },
            { viewModel.delete(account) { deleting = null; editing = null } },
            { deleting = null; editing = null; archiving = state.accounts.firstOrNull { it.account.id == account.id } },
        )
    }
    editingBalance?.let { (account, record) ->
        AccountBalanceDialog(
            account = account,
            record = record,
            error = displayedError,
            onDismiss = { editingBalance = null },
            onSave = { date, amount -> viewModel.saveBalance(account, record, date, amount) { editingBalance = null } },
        )
    }
    deletingBalance?.let { record ->
        AlertDialog(
            onDismissRequest = { deletingBalance = null },
            title = { Text(stringResource(R.string.accounts_delete_balance_title)) },
            text = { Text(stringResource(R.string.accounts_delete_balance_message, record.date.toString())) },
            confirmButton = { TextButton({ viewModel.deleteBalance(record); deletingBalance = null }) { Text(stringResource(R.string.common_delete)) } },
            dismissButton = { TextButton({ deletingBalance = null }) { Text(stringResource(R.string.common_cancel)) } },
        )
    }
}

@Composable
private fun CurrencyTotals(
    totals: List<CurrencyTotal>,
    hideAmounts: Boolean,
    modifier: Modifier = Modifier,
) {
    SectionCard(modifier.fillMaxWidth()) {
        Text(stringResource(R.string.accounts_active_totals), style = MaterialTheme.typography.titleMedium)
        totals.forEach { total ->
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(total.currency)
                Text(
                    if (hideAmounts) stringResource(R.string.common_hidden_amount)
                    else MoneyMath.format(total.amountMinor, total.currency),
                    style = MaterialTheme.typography.titleMedium,
                )
            }
        }
    }
}

@Composable
private fun AccountRow(item: ManagedAccount, hidden: Boolean, onClick: () -> Unit) {
    SectionCard(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(item.account.name, style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.accounts_details, item.account.type.label(), item.account.currency))
                Text(if (hidden) stringResource(R.string.common_hidden_amount) else MoneyMath.format(item.balanceMinor, item.account.currency))
                if (item.account.shareBasisPoints == 0) Text(
                    stringResource(R.string.accounts_share_excluded), style = MaterialTheme.typography.bodySmall,
                ) else if (item.account.shareBasisPoints != AccountShare.FULL) Text(
                    if (hidden) stringResource(
                        R.string.accounts_share_hidden, formatSharePercentage(item.account.shareBasisPoints),
                    ) else stringResource(
                        R.string.accounts_share,
                        formatSharePercentage(item.account.shareBasisPoints),
                        MoneyMath.format(
                            AccountShare.applyShare(item.balanceMinor, item.account.shareBasisPoints),
                            item.account.currency,
                        ),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
                if (item.roundUpPendingMinor > 0L) Text(
                    if (hidden) stringResource(R.string.accounts_round_up_pending_hidden)
                    else stringResource(R.string.accounts_round_up_pending, MoneyMath.format(item.roundUpPendingMinor, item.account.currency)),
                    style = MaterialTheme.typography.bodySmall,
                )
                if (item.account.roundUpLastEstimatedMinor != null && item.account.roundUpLastRealMinor != null) Text(
                    if (hidden) stringResource(R.string.accounts_round_up_last_hidden)
                    else stringResource(
                        R.string.accounts_round_up_last,
                        MoneyMath.format(item.account.roundUpLastEstimatedMinor, item.account.currency),
                        MoneyMath.format(item.account.roundUpLastRealMinor, item.account.currency),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(stringResource(if (item.account.archived) R.string.accounts_status_archived else R.string.accounts_status_active), style = MaterialTheme.typography.labelMedium)
                if (!item.account.useInApp) Text(
                    stringResource(R.string.accounts_registered_balance, item.balanceDate?.toString().orEmpty()),
                    style = MaterialTheme.typography.bodySmall,
                )
                if (item.account.archived && item.balanceMinor != 0L) Text(stringResource(R.string.accounts_archived_balance_warning), color = MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.bodySmall)
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, stringResource(R.string.accounts_edit_description, item.account.name))
        }
    }
}

@Composable
private fun AccountFormDialog(
    account: Account?,
    dependencies: AccountDependencies?,
    error: String?,
    onDismiss: () -> Unit,
    onSave: (String, AccountType, String, String, String, String, Int?, Boolean, Boolean, Int, String) -> Unit,
    onArchive: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
    balanceRecords: List<AccountBalanceRecord> = emptyList(),
    onEditBalance: ((AccountBalanceRecord?) -> Unit)? = null,
    onDeleteBalance: ((AccountBalanceRecord) -> Unit)? = null,
) {
    var name by remember(account?.id) { mutableStateOf(account?.name.orEmpty()) }
    var type by remember(account?.id) { mutableStateOf(account?.type ?: AccountType.CORRIENTE) }
    var currency by remember(account?.id) { mutableStateOf(account?.currency ?: Currencies.EUR) }
    var balance by remember(account?.id) { mutableStateOf(account?.let { MoneyMath.toDecimal(it.initialBalanceMinor, it.currency).toPlainString() }.orEmpty()) }
    var shortName by remember(account?.id) { mutableStateOf(account?.shortName.orEmpty()) }
    var institution by remember(account?.id) { mutableStateOf(account?.institution.orEmpty()) }
    var color by remember(account?.id) { mutableStateOf(account?.color) }
    var liquidity by remember(account?.id) { mutableStateOf(account?.liquidity ?: true) }
    var useInApp by remember(account?.id) { mutableStateOf(account?.useInApp ?: true) }
    var roundUpMultiplier by remember(account?.id) { mutableStateOf(account?.roundUpMultiplier ?: 0) }
    var share by remember(account?.id) { mutableStateOf(formatSharePercentage(account?.shareBasisPoints ?: AccountShare.FULL)) }
    val currencyEnabled = account == null || dependencies?.hasHistory == false
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (account == null) R.string.accounts_new else R.string.accounts_edit)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text(stringResource(R.string.accounts_name)) }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(shortName, { shortName = it }, label = { Text(stringResource(R.string.accounts_short_name)) }, modifier = Modifier.fillMaxWidth())
                DropdownField(
                    stringResource(R.string.accounts_type),
                    AccountType.entries,
                    type,
                    { it.label() },
                    { selected -> selected?.let { type = it } },
                )
                DropdownField(stringResource(R.string.accounts_currency), Currencies.comunes, currency, { it }, { it?.let { selected -> currency = selected } }, enabled = currencyEnabled)
                OutlinedTextField(institution, { institution = it }, label = { Text(stringResource(R.string.accounts_institution)) }, modifier = Modifier.fillMaxWidth())
                DropdownField(stringResource(R.string.accounts_color), (1..12).toList(), color, { it.toString() }, { color = it }, noneLabel = stringResource(R.string.accounts_no_color))
                if (account != null && !currencyEnabled) Text(stringResource(R.string.accounts_currency_locked), style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(liquidity, { liquidity = it })
                    Text(stringResource(R.string.accounts_liquidity))
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(useInApp, { useInApp = it })
                    Text(stringResource(R.string.accounts_use_in_app))
                }
                Text(stringResource(R.string.accounts_use_in_app_help), style = MaterialTheme.typography.bodySmall)
                DropdownField(
                    stringResource(R.string.accounts_round_up),
                    listOf(0, 1, 2, 3, 5, 10),
                    roundUpMultiplier,
                    { if (it == 0) stringResource(R.string.accounts_round_up_disabled) else stringResource(R.string.accounts_round_up_multiplier, it) },
                    { selected -> selected?.let { roundUpMultiplier = it } },
                )
                Text(stringResource(R.string.accounts_round_up_help), style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(
                    value = share,
                    onValueChange = { share = it },
                    label = { Text(stringResource(R.string.accounts_share_label)) },
                    suffix = { Text(stringResource(R.string.accounts_share_suffix)) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                )
                Text(stringResource(R.string.accounts_share_retroactive), style = MaterialTheme.typography.bodySmall)
                if (useInApp) AmountField(stringResource(R.string.accounts_initial_balance), balance, { balance = it }, suffix = currency)
                if (account != null && !account.useInApp) {
                    TextButton({ onEditBalance?.invoke(null) }) { Text(stringResource(R.string.accounts_update_balance)) }
                    Text(stringResource(R.string.accounts_balance_history), style = MaterialTheme.typography.titleSmall)
                    balanceRecords.filter { it.deletedAt == null }.sortedByDescending { it.date }.forEach { record ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.accounts_balance_row, record.date.toString(), MoneyMath.format(record.balanceMinor, account.currency)))
                            Row {
                                TextButton({ onEditBalance?.invoke(record) }) { Text(stringResource(R.string.common_edit)) }
                                TextButton({ onDeleteBalance?.invoke(record) }) { Text(stringResource(R.string.common_delete)) }
                            }
                        }
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (account != null) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = onArchive ?: {}) { Text(stringResource(if (account.archived) R.string.common_restore else R.string.common_archive)) }
                    TextButton(onClick = onDelete ?: {}) { Text(stringResource(R.string.common_delete), color = MaterialTheme.colorScheme.error) }
                }
            }
        },
        confirmButton = {
            TextButton({ onSave(name, type, currency, balance, shortName, institution, color, liquidity, useInApp, roundUpMultiplier, share) }) {
                Text(stringResource(R.string.common_save))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } },
    )
}

@Composable
private fun AccountBalanceDialog(
    account: Account,
    record: AccountBalanceRecord?,
    error: String?,
    onDismiss: () -> Unit,
    onSave: (LocalDate, String) -> Unit,
) {
    var date by remember(record?.id) { mutableStateOf(record?.date ?: LocalDate.now()) }
    var amount by remember(record?.id) {
        mutableStateOf(record?.let { MoneyMath.toDecimal(it.balanceMinor, account.currency).toPlainString() }.orEmpty())
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.accounts_update_balance)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                DateField(stringResource(R.string.accounts_balance_date), date, { date = it })
                AmountField(stringResource(R.string.accounts_balance_amount), amount, { amount = it }, suffix = account.currency)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = { TextButton({ onSave(date, amount) }) { Text(stringResource(R.string.common_save)) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.common_cancel)) } },
    )
}

@Composable
private fun DeleteAccountDialog(
    account: Account,
    dependencies: AccountDependencies?,
    onDismiss: () -> Unit,
    onDelete: () -> Unit,
    onArchive: () -> Unit,
) {
    val canDelete = dependencies?.canDelete == true
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.accounts_delete_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(if (canDelete) R.string.accounts_delete_message else R.string.accounts_delete_blocked, account.name))
                dependencies?.let {
                    if (!it.canDelete) {
                        Text(stringResource(R.string.accounts_dependency_transactions, it.transactions))
                        Text(stringResource(R.string.accounts_dependency_transfers, it.transfers))
                        Text(stringResource(R.string.accounts_dependency_apps, it.notificationApps))
                        Text(stringResource(R.string.accounts_dependency_liquidity, it.liquidityMovements))
                    }
                } ?: Text(stringResource(R.string.accounts_loading_dependencies))
            }
        },
        confirmButton = {
            if (canDelete) TextButton(onClick = onDelete) { Text(stringResource(R.string.common_delete)) }
            else if (dependencies != null && !account.archived) TextButton(onClick = onArchive) { Text(stringResource(R.string.common_archive)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } },
    )
}
