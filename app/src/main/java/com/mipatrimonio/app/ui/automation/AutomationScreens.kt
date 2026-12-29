package com.mipatrimonio.app.ui.automation

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.core.content.ContextCompat
import com.mipatrimonio.app.MainActivity
import com.mipatrimonio.app.R
import com.mipatrimonio.app.ui.common.LocalOnly
import com.mipatrimonio.app.data.repository.MerchantUsingStructureDefaults
import com.mipatrimonio.app.data.db.SyncProductoEntity
import com.mipatrimonio.app.domain.model.Category
import com.mipatrimonio.app.domain.model.MoneyMath
import com.mipatrimonio.app.domain.notifications.NotificationDefaults
import com.mipatrimonio.app.domain.notifications.NotificationDirection
import com.mipatrimonio.app.domain.notifications.NotificationPreview
import com.mipatrimonio.app.domain.notifications.NotificationRecord
import com.mipatrimonio.app.domain.notifications.NotificationRecordStatus
import com.mipatrimonio.app.domain.notifications.NotificationRuleValues
import com.mipatrimonio.app.domain.notifications.NotificationStructure
import com.mipatrimonio.app.domain.notifications.NotificationTarget
import com.mipatrimonio.app.domain.notifications.NotificationTemplateMatcher
import com.mipatrimonio.app.domain.notifications.isInvestment
import com.mipatrimonio.app.domain.notifications.ProposalKind
import com.mipatrimonio.app.ui.common.ConfirmDialog
import com.mipatrimonio.app.ui.common.DropdownField
import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.notifications.TransferAccountProblem
import com.mipatrimonio.app.domain.notifications.transferAccountProblem
import com.mipatrimonio.app.domain.notifications.transferRoute
import com.mipatrimonio.app.ui.common.CategoryIconBadge
import com.mipatrimonio.app.ui.common.EmptyState
import com.mipatrimonio.app.ui.common.LoadingBox
import com.mipatrimonio.app.ui.components.SectionCard
import com.mipatrimonio.app.ui.common.appViewModel
import com.mipatrimonio.app.ui.common.formatDate
import com.mipatrimonio.app.ui.movements.CategoryPickerScreen
import java.time.Instant
import java.time.ZoneId

private enum class AutomationTab { PENDING, NEW_MERCHANTS, STRUCTURES, ARCHIVED }

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AutomationScreen(
    initialTab: String? = null,
    permissionAlreadyRequested: Boolean = false,
    onPermissionRequested: () -> Unit = {},
    onTeach: (String) -> Unit,
    onConfigureRule: (String) -> Unit,
    onOpenStructure: (String) -> Unit,
    onOpenNotificationSettings: () -> Unit,
    viewModel: PendingAutomationViewModel = appViewModel {
        PendingAutomationViewModel(it.notifications, it.settings, it.ledger, it.pendingAutomationNotifier::cancel)
    },
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(viewModel) { viewModel.reprocess() }
    val context = LocalContext.current
    var permissionGranted by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < 33 ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED,
        )
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        permissionGranted = it
    }
    LaunchedEffect(state.alertsEnabled, permissionAlreadyRequested, permissionGranted) {
        if (!state.isLoading && Build.VERSION.SDK_INT >= 33 && state.alertsEnabled &&
            !permissionGranted && !permissionAlreadyRequested
        ) {
            onPermissionRequested()
            permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    val startingTab = if (initialTab == MainActivity.TAB_NEW_MERCHANTS) AutomationTab.NEW_MERCHANTS else AutomationTab.PENDING
    var tab by rememberSaveable(initialTab) { mutableStateOf(startingTab) }
    var archiveId by rememberSaveable { mutableStateOf<String?>(null) }
    var discardId by rememberSaveable { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.auto_alert_preference), Modifier.weight(1f))
            Switch(
                checked = state.alertsEnabled,
                onCheckedChange = viewModel::setAlertsEnabled,
                enabled = !state.isLoading,
            )
        }
        if (Build.VERSION.SDK_INT >= 33 && state.alertsEnabled && permissionAlreadyRequested && !permissionGranted) {
            Text(
                stringResource(R.string.auto_alert_permission_denied),
                modifier = Modifier.padding(horizontal = 16.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        FlowRow(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = tab == AutomationTab.PENDING,
                onClick = { tab = AutomationTab.PENDING },
                label = { Text(stringResource(R.string.auto_pending_tab, state.count)) },
            )
            FilterChip(
                selected = tab == AutomationTab.NEW_MERCHANTS,
                onClick = { tab = AutomationTab.NEW_MERCHANTS },
                label = { Text(stringResource(R.string.auto_new_merchants_tab, state.newMerchantCount)) },
            )
            FilterChip(
                selected = tab == AutomationTab.STRUCTURES,
                onClick = { tab = AutomationTab.STRUCTURES },
                label = { Text(stringResource(R.string.auto_structures_tab)) },
            )
            FilterChip(
                selected = tab == AutomationTab.ARCHIVED,
                onClick = { tab = AutomationTab.ARCHIVED },
                label = { Text(stringResource(R.string.auto_archived_tab, state.archived.size)) },
            )
        }
        when (tab) {
            AutomationTab.PENDING -> PendingContent(
                state = state,
                onTeach = onTeach,
                onConfigureRule = onConfigureRule,
                onOpenNotificationSettings = onOpenNotificationSettings,
                onArchive = { archiveId = it },
                onDiscard = { discardId = it },
            )
            AutomationTab.NEW_MERCHANTS -> NewMerchantsContent(
                state = state,
                onConfigureRule = onConfigureRule,
                onAlwaysUseStructureDefaults = viewModel::alwaysUseStructureDefaults,
            )
            AutomationTab.ARCHIVED -> ArchivedContent(state, viewModel::restore)
            AutomationTab.STRUCTURES -> StructuresScreen(onOpenStructure = onOpenStructure)
        }
    }
    archiveId?.let { id ->
        ConfirmDialog(
            title = stringResource(R.string.auto_archive),
            text = stringResource(R.string.auto_archive_message),
            confirmLabel = stringResource(R.string.auto_archive),
            onConfirm = { viewModel.archive(id); archiveId = null },
            onDismiss = { archiveId = null },
        )
    }
    discardId?.let { id ->
        ConfirmDialog(
            title = stringResource(R.string.auto_discard_title),
            text = stringResource(R.string.auto_discard_message),
            confirmLabel = stringResource(R.string.notif_discard),
            onConfirm = { viewModel.discard(id); discardId = null },
            onDismiss = { discardId = null },
        )
    }
}

