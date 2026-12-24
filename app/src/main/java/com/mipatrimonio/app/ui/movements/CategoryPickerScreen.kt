package com.mipatrimonio.app.ui.movements

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.triStateToggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Clear
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Button
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.mipatrimonio.app.R
import com.mipatrimonio.app.domain.model.Category
import com.mipatrimonio.app.domain.model.categorySiblingOrder
import com.mipatrimonio.app.ui.common.CategoryIconBadge
import com.mipatrimonio.app.ui.components.SecondaryTopBar
import com.mipatrimonio.app.ui.settings.buildTree

private enum class CategoryTab { FREQUENT, TREE, LIST }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CategoryPickerScreen(
    categories: List<Category>,
    frequentCategories: List<Category>,
    selectedId: String?,
    onSelected: (String?) -> Unit,
    onBack: () -> Unit,
    onNewCategory: (() -> Unit)? = null,
    unassignedLabel: String? = null,
    showUnassigned: Boolean = true,
    excludeReserved: Boolean = false,
) {
    CategoryPickerBody(
        title = stringResource(R.string.mov_choose_category),
        categories = remember(categories, excludeReserved) { selectableCategories(categories, excludeReserved) },
        allCategories = categories,
        frequentCategories = remember(frequentCategories, excludeReserved) {
            selectableCategories(frequentCategories, excludeReserved)
        },
        onCategoryClick = { onSelected(it.id) },
        onBack = onBack,
        selectedId = selectedId,
        bottomBar = {
            if (showUnassigned || onNewCategory != null) {
                CategoryActionBar(
                    onUnassigned = if (showUnassigned) { { onSelected(null) } } else null,
                    onNewCategory = onNewCategory,
                    unassignedLabel = unassignedLabel ?: stringResource(R.string.mov_category_unassigned),
                )
            }
        },
    )
}

