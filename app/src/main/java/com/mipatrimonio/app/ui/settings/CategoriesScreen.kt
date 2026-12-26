package com.mipatrimonio.app.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Unarchive
import androidx.compose.material.icons.outlined.Clear
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mipatrimonio.app.R
import com.mipatrimonio.app.ui.movements.CategoryPickerField
import com.mipatrimonio.app.domain.model.Category
import com.mipatrimonio.app.domain.model.InvestmentKind
import com.mipatrimonio.app.ui.common.ConfirmDialog
import com.mipatrimonio.app.ui.common.CategoryIconBadge
import com.mipatrimonio.app.ui.common.CategoryIconPickerViewModel
import com.mipatrimonio.app.ui.common.CategoryIcons
import com.mipatrimonio.app.ui.common.EmptyState
import com.mipatrimonio.app.ui.common.HexColorPicker
import com.mipatrimonio.app.ui.common.LoadingBox
import com.mipatrimonio.app.ui.common.appViewModel

private val categoryColorPalette = listOf(
    0xFFEF8354,
    0xFF6C8EAD,
    0xFFE9C46A,
    0xFFB56576,
    0xFF52B788,
    0xFF9D84B7,
    0xFF4EA8DE,
    0xFF8D99AE,
    0xFF3DDC97,
    0xFF80ED99,
    0xFF57CC99,
    0xFF9EE493,
)

private fun InvestmentKind.investmentNoteResource(): Int = when (this) {
    InvestmentKind.COMPRA -> R.string.aj_investment_category_purchases
    InvestmentKind.VENTA -> R.string.aj_investment_category_sales
    InvestmentKind.DIVIDENDO -> R.string.aj_investment_category_dividends
    InvestmentKind.COMISION -> R.string.aj_investment_category_fees
}