@Composable
private fun NewMerchantsContent(
    state: PendingAutomationUiState,
    onConfigureRule: (String) -> Unit,
    onAlwaysUseStructureDefaults: (String) -> Unit,
) {
    if (state.isLoading) { LoadingBox(); return }
    if (state.newMerchants.isEmpty()) {
        EmptyState(Icons.Filled.Notifications, stringResource(R.string.auto_no_new_merchants))
        return
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, top = 0.dp, end = 16.dp, bottom = 88.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(state.newMerchants, key = { "${it.structureId}:${it.variableKey}" }) { merchant ->
            NewMerchantCard(merchant, onConfigureRule, onAlwaysUseStructureDefaults)
        }
        state.errorMessage?.let { item { ErrorText(it) } }
    }
}

@Composable
private fun NewMerchantCard(
    merchant: MerchantUsingStructureDefaults,
    onConfigureRule: (String) -> Unit,
    onAlwaysUseStructureDefaults: (String) -> Unit,
) {
    Card(Modifier.fillMaxWidth(), border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(merchant.variableText, fontWeight = FontWeight.Bold)
            Text(stringResource(R.string.auto_merchant_structure, merchant.structureName, merchant.packageName))
            Text(pluralStringResource(R.plurals.auto_general_transaction_count, merchant.transactionCount, merchant.transactionCount))
            Text(
                stringResource(
                    R.string.auto_latest_transaction,
                    formatDate(Instant.ofEpochMilli(merchant.latestPostedAt).atZone(ZoneId.systemDefault()).toLocalDate()),
                    MoneyMath.format(merchant.latestAmountMinor, merchant.currency),
                ),
            )
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { onConfigureRule(merchant.recordId) }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.auto_configure_merchant))
                }
                OutlinedButton(onClick = { onAlwaysUseStructureDefaults(merchant.recordId) }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.auto_always_use_general))
                }
            }
        }
    }
}

@Composable
private fun ArchivedContent(state: PendingAutomationUiState, restore: (String) -> Unit) {
    if (state.isLoading) { LoadingBox(); return }
    if (state.archived.isEmpty()) {
        EmptyState(Icons.Filled.Notifications, stringResource(R.string.auto_no_archived))
        return
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 88.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        state.errorMessage?.let { item { ErrorText(it) } }
        items(state.archived, key = NotificationRecord::id) { record ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(record.packageName, fontWeight = FontWeight.Bold)
                    Text(formatDate(Instant.ofEpochMilli(record.postedAt).atZone(ZoneId.systemDefault()).toLocalDate()))
                    Text(record.text)
                    TextButton(onClick = { restore(record.id) }) { Text(stringResource(R.string.auto_restore)) }
                }
            }
        }
    }
}

