package com.mipatrimonio.app.ui.automation

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.Clear
import androidx.compose.material.icons.outlined.Payments
import androidx.compose.material.icons.outlined.Savings
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mipatrimonio.app.R
import com.mipatrimonio.app.data.db.SyncProductoEntity
import com.mipatrimonio.app.domain.model.Category
import com.mipatrimonio.app.domain.notifications.NotificationDefaults
import com.mipatrimonio.app.domain.notifications.NotificationRule
import com.mipatrimonio.app.domain.notifications.NotificationStructure
import com.mipatrimonio.app.domain.notifications.NotificationTarget
import com.mipatrimonio.app.domain.notifications.isInvestment
import com.mipatrimonio.app.ui.common.ConfirmDialog
import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.ui.common.CategoryIconBadge
import com.mipatrimonio.app.ui.common.EmptyState
import com.mipatrimonio.app.ui.common.LoadingBox
import com.mipatrimonio.app.ui.common.appViewModel

@Composable
fun StructuresScreen(
    onOpenStructure: (String) -> Unit,
    viewModel: StructuresViewModel = appViewModel { StructuresViewModel(it.notifications, it.ledger, it.sync) },
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var query by rememberSaveable { mutableStateOf("") }
    if (state.isLoading) { LoadingBox(); return }
    if (state.groups.isEmpty()) { EmptyState(Icons.Filled.Tune, stringResource(R.string.auto_no_structures)); return }
    val applicationNames = state.groups.associate { group ->
        group.packageName to rememberApplicationName(context, group.packageName)
    }
    val groups = filterStructures(state.groups, query, applicationNames)
    LazyColumn(
        modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 88.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            OutlinedTextField(
                value = query, onValueChange = { query = it }, singleLine = true,
                label = { Text(stringResource(R.string.auto_search_structures)) },
                leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                trailingIcon = if (query.isNotEmpty()) {{
                    IconButton(onClick = { query = "" }) { Icon(Icons.Outlined.Clear, stringResource(R.string.auto_clear_search)) }
                }} else null,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (groups.isEmpty()) item {
            Text(stringResource(R.string.auto_no_matching_structures), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        groups.forEach { group ->
            item(group.packageName) { Text(applicationNames.getValue(group.packageName), style = MaterialTheme.typography.titleMedium) }
            items(group.structures, key = { it.structure.id }) { managed ->
                CompactStructureCard(managed, onOpenStructure, viewModel::setStructureEnabled)
            }
        }
        state.errorMessage?.let { item { ErrorText(it) } }
    }
}

@Composable
private fun CompactStructureCard(
    managed: ManagedStructure, onOpen: (String) -> Unit, onEnabled: (String, Boolean) -> Unit,
) {
    val structure = managed.structure
    Card(Modifier.fillMaxWidth(), border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)) {
        Row(
            Modifier.fillMaxWidth().clickable { onOpen(structure.id) }.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                when (structure.target) {
                    NotificationTarget.APUNTE -> Icons.Outlined.AccountBalanceWallet
                    NotificationTarget.TRANSFERENCIA -> Icons.Outlined.SwapHoriz
                    NotificationTarget.COMPRA -> Icons.Outlined.Savings
                    NotificationTarget.DIVIDENDO -> Icons.Outlined.Payments
                },
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(end = 12.dp),
            )
            Column(Modifier.weight(1f)) {
                Text(structure.name, fontWeight = FontWeight.Bold)
                Text(
                    pluralStringResource(R.plurals.auto_rule_count, managed.rules.size, managed.rules.size),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(structure.enabled, { onEnabled(structure.id, it) })
        }
    }
}

@Composable
fun StructureDetailScreen(
    structureId: String,
    onBack: () -> Unit,
    viewModel: StructuresViewModel = appViewModel { StructuresViewModel(it.notifications, it.ledger, it.sync) },
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val managed = state.groups.asSequence().flatMap { it.structures }.find { it.structure.id == structureId }
    // Una sola vuelta atrás: al borrar, la estructura desaparece durante la animación de salida y no debe sacar también de Automatización.
    var closed by remember { mutableStateOf(false) }
    val close = { if (!closed) { closed = true; onBack() } }
    LaunchedEffect(state.isLoading, managed) { if (!state.isLoading && managed == null) close() }
    if (state.isLoading || managed == null) { LoadingBox(); return }
    var selectedTab by rememberSaveable(structureId) { mutableStateOf(0) }
    var deleteStructure by remember { mutableStateOf(false) }
    androidx.compose.material3.Scaffold(
        topBar = { com.mipatrimonio.app.ui.components.SecondaryTopBar(managed.structure.name, close) },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selectedTab == 0, { selectedTab = 0 }, { Text(stringResource(R.string.auto_configuration_tab)) }, modifier = Modifier.weight(1f).heightIn(min = 48.dp))
                FilterChip(selectedTab == 1, { selectedTab = 1 }, { Text(stringResource(R.string.auto_rules_tab, managed.rules.size)) }, modifier = Modifier.weight(1f).heightIn(min = 48.dp))
            }
            if (selectedTab == 0) StructureConfiguration(
                managed, viewModel, state.categories, state.products, viewModel::saveStructure, { deleteStructure = true },
                state.groups.asSequence().flatMap { it.structures }.toList(),
            ) else StructureRules(
                managed, state.categories, state.products, state.accounts,
                state.groups.asSequence().flatMap { it.structures }.toList(), viewModel,
            )
        }
    }
    if (deleteStructure) ConfirmDialog(
        title = stringResource(R.string.auto_delete_structure), text = stringResource(R.string.auto_delete_structure_message),
        confirmLabel = stringResource(R.string.common_delete),
        onConfirm = { deleteStructure = false; viewModel.deleteStructure(structureId); close() },
        onDismiss = { deleteStructure = false },
    )
}