@Composable
fun CategoriesScreen(
    viewModel: CategoriesViewModel = appViewModel { c -> CategoriesViewModel(c.ledger) },
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    if (state.isLoading) {
        LoadingBox()
        return
    }

    var editingCategory by remember { mutableStateOf<Category?>(null) }
    var showCreateDialog by remember { mutableStateOf(false) }
    var categoryToArchive by remember { mutableStateOf<Category?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    val tree = buildCategoryDisplayTree(
        categories = state.categories,
        expandedCategoryIds = state.expandedCategoryIds,
        query = query,
    )
    val activeCounts = remember(state.categories) {
        state.categories.filterNot(Category::archived).groupingBy(Category::parentId).eachCount()
    }

    Column(Modifier.fillMaxSize()) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            label = { Text(stringResource(R.string.aj_search_categories)) },
            leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
            trailingIcon = if (query.isNotEmpty()) {
                {
                    IconButton(onClick = { query = "" }) {
                        Icon(
                            Icons.Outlined.Clear,
                            contentDescription = stringResource(R.string.aj_clear_category_search),
                        )
                    }
                }
            } else {
                null
            },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        )
        if ((activeCounts[null] ?: 0) > 0) {
            TextButton(
                onClick = { viewModel.openOrder(null) },
                modifier = Modifier.align(Alignment.End).padding(end = 16.dp).heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.aj_order_categories))
            }
        }
        Box(Modifier.fillMaxSize()) {
            if (tree.isEmpty()) {
                EmptyState(
                    icon = Icons.Default.Category,
                    message = if (query.isNotBlank()) {
                        stringResource(R.string.aj_no_categories_found)
                    } else stringResource(R.string.aj_no_categories),
                    actionLabel = stringResource(R.string.aj_new_category),
                    onAction = {
                        viewModel.clearFormError()
                        showCreateDialog = true
                    },
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 88.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    tree.forEach { node ->
                        item(key = node.category.id) {
                            CategoryRow(
                                category = node.category,
                                categories = state.categories,
                                indented = false,
                                childCount = node.childCount,
                                expanded = node.isExpanded,
                                onToggleExpanded = {
                                    viewModel.toggleCategoryExpanded(node.category.id)
                                },
                                onEdit = {
                                    viewModel.clearFormError()
                                    editingCategory = node.category
                                },
                                onArchive = { categoryToArchive = node.category },
                                onDelete = { viewModel.requestDelete(node.category) },
                                onOrderChildren = if ((activeCounts[node.category.id] ?: 0) >= 2) {
                                    { viewModel.openOrder(node.category) }
                                } else null,
                            )
                        }
                        items(node.children, key = { it.id }) { child ->
                            CategoryRow(
                                category = child,
                                categories = state.categories,
                                indented = true,
                                onEdit = {
                                    viewModel.clearFormError()
                                    editingCategory = child
                                },
                                onArchive = { categoryToArchive = child },
                                onDelete = { viewModel.requestDelete(child) },
                            )
                        }
                    }
                }
            }
            ExtendedFloatingActionButton(
                onClick = {
                    viewModel.clearFormError()
                    showCreateDialog = true
                },
                icon = { Icon(Icons.Default.Add, contentDescription = null) },
                text = { Text(stringResource(R.string.aj_new_category)) },
                modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
            )
        }
    }

    if (showCreateDialog) {
        CategoryFormDialog(
            category = null,
            categories = state.categories,
            error = state.formError,
            onDismiss = {
                viewModel.clearFormError()
                showCreateDialog = false
            },
            onSave = { name, parentId, color, icon ->
                viewModel.saveCategory(null, name, parentId, color, icon) {
                    showCreateDialog = false
                }
            },
        )
    }
    editingCategory?.let { category ->
        CategoryFormDialog(
            category = category,
            categories = state.categories,
            error = state.formError,
            onDismiss = {
                viewModel.clearFormError()
                editingCategory = null
            },
            onSave = { name, parentId, color, icon ->
                viewModel.saveCategory(category, name, parentId, color, icon) {
                    editingCategory = null
                }
            },
        )
    }
    categoryToArchive?.let { category ->
        val willArchive = !category.archived
        val message = when {
            !willArchive -> R.string.aj_restore_category_message
            category.parentId == null -> R.string.aj_archive_root_category_message
            else -> R.string.aj_archive_category_message
        }
        ConfirmDialog(
            title = stringResource(
                if (willArchive) R.string.aj_archive_category_title else R.string.aj_restore_category_title,
            ),
            text = stringResource(message, category.name),
            confirmLabel = stringResource(if (willArchive) R.string.common_archive else R.string.common_restore),
            onConfirm = {
                viewModel.setArchived(category, willArchive) { categoryToArchive = null }
            },
            onDismiss = { categoryToArchive = null },
        )
    }
    state.deletion?.let { deletion ->
        CategoryDeleteDialog(
            state = deletion,
            onTargetSelected = viewModel::selectDeleteTarget,
            onConfirm = viewModel::confirmDelete,
            onDismiss = viewModel::dismissDelete,
        )
    }
    state.order?.let { order ->
        CategoryOrderDialog(
            state = order,
            allCategories = state.categories,
            onMove = viewModel::moveInOrder,
            onSortByName = viewModel::sortOrderByName,
            onDismiss = viewModel::dismissOrder,
            onSave = viewModel::saveOrder,
        )
    }
}