@Composable
private fun PendingContent(
    state: PendingAutomationUiState,
    onTeach: (String) -> Unit,
    onConfigureRule: (String) -> Unit,
    onOpenNotificationSettings: () -> Unit,
    onDiscard: (String) -> Unit,
    onArchive: (String) -> Unit,
) {
    if (state.isLoading) { LoadingBox(); return }
    if (state.records.isEmpty()) { EmptyState(Icons.Filled.Notifications, stringResource(R.string.auto_no_pending)); return }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, top = 0.dp, end = 16.dp, bottom = 88.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(state.records, key = NotificationRecord::id) { record ->
            PendingCard(record, record.structureId?.let { state.structures[it] }, onTeach, onConfigureRule,
                onOpenNotificationSettings, onDiscard, onArchive, state.transferProblems[record.id])
        }
        state.errorMessage?.let { item { ErrorText(it) } }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PendingCard(
    record: NotificationRecord,
    structure: NotificationStructure?,
    onTeach: (String) -> Unit,
    onConfigureRule: (String) -> Unit,
    onOpenNotificationSettings: () -> Unit,
    onDiscard: (String) -> Unit,
    onArchive: (String) -> Unit,
    transferProblem: TransferAccountProblem?,
) {
    Card(Modifier.fillMaxWidth(), border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(record.packageName, fontWeight = FontWeight.Bold)
            Text(formatDate(Instant.ofEpochMilli(record.postedAt).atZone(ZoneId.systemDefault()).toLocalDate()))
            Text(highlightAmount(record, structure), style = MaterialTheme.typography.bodyMedium)
            if (structure?.target == NotificationTarget.TRANSFERENCIA && transferProblem != null) {
                Text(stringResource(transferProblem.messageResource()))
                Button(onClick = { onConfigureRule(record.id) }) { Text(stringResource(R.string.auto_edit_rule)) }
                TextButton(onClick = { onDiscard(record.id) }) { Text(stringResource(R.string.notif_discard)) }
            } else if (record.status == NotificationRecordStatus.PENDIENTE_CUENTA ||
                record.status == NotificationRecordStatus.PENDIENTE_SINCRONIZACION
            ) {
                Text(stringResource(when {
                    record.status == NotificationRecordStatus.PENDIENTE_CUENTA -> R.string.auto_account_needed
                    LocalOnly.current -> R.string.auto_purchase_choose_product
                    else -> R.string.auto_sync_needed
                }))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onOpenNotificationSettings) { Text(stringResource(R.string.aj_bank_notifications)) }
                    if (record.structureId == null) {
                        TextButton(onClick = { onArchive(record.id) }) { Text(stringResource(R.string.auto_archive)) }
                    }
                    TextButton(onClick = { onDiscard(record.id) }) { Text(stringResource(R.string.notif_discard)) }
                }
            } else {
                if (record.status == NotificationRecordStatus.PENDIENTE_REGLA) {
                    val positive = structure?.target == NotificationTarget.COMPRA &&
                        matchedAmount(record, structure)?.hasExplicitPlus == true
                    Text(stringResource(if (positive) R.string.auto_purchase_positive else R.string.auto_purchase_choose_product))
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        if (record.status == NotificationRecordStatus.PENDIENTE_REGLA) onConfigureRule(record.id)
                        else onTeach(record.id)
                    }) {
                        Text(stringResource(if (record.status == NotificationRecordStatus.PENDIENTE_REGLA) R.string.auto_choose_product else R.string.auto_teach))
                    }
                    if (record.structureId == null) {
                        TextButton(onClick = { onArchive(record.id) }) { Text(stringResource(R.string.auto_archive)) }
                    }
                    TextButton(onClick = { onDiscard(record.id) }) { Text(stringResource(R.string.notif_discard)) }
                }
            }
        }
    }
}

private fun matchedAmount(record: NotificationRecord, structure: NotificationStructure?) =
    structure?.let { NotificationTemplateMatcher.match(it.template, record.text)?.amount }
        ?: com.mipatrimonio.app.domain.notifications.NotificationAmountRecognizer.first(record.text)