@Composable
private fun StructureConfiguration(
    managed: ManagedStructure, viewModel: StructuresViewModel, categories: List<Category>, products: List<SyncProductoEntity>,
    onSave: (NotificationStructure) -> Unit, onDelete: () -> Unit, allStructures: List<ManagedStructure>,
) {
    val structure = managed.structure
    var name by remember(structure.id, structure.name) { mutableStateOf(structure.name) }
    var direction by remember(structure.id, structure.direction) { mutableStateOf(DirectionChoice(structure.direction)) }
    var target by remember(structure.id, structure.target) { mutableStateOf(structure.target) }
    var generatesRoundUp by remember(structure.id, structure.generatesRoundUp) { mutableStateOf(structure.generatesRoundUp) }
    var isRoundUpInvestment by remember(structure.id, structure.isRoundUpInvestment) { mutableStateOf(structure.isRoundUpInvestment) }
    var reinvestsDividend by remember(structure.id, structure.reinvestsDividend) { mutableStateOf(structure.reinvestsDividend) }
    var defaults by remember(structure.id, structure.updatedAt) { mutableStateOf(NotificationDefaults(structure.defaultTitle, structure.defaultDetail, structure.defaultCategoryId, structure.defaultProductId)) }
    val selectable = selectableInvestmentProducts(products, target, reinvestsDividend)
    val frequent = frequentProducts(selectable, allStructures.flatMap { item -> listOf(item.structure.defaultProductId) + item.rules.map { it.productId } })
    LazyColumn(
        contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 88.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { RemarkButton(managed, null, viewModel) }
        item { OutlinedTextField(name, { name = it }, label = { Text(stringResource(R.string.auto_operation_type)) }, modifier = Modifier.fillMaxWidth()) }
        item { TargetField(target, {
            if (target != it) direction = direction.forTarget(it)
            target = it
        }) }
        if (!target.isInvestment) {
            if (target == NotificationTarget.APUNTE) item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(generatesRoundUp, { generatesRoundUp = it })
                    Text(stringResource(R.string.auto_generates_round_up))
                }
            }
            item { DirectionField(direction.value, target) { direction = DirectionChoice(it) } }
            item { ValuesEditor(stringResource(R.string.auto_structure_values), stringResource(R.string.auto_edit_defaults), defaults.title.orEmpty(), defaults.detail.orEmpty(), defaults.categoryId, categories) { a, b, c -> defaults = defaults.copy(title = a, detail = b, categoryId = c) } }
        } else {
            if (target == NotificationTarget.COMPRA) item { Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(isRoundUpInvestment, { isRoundUpInvestment = it }); Text(stringResource(R.string.auto_is_round_up_investment)) } }
            if (target == NotificationTarget.DIVIDENDO) item { Column { Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(reinvestsDividend, { reinvestsDividend = it }); Text(stringResource(R.string.auto_reinvests_dividend)) }; Text(stringResource(R.string.auto_reinvests_dividend_help), style = MaterialTheme.typography.bodySmall) } }
            item { ProductField(selectable, defaults.defaultProductId, stringResource(R.string.auto_default_product), stringResource(R.string.auto_choose_product), frequent) { defaults = defaults.copy(defaultProductId = it) } }
        }
        item { Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { onSave(structure.copy(name = name, direction = direction.value, defaultTitle = defaults.title, defaultDetail = defaults.detail, defaultCategoryId = defaults.categoryId, target = target, defaultProductId = defaults.defaultProductId, generatesRoundUp = target == NotificationTarget.APUNTE && generatesRoundUp, isRoundUpInvestment = target == NotificationTarget.COMPRA && isRoundUpInvestment, reinvestsDividend = target == NotificationTarget.DIVIDENDO && reinvestsDividend)) }, enabled = name.isNotBlank()) { Text(stringResource(R.string.common_save)) }
            TextButton(onClick = onDelete) { Text(stringResource(R.string.common_delete)) }
        } }
    }
}