/** Buscador, pestañas y listas comunes. Con [toggleState] cada fila lleva casilla; sin él se elige una sola. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CategoryPickerBody(
    title: String,
    categories: List<Category>,
    allCategories: List<Category>,
    frequentCategories: List<Category>,
    onCategoryClick: (Category) -> Unit,
    onBack: () -> Unit,
    bottomBar: @Composable () -> Unit,
    selectedId: String? = null,
    toggleState: ((Category) -> ToggleableState)? = null,
    header: @Composable () -> Unit = {},
) {
    var query by rememberSaveable { mutableStateOf("") }
    val tabs = if (frequentCategories.isEmpty()) {
        listOf(CategoryTab.TREE, CategoryTab.LIST)
    } else {
        listOf(CategoryTab.FREQUENT, CategoryTab.TREE, CategoryTab.LIST)
    }
    var selectedTab by rememberSaveable(tabs) { mutableStateOf(tabs.first()) }
    var expanded by rememberSaveable { mutableStateOf(emptySet<String>()) }
    val matches = remember(categories, allCategories, query) {
        if (query.isBlank()) categories else categories.filter { category ->
            categoryPath(category, allCategories).contains(query.trim(), ignoreCase = true)
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = { SecondaryTopBar(title = title, onBack = onBack) },
        bottomBar = bottomBar,
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TextField(
                value = query,
                onValueChange = { query = it },
                label = { Text(stringResource(R.string.mov_search_categories)) },
                leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                trailingIcon = if (query.isNotEmpty()) {
                    {
                        IconButton(onClick = { query = "" }) {
                            Icon(
                                Icons.Outlined.Clear,
                                contentDescription = stringResource(R.string.mov_clear_search),
                            )
                        }
                    }
                } else {
                    null
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                    disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                    focusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                    unfocusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                ),
            )
            UnderlineTabs(
                options = tabs.map { tab ->
                    stringResource(
                        when (tab) {
                            CategoryTab.FREQUENT -> R.string.mov_categories_frequent
                            CategoryTab.TREE -> R.string.mov_categories_tree
                            CategoryTab.LIST -> R.string.mov_categories_list
                        },
                    )
                },
                selectedIndex = tabs.indexOf(selectedTab),
                onSelected = { selectedTab = tabs[it] },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            )
            header()
            Box(Modifier.weight(1f)) {
                when {
                    matches.isEmpty() -> {
                        Text(
                            stringResource(R.string.mov_no_categories_found),
                            modifier = Modifier.padding(24.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    query.isNotBlank() -> CategoryList(
                        categories = matches.sortedBy { categoryPath(it, allCategories).lowercase() },
                        allCategories = allCategories,
                        selectedId = selectedId,
                        onCategoryClick = onCategoryClick,
                        toggleState = toggleState,
                        modifier = Modifier.fillMaxSize(),
                    )
                    selectedTab == CategoryTab.FREQUENT -> CategoryList(
                        categories = frequentCategories,
                        allCategories = allCategories,
                        selectedId = selectedId,
                        onCategoryClick = onCategoryClick,
                        toggleState = toggleState,
                        modifier = Modifier.fillMaxSize(),
                    )
                    selectedTab == CategoryTab.LIST -> CategoryList(
                        categories = orderedPickerCategories(categories),
                        allCategories = allCategories,
                        selectedId = selectedId,
                        onCategoryClick = onCategoryClick,
                        toggleState = toggleState,
                        modifier = Modifier.fillMaxSize(),
                    )
                    else -> CategoryTree(
                        categories = categories,
                        allCategories = allCategories,
                        selectedId = selectedId,
                        expanded = expanded,
                        onExpand = { id -> expanded = if (id in expanded) expanded - id else expanded + id },
                        onCategoryClick = onCategoryClick,
                        toggleState = toggleState,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
    }
}

@Composable
private fun CategoryList(
    categories: List<Category>,
    allCategories: List<Category>,
    selectedId: String?,
    onCategoryClick: (Category) -> Unit,
    toggleState: ((Category) -> ToggleableState)?,
    modifier: Modifier = Modifier,
) {
    LazyColumn(modifier = modifier, contentPadding = PaddingValues(bottom = 24.dp)) {
        items(categories, key = Category::id) { category ->
            CategoryRow(
                category = category,
                allCategories = allCategories,
                title = categoryListName(category, allCategories),
                selected = category.id == selectedId,
                onClick = { onCategoryClick(category) },
                toggleState = toggleState?.invoke(category),
            )
        }
    }
}

@Composable
private fun CategoryTree(
    categories: List<Category>,
    allCategories: List<Category>,
    selectedId: String?,
    expanded: Set<String>,
    onExpand: (String) -> Unit,
    onCategoryClick: (Category) -> Unit,
    toggleState: ((Category) -> ToggleableState)?,
    modifier: Modifier = Modifier,
) {
    val ids = categories.mapTo(mutableSetOf(), Category::id)
    // Una hija marcada cuya principal no se ofrece tiene que verse para poder quitarla.
    val roots = categories.filter { it.parentId == null || (toggleState != null && it.parentId !in ids) }
        .sortedWith(categorySiblingOrder)
    val children = categories.filter { it.parentId != null }.groupBy(Category::parentId)
    LazyColumn(modifier = modifier, contentPadding = PaddingValues(bottom = 24.dp)) {
        roots.forEach { parent ->
            val subcategories = children[parent.id].orEmpty().sortedWith(categorySiblingOrder)
            item(key = parent.id) {
                CategoryRow(
                    category = parent,
                    allCategories = allCategories,
                    title = if (parent.parentId == null) parent.name else categoryListName(parent, allCategories),
                    selected = parent.id == selectedId,
                    onClick = { onCategoryClick(parent) },
                    toggleState = toggleState?.invoke(parent),
                    trailing = if (subcategories.isEmpty()) null else {
                        {
                            IconButton(onClick = { onExpand(parent.id) }) {
                                Icon(
                                    if (parent.id in expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                                    contentDescription = stringResource(
                                        if (parent.id in expanded) R.string.mov_collapse_category else R.string.mov_expand_category,
                                    ),
                                )
                            }
                        }
                    },
                )
            }
            if (parent.id in expanded) {
                items(subcategories, key = Category::id) { child ->
                    CategoryRow(
                        category = child,
                        allCategories = allCategories,
                        title = child.name,
                        selected = child.id == selectedId,
                        onClick = { onCategoryClick(child) },
                        toggleState = toggleState?.invoke(child),
                        modifier = Modifier.padding(start = 28.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun CategoryRow(
    category: Category,
    allCategories: List<Category>,
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
    toggleState: ToggleableState?,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
) {
    val interaction = if (toggleState == null) {
        Modifier.clickable(role = Role.RadioButton, onClick = onClick).semantics { this.selected = selected }
    } else {
        val description = stringResource(
            when (toggleState) {
                ToggleableState.On -> R.string.mov_category_checked
                ToggleableState.Indeterminate -> R.string.mov_category_partially_checked
                ToggleableState.Off -> R.string.mov_category_unchecked
            },
        )
        Modifier.triStateToggleable(toggleState, role = Role.Checkbox, onClick = onClick)
            .semantics { stateDescription = description }
    }
    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 52.dp)
                .background(if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface)
                .then(interaction)
                .padding(start = 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (toggleState != null) {
                TriStateCheckbox(state = toggleState, onClick = null, modifier = Modifier.padding(end = 12.dp))
            }
            CategoryIconBadge(category, allCategories, size = 36.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                )
                if (toggleState != null && category.archived) {
                    Text(
                        stringResource(R.string.mov_category_archived),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (selected) {
                Icon(
                    Icons.Outlined.Check,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(24.dp),
                )
            }
            trailing?.invoke()
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outline)
    }
}

@Composable
private fun UnderlineTabs(
    options: List<String>,
    selectedIndex: Int,
    onSelected: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(modifier) {
        options.forEachIndexed { index, option ->
            val isSelected = index == selectedIndex
            Column(
                Modifier.weight(1f).heightIn(min = 48.dp)
                    .clickable(role = Role.Tab) { onSelected(index) }
                    .semantics { selected = isSelected },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(Modifier.fillMaxWidth().heightIn(min = 46.dp), contentAlignment = Alignment.Center) {
                    Text(
                        option,
                        color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 2,
                        textAlign = TextAlign.Center,
                    )
                }
                Box(
                    Modifier.fillMaxWidth().height(2.dp)
                        .background(if (isSelected) MaterialTheme.colorScheme.primary else androidx.compose.ui.graphics.Color.Transparent),
                )
            }
        }
    }
}

@Composable
private fun CategoryActionBar(onUnassigned: (() -> Unit)?, onNewCategory: (() -> Unit)?, unassignedLabel: String) {
    PickerBottomBar {
        if (onUnassigned != null) {
            OutlinedButton(
                onClick = onUnassigned,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
            ) {
                Text(unassignedLabel, maxLines = 2, textAlign = TextAlign.Center)
            }
        }
        if (onNewCategory != null) {
            Button(
                onClick = onNewCategory,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
            ) {
                Icon(Icons.Outlined.Add, contentDescription = null)
                Text(
                    stringResource(R.string.aj_new_category),
                    modifier = Modifier.padding(start = 6.dp),
                    maxLines = 2,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
internal fun PickerBottomBar(content: @Composable RowScope.() -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth().imePadding(),
        color = MaterialTheme.colorScheme.surface,
    ) {
        Column {
            HorizontalDivider(color = MaterialTheme.colorScheme.outline)
            Row(
                Modifier.fillMaxWidth().navigationBarsPadding().padding(20.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                content()
            }
        }
    }
}

/**
 * Campo de formulario que abre [CategoryPickerScreen] a pantalla completa.
 * [noneLabel] se muestra cuando no hay categoría y es el botón inferior del selector, salvo si [allowNone] es falso.
 */