private fun highlightAmount(record: NotificationRecord, structure: NotificationStructure?): AnnotatedString {
    val amount = matchedAmount(record, structure)
    return AnnotatedString.Builder(record.text).apply {
        amount?.range?.let { addStyle(SpanStyle(fontWeight = FontWeight.Bold), it.first, it.last + 1) }
    }.toAnnotatedString()
}

@Composable
fun TeachStructureScreen(
    recordId: String,
    onDone: () -> Unit,
    viewModel: TeachStructureViewModel = appViewModel { TeachStructureViewModel(recordId, it.notifications, it.ledger, it.sync) },
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    if (state.isLoading) { LoadingBox(); return }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 88.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item { WordSelector(state, viewModel::selectMode, viewModel::selectWord, viewModel::clearSelection) }
        item {
            OutlinedTextField(
                value = state.editor.name,
                onValueChange = viewModel::setName,
                label = { Text(stringResource(R.string.auto_operation_type)) },
                modifier = Modifier.fillMaxWidth(),
            )
            if (state.suggestedNames.isNotEmpty()) {
                Text(stringResource(R.string.auto_used_types), style = MaterialTheme.typography.bodySmall)
                state.suggestedNames.forEach { name -> TextButton(onClick = { viewModel.setName(name) }) { Text(name) } }
            }
        }
        item { TargetField(state.editor.target, viewModel::setTarget) }
        if (state.editor.target == NotificationTarget.APUNTE) item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(state.editor.generatesRoundUp, viewModel::setGeneratesRoundUp)
                Text(stringResource(R.string.auto_generates_round_up))
            }
        }
        if (state.editor.target == NotificationTarget.COMPRA) item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(state.editor.isRoundUpInvestment, viewModel::setIsRoundUpInvestment)
                Text(stringResource(R.string.auto_is_round_up_investment))
            }
        }
        if (state.editor.target == NotificationTarget.DIVIDENDO) item {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(state.editor.reinvestsDividend, viewModel::setReinvestsDividend)
                    Text(stringResource(R.string.auto_reinvests_dividend))
                }
                Text(stringResource(R.string.auto_reinvests_dividend_help), style = MaterialTheme.typography.bodySmall)
            }
        }
        if (!state.editor.target.isInvestment) item {
            DirectionField(state.editor.direction.value, state.editor.target, viewModel::setDirection)
        }
        if (state.editor.target.isInvestment) {
            item {
                val products = selectableInvestmentProducts(
                    state.products, state.editor.target, state.editor.reinvestsDividend,
                )
                ProductField(
                    products,
                    state.editor.defaults.defaultProductId,
                    stringResource(R.string.auto_default_product),
                    stringResource(R.string.auto_choose_product),
                ) { productId -> viewModel.setDefaults(state.editor.defaults.copy(defaultProductId = productId)) }
                ProductField(
                    products,
                    state.editor.ruleValues.productId,
                    stringResource(R.string.auto_rule_product),
                    stringResource(R.string.auto_use_default_product),
                ) { productId -> viewModel.setRuleValues(state.editor.ruleValues.copy(productId = productId)) }
                PurchaseAvailabilityText(state.purchaseAvailability)
            }
        }
        if (!state.editor.target.isInvestment) item {
            ValuesEditor(
                title = stringResource(R.string.auto_structure_values),
                explanation = stringResource(R.string.auto_structure_explanation, state.editor.name.ifBlank { stringResource(R.string.auto_this_operation) }),
                titleValue = state.editor.defaults.title.orEmpty(),
                detailValue = state.editor.defaults.detail.orEmpty(),
                categoryId = state.editor.defaults.categoryId,
                categories = state.categories,
                onChange = { title, detail, category -> viewModel.setDefaults(NotificationDefaults(title, detail, category)) },
            )
        }
        if (state.editor.target == NotificationTarget.TRANSFERENCIA) item {
            TransferAccountField(state.accounts, state.editor.ruleValues.transferAccountId) {
                viewModel.setRuleValues(state.editor.ruleValues.copy(transferAccountId = it))
            }
        }
        if (!state.editor.target.isInvestment) item {
            ValuesEditor(
                title = stringResource(R.string.auto_rule_values),
                explanation = ruleExplanation(state.preview?.variableText.orEmpty()),
                titleValue = state.editor.ruleValues.title.orEmpty(),
                detailValue = state.editor.ruleValues.detail.orEmpty(),
                categoryId = state.editor.ruleValues.categoryId,
                categories = state.categories,
                onChange = { title, detail, category ->
                    viewModel.setRuleValues(state.editor.ruleValues.copy(title = title, detail = detail, categoryId = category))
                },
            )
        }
        item { PreviewCard(state.preview, state.account, state.date?.let(::formatDate), state.categories,
            state.products, state.editor.reinvestsDividend, state.accounts, state.editor.ruleValues) }
        state.validationError?.let { item { ErrorText(stringResource(it.messageResource())) } }
        state.errorMessage?.let { item { ErrorText(it) } }
        item {
            Button(onClick = viewModel::save, enabled = state.canSave, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text(stringResource(R.string.common_save))
            }
        }
        state.savedAdditionalCount?.let { count ->
            item {
                Text(stringResource(R.string.auto_saved_count, count))
                Button(onClick = onDone) { Text(stringResource(R.string.auto_done)) }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WordSelector(
    state: TeachStructureUiState,
    selectMode: (SelectionMode) -> Unit,
    selectWord: (Int) -> Unit,
    clearSelection: (SelectionMode) -> Unit,
) {
    SectionCard(title = stringResource(R.string.auto_mark_text)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(state.editor.mode == SelectionMode.KEY, { selectMode(SelectionMode.KEY) },
                label = { Text(stringResource(R.string.auto_mark_key)) })
            FilterChip(state.editor.mode == SelectionMode.VARIABLE, { selectMode(SelectionMode.VARIABLE) },
                label = { Text(stringResource(R.string.auto_mark_variable)) })
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            state.tokens.forEach { token ->
                val isAmount = rangesOverlap(token.range, state.amountRange)
                val isOtherAmount = !isAmount && state.amounts.any { rangesOverlap(token.range, it) }
                val isKey = rangesOverlap(token.range, state.keyRange)
                val isVariable = rangesOverlap(token.range, state.variableRange)
                val mark = when {
                    isAmount -> R.string.auto_mark_amount; isOtherAmount -> R.string.auto_mark_other_amount
                    isKey -> R.string.auto_marked_key; isVariable -> R.string.auto_marked_variable; else -> R.string.auto_unmarked
                }
                val description = tokenDescription(token.text, mark)
                val shape = RoundedCornerShape(8.dp)
                Text(
                    token.text,
                    modifier = Modifier.heightIn(min = 48.dp).background(
                        when { isAmount -> MaterialTheme.colorScheme.tertiaryContainer; isKey -> MaterialTheme.colorScheme.primaryContainer
                            isVariable -> MaterialTheme.colorScheme.secondaryContainer; else -> Color.Transparent }, shape,
                    ).then(if (isOtherAmount) Modifier.border(1.dp, MaterialTheme.colorScheme.tertiary, shape) else Modifier)
                        .clickable(enabled = !isAmount) { selectWord(token.index) }.padding(horizontal = 10.dp, vertical = 9.dp)
                        .semantics { contentDescription = description },
                )
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { clearSelection(SelectionMode.KEY) }) { Text(stringResource(R.string.auto_redo_key)) }
            TextButton(onClick = { clearSelection(SelectionMode.VARIABLE) }) { Text(stringResource(R.string.auto_redo_variable)) }
        }
        Text(stringResource(R.string.auto_selection_help), style = MaterialTheme.typography.bodySmall)
        if (state.multiAccount) Text(stringResource(R.string.auto_multi_help), style = MaterialTheme.typography.bodySmall)
        if (state.hasSeveralAmounts) Text(stringResource(R.string.auto_several_amounts_help), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun tokenDescription(word: String, mark: Int): String = stringResource(R.string.auto_word_description, word, stringResource(mark))

@Composable
fun ConfigureRuleScreen(
    recordId: String,
    onDone: () -> Unit,
    viewModel: ConfigureRuleViewModel = appViewModel { ConfigureRuleViewModel(recordId, it.notifications, it.ledger, it.sync) },
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    if (state.isLoading) { LoadingBox(); return }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 88.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            SectionCard(title = stringResource(R.string.auto_recognized_structure)) {
                Text(state.structure?.name.orEmpty(), fontWeight = FontWeight.Bold)
                Text(stringResource(R.string.auto_captured_variable, state.record?.variableText.orEmpty()))
            }
        }
        item { TargetField(state.structure?.target ?: NotificationTarget.APUNTE, {}, enabled = false) }
        val target = state.structure?.target ?: NotificationTarget.APUNTE
        if (target == NotificationTarget.TRANSFERENCIA) item {
            TransferAccountField(state.accounts, state.values.transferAccountId) {
                viewModel.setValues(state.values.copy(transferAccountId = it))
            }
        }
        if (!target.isInvestment) item {
            ValuesEditor(
                title = stringResource(R.string.auto_rule_values),
                explanation = ruleExplanation(state.record?.variableText.orEmpty()),
                titleValue = state.values.title.orEmpty(), detailValue = state.values.detail.orEmpty(),
                categoryId = state.values.categoryId, categories = state.categories,
                onChange = { title, detail, category ->
                    viewModel.setValues(state.values.copy(title = title, detail = detail, categoryId = category))
                },
            )
        }
        if (target.isInvestment) item {
            ProductField(
                selectableInvestmentProducts(state.products, target, state.structure?.reinvestsDividend == true),
                state.values.productId,
                stringResource(R.string.auto_rule_product),
                stringResource(R.string.auto_use_default_product),
            ) { viewModel.setValues(state.values.copy(productId = it)) }
            PurchaseAvailabilityText(state.purchaseAvailability)
        }
        item { PreviewCard(state.preview, state.account,
            state.record?.postedAt?.let { formatDate(Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).toLocalDate()) },
            state.categories, state.products, state.structure?.reinvestsDividend == true, state.accounts, state.values) }
        state.errorMessage?.let { item { ErrorText(it) } }
        item { Button(onClick = viewModel::save, enabled = state.canSave, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(R.string.common_save)) } }
        state.savedAdditionalCount?.let { count -> item {
            Text(stringResource(R.string.auto_saved_count, count))
            if (state.entryNotConverted) ErrorText(stringResource(R.string.auto_transfer_not_converted))
            Button(onClick = onDone) { Text(stringResource(R.string.auto_done)) }
        } }
    }
}