@Composable
private fun StructureRules(
    managed: ManagedStructure, categories: List<Category>, products: List<SyncProductoEntity>,
    accounts: List<Account>,
    allStructures: List<ManagedStructure>, viewModel: StructuresViewModel,
) {
    var query by rememberSaveable(managed.structure.id) { mutableStateOf("") }
    var editing by remember { mutableStateOf<NotificationRule?>(null) }
    var deleting by remember { mutableStateOf<NotificationRule?>(null) }
    val rules = filterRules(managed.rules, query, categories, products)
    val frequent = frequentProducts(
        products,
        allStructures.flatMap { item -> listOf(item.structure.defaultProductId) + item.rules.map { it.productId } },
    )
    Column(Modifier.fillMaxSize()) {
        OutlinedTextField(
            query, { query = it }, label = { Text(stringResource(R.string.auto_search_rules)) }, singleLine = true,
            leadingIcon = { Icon(Icons.Outlined.Search, null) },
            trailingIcon = if (query.isNotEmpty()) {{ IconButton({ query = "" }) { Icon(Icons.Outlined.Clear, stringResource(R.string.auto_clear_search)) } }} else null,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        )
        if (managed.rules.isEmpty()) PickerMessageText(stringResource(R.string.auto_no_rules))
        else if (rules.isEmpty()) PickerMessageText(stringResource(R.string.auto_no_matching_rules))
        else LazyColumn(contentPadding = PaddingValues(bottom = 88.dp)) {
            items(rules, key = NotificationRule::id) { rule ->
                val account = accounts.find { it.id == rule.transferAccountId && managed.structure.target == NotificationTarget.TRANSFERENCIA }
                CompactRuleRow(rule, categories, products, account, { editing = rule }, viewModel::setRuleEnabled)
            }
        }
    }
    managed.rules.find { it.id == editing?.id }?.let { rule ->
        Dialog(onDismissRequest = { editing = null }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(Modifier.fillMaxSize()) {
                Column {
                    com.mipatrimonio.app.ui.components.SecondaryTopBar(stringResource(R.string.auto_edit_rule), { editing = null })
                    RuleEditor(
                        managed, viewModel, rule, managed.structure.target, managed.structure.reinvestsDividend, categories, products, frequent,
                        accounts,
                        onSave = { viewModel.saveRule(it); editing = null },
                        onEnabled = viewModel::setRuleEnabled,
                        onDelete = { deleting = it },
                    )
                }
            }
        }
    }
    deleting?.let { rule -> ConfirmDialog(
        title = stringResource(R.string.auto_delete_rule), text = stringResource(R.string.auto_delete_rule_message),
        confirmLabel = stringResource(R.string.common_delete),
        onConfirm = { viewModel.deleteRule(rule.id); deleting = null; editing = null },
        onDismiss = { deleting = null },
    ) }
}