@Composable
fun CategoryPickerField(
    label: String,
    categories: List<Category>,
    selectedId: String?,
    onSelected: (String?) -> Unit,
    noneLabel: String,
    modifier: Modifier = Modifier,
    allowNone: Boolean = true,
    valueWhenNone: String = noneLabel,
    enabled: Boolean = true,
    excludeReserved: Boolean = false,
) {
    var showPicker by rememberSaveable { mutableStateOf(false) }
    val category = categories.find { it.id == selectedId }
    Box(modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = category?.let { categoryPath(it, categories) } ?: valueWhenNone,
            onValueChange = {},
            readOnly = true,
            enabled = enabled,
            label = { Text(label) },
            leadingIcon = category?.let { selected -> { CategoryIconBadge(selected, categories, size = 32.dp) } },
            trailingIcon = { Icon(Icons.Outlined.ChevronRight, contentDescription = null) },
            maxLines = 2,
            modifier = Modifier.fillMaxWidth(),
        )
        Box(
            Modifier.matchParentSize().clickable(enabled = enabled, role = Role.Button) { showPicker = true }
                .semantics { contentDescription = label },
        )
    }
    if (showPicker) {
        Dialog(
            onDismissRequest = { showPicker = false },
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            Surface(Modifier.fillMaxSize()) {
                CategoryPickerScreen(
                    categories = categories,
                    frequentCategories = emptyList(),
                    selectedId = selectedId,
                    onSelected = {
                        onSelected(it)
                        showPicker = false
                    },
                    onBack = { showPicker = false },
                    unassignedLabel = noneLabel,
                    showUnassigned = allowNone,
                    excludeReserved = excludeReserved,
                )
            }
        }
    }
}

internal fun selectableCategories(categories: List<Category>, excludeReserved: Boolean): List<Category> =
    categories.filter { !excludeReserved || it.investmentKind == null }

internal fun categoryPath(category: Category, categories: List<Category>): String {
    val parent = category.parentId?.let { id -> categories.find { it.id == id } }
    return if (parent == null) category.name else "${parent.name} › ${category.name}"
}

internal fun orderedPickerCategories(categories: List<Category>): List<Category> =
    buildTree(categories).flatMap { node -> listOf(node.category) + node.children }

private fun categoryListName(category: Category, categories: List<Category>): String {
    val parent = category.parentId?.let { id -> categories.find { it.id == id } }
    return if (parent == null) category.name else "${category.name} (${parent.name})"
}