@Composable
internal fun DirectionField(selected: NotificationDirection, target: NotificationTarget, onSelected: (NotificationDirection) -> Unit) {
    ChoiceButtons(
        label = stringResource(R.string.auto_direction), options = NotificationDirection.entries,
        selected = selected, optionLabel = { directionLabel(it, target == NotificationTarget.TRANSFERENCIA) }, onSelected = onSelected,
    )
}

@Composable
internal fun TargetField(selected: NotificationTarget, onSelected: (NotificationTarget) -> Unit, enabled: Boolean = true) {
    ChoiceButtons(
        label = stringResource(R.string.auto_target), options = NotificationTarget.entries, selected = selected,
        optionLabel = { stringResource(when (it) {
            NotificationTarget.APUNTE -> R.string.auto_target_entry
            NotificationTarget.TRANSFERENCIA -> R.string.auto_target_transfer
            NotificationTarget.COMPRA -> R.string.auto_target_purchase
            NotificationTarget.DIVIDENDO -> R.string.auto_target_dividend
        }) },
        onSelected = onSelected, enabled = enabled,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> ChoiceButtons(
    label: String, options: List<T>, selected: T, optionLabel: @Composable (T) -> String,
    onSelected: (T) -> Unit, enabled: Boolean = true,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            options.forEach { option ->
                FilterChip(
                    selected = option == selected,
                    onClick = { onSelected(option) },
                    enabled = enabled,
                    label = { Text(optionLabel(option)) },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }
        }
    }
}

@Composable
internal fun ProductField(
    products: List<SyncProductoEntity>,
    productId: String?,
    label: String,
    noneLabel: String? = null,
    frequent: List<SyncProductoEntity> = emptyList(),
    onSelected: (String?) -> Unit,
) {
    var showPicker by rememberSaveable { mutableStateOf(false) }
    val selected = products.find { it.id == productId }
    Box(Modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = selected?.nombre ?: noneLabel.orEmpty(), onValueChange = {}, readOnly = true,
            label = { Text(label) },
            trailingIcon = { Icon(Icons.Outlined.ChevronRight, contentDescription = null) },
            modifier = Modifier.fillMaxWidth(),
        )
        Box(
            Modifier.matchParentSize().clickable(role = Role.Button) { showPicker = true }
                .semantics { contentDescription = label },
        )
    }
    if (showPicker) {
        Dialog(onDismissRequest = { showPicker = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(Modifier.fillMaxSize()) {
                ProductPickerScreen(
                    // Los frecuentes nunca pueden ampliar la lista admitida para este campo.
                    products = products, frequent = frequent.filter { item -> products.any { it.id == item.id } }, selectedId = selected?.id, noneLabel = noneLabel,
                    onSelected = { onSelected(it); showPicker = false }, onBack = { showPicker = false },
                )
            }
        }
    }
}

@Composable
private fun PurchaseAvailabilityText(value: PurchaseAvailability) {
    if (value == PurchaseAvailability.AVAILABLE || (value == PurchaseAvailability.NO_SESSION && LocalOnly.current)) return
    ErrorText(stringResource(when (value) {
        PurchaseAvailability.NO_SESSION -> R.string.auto_purchase_no_session
        PurchaseAvailability.NO_PRODUCTS -> if (LocalOnly.current) R.string.local_sections_no_products else R.string.auto_purchase_no_products
        PurchaseAvailability.PRODUCT_REQUIRED -> R.string.auto_purchase_choose_product
        PurchaseAvailability.AVAILABLE -> R.string.auto_purchase_choose_product
    }))
}

@Composable
private fun directionLabel(value: NotificationDirection, transfer: Boolean): String = stringResource(when (value) {
    NotificationDirection.SEGUN_SIGNO -> if (transfer) R.string.auto_transfer_sign else R.string.auto_direction_sign
    NotificationDirection.INGRESO -> if (transfer) R.string.auto_transfer_received else R.string.auto_direction_income
    NotificationDirection.GASTO -> if (transfer) R.string.auto_transfer_sent else R.string.auto_direction_expense
})

@Composable
internal fun TransferAccountField(accounts: List<Account>, selectedId: String?, onSelected: (String?) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        DropdownField(
            label = stringResource(R.string.auto_transfer_account),
            options = accounts.filter { it.useInApp && !it.archived },
            selected = accounts.find { it.id == selectedId },
            optionLabel = { it.name },
            onSelected = { onSelected(it?.id) },
            noneLabel = stringResource(R.string.auto_transfer_none),
        )
        Text(stringResource(R.string.auto_transfer_help), style = MaterialTheme.typography.bodySmall)
    }
}