@Composable
private fun CompactRuleRow(
    rule: NotificationRule, categories: List<Category>, products: List<SyncProductoEntity>,
    account: Account?,
    onClick: () -> Unit, onEnabled: (String, Boolean) -> Unit,
) {
    val category = categories.find { it.id == rule.categoryId }
    val product = products.find { it.id == rule.productId }
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp).heightIn(min = 56.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (category != null) CategoryIconBadge(category, categories, size = 36.dp)
        else if (product != null) Icon(Icons.Outlined.Savings, contentDescription = null, modifier = Modifier.padding(6.dp))
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(rule.variableDisplay, fontWeight = FontWeight.Bold)
            Text(
                account?.name ?: category?.name ?: product?.nombre ?: stringResource(R.string.auto_uses_structure_defaults),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(rule.enabled, { onEnabled(rule.id, it) })
    }
}

@Composable private fun PickerMessageText(value: String) = Text(
    value, Modifier.padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
)

@Composable
private fun RuleEditor(
    managed: ManagedStructure, viewModel: StructuresViewModel,
    rule: NotificationRule, target: NotificationTarget, reinvestsDividend: Boolean, categories: List<Category>,
    products: List<SyncProductoEntity>, frequent: List<SyncProductoEntity>, accounts: List<Account>,
    onSave: (NotificationRule) -> Unit, onEnabled: (String, Boolean) -> Unit, onDelete: (NotificationRule) -> Unit,
) {
    var values by remember(rule.id, rule.updatedAt) { mutableStateOf(rule.editableValues()) }
    var variable by remember(rule.id, rule.updatedAt) { mutableStateOf(rule.variableDisplay) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 88.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) { Text(rule.variableDisplay, Modifier.weight(1f), fontWeight = FontWeight.Bold); Switch(rule.enabled, { onEnabled(rule.id, it) }) }
        }
        item {
            OutlinedTextField(variable, { variable = it }, label = { Text(stringResource(R.string.auto_variable_text)) }, modifier = Modifier.fillMaxWidth())
        }
        item { RemarkButton(managed, rule, viewModel) }
        if (target == NotificationTarget.TRANSFERENCIA) item {
            TransferAccountField(accounts, values.transferAccountId) { values = values.copy(transferAccountId = it) }
        }
        item {
            if (!target.isInvestment) {
                ValuesEditor(stringResource(R.string.auto_rule_values), ruleExplanation(rule.variableDisplay), values.title.orEmpty(), values.detail.orEmpty(), values.categoryId, categories) { a, b, c -> values = values.copy(title = a, detail = b, categoryId = c) }
            } else {
                ProductField(selectableInvestmentProducts(products, target, reinvestsDividend), values.productId, stringResource(R.string.auto_rule_product), stringResource(R.string.auto_use_default_product), frequent) { values = values.copy(productId = it) }
            }
        }
        item {
            Row {
                Button(onClick = {
                    onSave(rule.copy(variableDisplay = variable, title = values.title, detail = values.detail,
                        categoryId = values.categoryId, productId = values.productId, transferAccountId = values.transferAccountId))
                }, enabled = variable.isNotBlank()) { Text(stringResource(R.string.common_save)) }
                TextButton(onClick = { onDelete(rule) }) { Text(stringResource(R.string.common_delete)) }
            }
        }
    }
}