@Composable
private fun CategoryRow(
    category: Category,
    categories: List<Category>,
    indented: Boolean,
    childCount: Int = 0,
    expanded: Boolean = false,
    onToggleExpanded: (() -> Unit)? = null,
    onEdit: () -> Unit,
    onArchive: () -> Unit,
    onDelete: () -> Unit,
    onOrderChildren: (() -> Unit)? = null,
) {
    val protected = category.investmentKind != null ||
        categories.any { it.parentId == category.id && it.investmentKind != null }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = if (indented) 24.dp else 0.dp),
    ) {
        Card(Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth().alpha(if (category.archived) 0.5f else 1f)
                    .padding(start = 16.dp, top = 8.dp, end = 4.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CategoryIconBadge(category, categories, size = 40.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(category.name, style = MaterialTheme.typography.titleMedium)
                    if (childCount > 0) {
                        Text(
                            pluralStringResource(R.plurals.aj_subcategory_count, childCount, childCount),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    if (category.archived) {
                        Text(
                            stringResource(R.string.aj_archived),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    category.investmentKind?.let { kind ->
                        Text(
                            stringResource(kind.investmentNoteResource()),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (childCount > 0 && onToggleExpanded != null) {
                    IconButton(onClick = onToggleExpanded) {
                        Icon(
                            if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                            contentDescription = stringResource(
                                if (expanded) R.string.mov_collapse_category else R.string.mov_expand_category,
                            ),
                        )
                    }
                }
                IconButton(onClick = onEdit) {
                    Icon(
                        Icons.Default.Edit,
                        contentDescription = stringResource(R.string.aj_edit_category, category.name),
                    )
                }
                if (!protected) {
                    IconButton(onClick = onArchive) {
                        Icon(
                            if (category.archived) Icons.Default.Unarchive else Icons.Default.Archive,
                            contentDescription = stringResource(
                                if (category.archived) R.string.aj_restore_category else R.string.aj_archive_category,
                                category.name,
                            ),
                        )
                    }
                    IconButton(onClick = onDelete) {
                        Icon(
                            Icons.Default.Delete,
                            contentDescription = stringResource(R.string.aj_delete_category, category.name),
                        )
                    }
                }
            }
            if (onOrderChildren != null) {
                TextButton(
                    onClick = onOrderChildren,
                    modifier = Modifier.align(Alignment.End).padding(end = 8.dp).heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.aj_order_subcategories))
                }
            }
        }
    }
}

@Composable
private fun CategoryDeleteDialog(
    state: CategoryDeletionState,
    onTargetSelected: (String?) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val withoutCategoryLabel = stringResource(R.string.aj_without_category)
    AlertDialog(
        onDismissRequest = { if (!state.isDeleting) onDismiss() },
        title = { Text(stringResource(R.string.aj_delete_category_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    stringResource(
                        if (state.usage.isUsed) {
                            R.string.aj_delete_category_used_message
                        } else {
                            R.string.aj_delete_category_unused_message
                        },
                        state.category.name,
                    ),
                )
                if (state.usage.subcategories > 0) {
                    Text(stringResource(R.string.aj_delete_category_children, state.usage.subcategories))
                }
                if (state.usage.isUsed) {
                    Text(
                        stringResource(
                            R.string.aj_delete_category_counts,
                            state.usage.transactions,
                            state.usage.transfers,
                            state.usage.recurringRules,
                            state.usage.budgets,
                            state.usage.pendingProposals,
                        ),
                    )
                    CategoryPickerField(
                        label = stringResource(R.string.aj_delete_category_target),
                        categories = state.targets.map { it.category }.filter { it.investmentKind == null },
                        selectedId = state.targetId.takeIf { state.targetSelected },
                        onSelected = onTargetSelected,
                        noneLabel = withoutCategoryLabel,
                        allowNone = state.usage.budgets == 0,
                        valueWhenNone = if (state.targetSelected) withoutCategoryLabel else "",
                        enabled = !state.isDeleting,
                    )
                    if (state.usage.budgets > 0) {
                        Text(
                            stringResource(R.string.aj_delete_category_budget_restriction),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
                state.error?.takeIf(String::isNotBlank)?.let {
                    Text(it, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                enabled = !state.isDeleting && (!state.usage.isUsed || state.targetSelected),
            ) { Text(stringResource(R.string.common_delete)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !state.isDeleting) {
                Text(stringResource(R.string.common_cancel))
            }
        },
    )
}

@Composable
internal fun CategoryFormDialog(
    category: Category?,
    categories: List<Category>,
    error: CategoryFormError?,
    onDismiss: () -> Unit,
    onSave: (String, String?, Long, String?) -> Unit,
) {
    var name by remember(category?.id) { mutableStateOf(category?.name.orEmpty()) }
    var parentId by remember(category?.id) { mutableStateOf(category?.parentId) }
    var colorArgb by remember(category?.id) {
        mutableStateOf(category?.colorArgb ?: categoryColorPalette.first())
    }
    val iconPicker: CategoryIconPickerViewModel = viewModel(key = "category-icon-${category?.id ?: "new"}")
    val iconState by iconPicker.state.collectAsStateWithLifecycle()
    LaunchedEffect(category?.id) { iconPicker.reset(category?.icon) }
    val hasChildren = category != null && categories.any { it.parentId == category.id }
    val parentOptions = categories.filter { candidate ->
        candidate.parentId == null &&
            !candidate.archived &&
            candidate.id != category?.id &&
            !hasChildren
    }
    val selectedParent = parentOptions.firstOrNull { it.id == parentId }
    val errorText = when (error) {
        CategoryFormError.BlankName -> stringResource(R.string.aj_error_blank_category_name)
        CategoryFormError.InvalidParent -> stringResource(R.string.aj_error_invalid_parent)
        is CategoryFormError.Repository -> error.message.ifBlank { stringResource(R.string.aj_error_saving) }
        null -> null
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(stringResource(if (category == null) R.string.aj_create_category else R.string.aj_edit_category_title))
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.aj_name)) },
                    singleLine = true,
                    isError = error == CategoryFormError.BlankName,
                    modifier = Modifier.fillMaxWidth(),
                )
                CategoryPickerField(
                    label = stringResource(R.string.aj_parent_category),
                    categories = parentOptions,
                    selectedId = selectedParent?.id,
                    onSelected = { parentId = it },
                    noneLabel = stringResource(R.string.common_none),
                    enabled = !hasChildren && category?.investmentKind == null,
                )
                if (hasChildren) {
                    Text(
                        stringResource(R.string.aj_category_with_children),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                CategoryIconBadge(
                    category = Category("preview", name, parentId, colorArgb, false, iconState.selectedKey),
                    categories = categories,
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                    size = 56.dp,
                )
                OutlinedTextField(
                    value = iconState.query,
                    onValueChange = iconPicker::setQuery,
                    label = { Text(stringResource(R.string.cat_icon_search)) },
                    leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                TextButton(onClick = { iconPicker.select(null) }) {
                    Text(stringResource(R.string.cat_icon_none))
                }
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(72.dp),
                    modifier = Modifier.fillMaxWidth().heightIn(max = 240.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(iconState.filtered, key = { it.key }) { option ->
                        val selected = iconState.selectedKey == option.key
                        Column(
                            Modifier.clip(MaterialTheme.shapes.medium)
                                .background(if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                                .clickable { iconPicker.select(option.key) }
                                .padding(6.dp)
                                .semantics { this.selected = selected },
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Icon(CategoryIcons.icon(option.key), contentDescription = null, tint = Color(colorArgb))
                            Text(stringResource(option.labelRes), style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
                Text(stringResource(R.string.aj_color), style = MaterialTheme.typography.labelLarge)
                categoryColorPalette.chunked(6).forEachIndexed { rowIndex, colors ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        colors.forEachIndexed { columnIndex, color ->
                            val colorNumber = rowIndex * 6 + columnIndex + 1
                            val isSelected = colorArgb == color
                            val description = stringResource(R.string.aj_select_color, colorNumber)
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(CircleShape)
                                    .background(Color(color.toInt()))
                                    .border(
                                        width = if (isSelected) 3.dp else 1.dp,
                                        color = if (isSelected) {
                                            MaterialTheme.colorScheme.onSurface
                                        } else {
                                            MaterialTheme.colorScheme.outline
                                        },
                                        shape = CircleShape,
                                    )
                                    .clickable { colorArgb = color }
                                    .semantics {
                                        contentDescription = description
                                        selected = isSelected
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                if (isSelected) {
                                    Icon(
                                        Icons.Default.Check,
                                        contentDescription = null,
                                        tint = Color.White,
                                    )
                                }
                            }
                        }
                    }
                }
                HexColorPicker(colorArgb = colorArgb, onColorChange = { colorArgb = it })
                errorText?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(name, parentId, colorArgb, iconState.selectedKey) }) {
                Text(stringResource(R.string.common_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
        },
    )
}