private fun TransferAccountProblem.messageResource(): Int = when (this) {
    TransferAccountProblem.MISSING -> R.string.auto_transfer_missing
    TransferAccountProblem.ARCHIVED -> R.string.auto_transfer_archived
    TransferAccountProblem.DISABLED -> R.string.auto_transfer_disabled
    TransferAccountProblem.CURRENCY -> R.string.auto_transfer_currency
    TransferAccountProblem.SAME -> R.string.auto_transfer_same
}

@Composable
internal fun ValuesEditor(
    title: String, explanation: String, titleValue: String, detailValue: String, categoryId: String?,
    categories: List<Category>, onChange: (String, String, String?) -> Unit,
) {
    var showCategoryPicker by rememberSaveable { mutableStateOf(false) }
    SectionCard(title = title) {
        Text(explanation, style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(titleValue, { onChange(it, detailValue, categoryId) }, label = { Text(stringResource(R.string.auto_title_optional)) }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(detailValue, { onChange(titleValue, it, categoryId) }, label = { Text(stringResource(R.string.auto_detail_optional)) }, modifier = Modifier.fillMaxWidth())
        AutomationCategoryField(
            categoryId = categoryId,
            categories = categories,
            onClick = { showCategoryPicker = true },
        )
    }
    if (showCategoryPicker) {
        Dialog(
            onDismissRequest = { showCategoryPicker = false },
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            Surface(Modifier.fillMaxSize()) {
                CategoryPickerScreen(
                    categories = selectableAutomationCategories(categories),
                    frequentCategories = emptyList(),
                    selectedId = categoryId,
                    onSelected = {
                        onChange(titleValue, detailValue, it)
                        showCategoryPicker = false
                    },
                    onBack = { showCategoryPicker = false },
                    onNewCategory = null,
                    excludeReserved = true,
                )
            }
        }
    }
}

@Composable
private fun AutomationCategoryField(categoryId: String?, categories: List<Category>, onClick: () -> Unit) {
    val label = stringResource(R.string.notif_category)
    val category = categories.find { it.id == categoryId }
    val value = automationCategoryLabel(category, categories, stringResource(R.string.notif_no_category))
    Box(Modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = value,
            onValueChange = {},
            readOnly = true,
            label = { Text(label) },
            leadingIcon = category?.let { selected ->
                { CategoryIconBadge(selected, categories, size = 36.dp) }
            },
            trailingIcon = { androidx.compose.material3.Icon(Icons.Outlined.ChevronRight, contentDescription = null) },
            maxLines = 2,
            modifier = Modifier.fillMaxWidth(),
        )
        Box(
            Modifier.matchParentSize().clickable(role = Role.Button, onClick = onClick)
                .semantics { contentDescription = label },
        )
    }
}

@Composable
private fun PreviewCard(
    preview: NotificationPreview?, account: Account?, date: String?, categories: List<Category>,
    products: List<SyncProductoEntity>, reinvestsDividend: Boolean,
    accounts: List<Account>, values: NotificationRuleValues,
) {
    SectionCard(title = stringResource(R.string.auto_preview)) {
        if (preview == null) Text(stringResource(R.string.auto_preview_waiting)) else if (preview.target.isInvestment) {
            Text(
                stringResource(
                    if (preview.target == NotificationTarget.DIVIDENDO && reinvestsDividend) R.string.auto_reinvested_dividend_preview
                    else if (preview.target == NotificationTarget.DIVIDENDO) R.string.auto_dividend_preview
                    else R.string.auto_purchase_preview,
                    MoneyMath.format(preview.amountMinor, preview.currency),
                    products.find { it.id == preview.productId }?.nombre ?: stringResource(R.string.auto_product_not_selected),
                ),
            )
        } else if (preview.target == NotificationTarget.TRANSFERENCIA && values.transferAccountId != null) {
            val other = accounts.find { it.id == values.transferAccountId }
            val problem = transferAccountProblem(other, account?.id, preview.currency)
            when {
                account == null -> ErrorText(stringResource(R.string.auto_account_needed))
                problem != null -> ErrorText(stringResource(problem.messageResource()))
                other != null -> {
                    val (from, to) = transferRoute(preview.kind, account, other)
                    Text(stringResource(R.string.auto_transfer_route, from.name, to.name), fontWeight = FontWeight.Bold)
                    PreviewRow(stringResource(R.string.mov_amount), MoneyMath.format(preview.amountMinor, preview.currency))
                    PreviewRow(stringResource(R.string.mov_date), date.orEmpty())
                    PreviewRow(stringResource(R.string.mov_title), preview.description)
                    PreviewRow(stringResource(R.string.notif_category),
                        categories.find { it.id == values.categoryId }?.name ?: stringResource(R.string.notif_no_category))
                }
                else -> Unit
            }
        } else {
            PreviewRow(stringResource(R.string.notif_type), stringResource(if (preview.kind == ProposalKind.INGRESO) R.string.notif_kind_income else R.string.notif_kind_expense))
            PreviewRow(stringResource(R.string.mov_amount), MoneyMath.format(preview.amountMinor, preview.currency))
            PreviewRow(stringResource(R.string.notif_account), account?.name ?: stringResource(R.string.notif_no_linked_account))
            PreviewRow(stringResource(R.string.mov_date), date.orEmpty())
            PreviewRow(stringResource(R.string.mov_title), preview.description)
            PreviewRow(stringResource(R.string.auto_detail), preview.notes.ifBlank { stringResource(R.string.auto_not_set) })
            PreviewRow(stringResource(R.string.notif_category), categories.find { it.id == preview.categoryId }?.name ?: stringResource(R.string.notif_no_category))
        }
    }
}

@Composable private fun PreviewRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Text(label); Text(value, fontWeight = FontWeight.Bold) }
}

internal fun rememberApplicationName(context: android.content.Context, packageName: String): String = runCatching {
    val info = context.packageManager.getApplicationInfo(packageName, 0)
    context.packageManager.getApplicationLabel(info).toString()
}.getOrDefault(packageName)

@Composable
internal fun ruleExplanation(variableText: String): String = if (variableText.isBlank()) {
    stringResource(ruleExplanationResource(variableText))
} else {
    stringResource(ruleExplanationResource(variableText), variableText)
}

internal fun ruleExplanationResource(variableText: String): Int = if (variableText.isBlank()) {
    R.string.auto_rule_explanation_without_variable
} else R.string.auto_rule_explanation

@Composable internal fun ErrorText(value: String) = Text(value, color = MaterialTheme.colorScheme.error)

private fun TeachValidationError.messageResource(): Int = when (this) {
    TeachValidationError.MISSING_KEY -> R.string.auto_error_key
    TeachValidationError.MISSING_VARIABLE -> R.string.auto_error_variable
    TeachValidationError.OVERLAP -> R.string.auto_error_overlap
    TeachValidationError.MISSING_NAME -> R.string.auto_error_name
}
