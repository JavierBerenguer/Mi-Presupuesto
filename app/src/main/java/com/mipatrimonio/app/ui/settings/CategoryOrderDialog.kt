package com.mipatrimonio.app.ui.settings

import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex
import com.mipatrimonio.app.R
import com.mipatrimonio.app.domain.model.Category
import com.mipatrimonio.app.ui.common.CategoryIconBadge

@Composable
internal fun CategoryOrderDialog(
    state: CategoryOrderState,
    allCategories: List<Category>,
    onMove: (String, Int) -> Unit,
    onSortByName: () -> Unit,
    onDismiss: () -> Unit,
    onSave: () -> Unit,
) {
    val listState = rememberLazyListState()
    val editing = !state.isSaving && state.error != CategoryOrderError.CHANGED
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Surface(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.Center) {
                Column(
                    Modifier.widthIn(max = 560.dp).fillMaxWidth().fillMaxHeight().padding(horizontal = 16.dp),
                ) {
                    Text(
                        stringResource(
                            if (state.parent == null) R.string.aj_order_categories_title
                            else R.string.aj_order_subcategories,
                        ),
                        style = MaterialTheme.typography.headlineSmall,
                        modifier = Modifier.padding(top = 16.dp),
                    )
                    state.parent?.let { Text(it.name, style = MaterialTheme.typography.bodyMedium) }
                    TextButton(onClick = { onSortByName(); listState.requestScrollToItem(0) }, enabled = editing, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.aj_order_categories_by_name))
                    }
                    HorizontalDivider()
                    CategoryOrderList(
                        listState, state.categories, allCategories, editing, onMove, Modifier.weight(1f),
                    )
                    HorizontalDivider()
                    if (state.isSaving) LinearProgressIndicator(Modifier.fillMaxWidth())
                    state.error?.let { error ->
                        Text(
                            stringResource(
                                when (error) {
                                    CategoryOrderError.CHANGED -> R.string.aj_order_categories_changed
                                    CategoryOrderError.SAVE_FAILED -> R.string.aj_order_categories_save_failed
                                },
                            ),
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(top = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(onClick = onDismiss, enabled = !state.isSaving, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.common_cancel))
                        }
                        Button(onClick = onSave, enabled = editing, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.common_save))
                        }
                    }
                }
            }
        }
    }
}

private data class CategoryDrag(val id: String, val top: Float)

@Composable
private fun CategoryOrderList(
    listState: LazyListState,
    categories: List<Category>,
    allCategories: List<Category>,
    enabled: Boolean,
    onMove: (String, Int) -> Unit,
    modifier: Modifier,
) {
    var drag by remember { mutableStateOf<CategoryDrag?>(null) }
    val latestCategories by rememberUpdatedState(categories)
    val latestMove by rememberUpdatedState(onMove)
    val edge = with(LocalDensity.current) { 56.dp.toPx() }
    val maxScroll = with(LocalDensity.current) { 12.dp.toPx() }

    // La lista sigue a su primera fila visible: al moverla, saltaría con ella.
    fun keepScroll() =
        listState.requestScrollToItem(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset)

    /** Subir o bajar un puesto sin perder de vista la fila. */
    fun step(id: String, to: Int) {
        val first = listState.firstVisibleItemIndex
        val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: to
        when {
            to <= first -> listState.requestScrollToItem(to)
            to >= last -> listState.requestScrollToItem(first + 1, listState.firstVisibleItemScrollOffset)
            else -> keepScroll()
        }
        onMove(id, to)
    }

    fun movePastCenter(active: CategoryDrag) {
        val target = listState.dragTarget(active, latestCategories.indexOfFirst { it.id == active.id })
        if (target != null) {
            keepScroll()
            latestMove(active.id, target)
        }
    }

    LaunchedEffect(drag?.id, enabled) {
        if (!enabled) {
            drag = null
            return@LaunchedEffect
        }
        while (drag != null) {
            withFrameNanos { }
            val active = drag ?: break
            val layout = listState.layoutInfo
            val item = layout.visibleItemsInfo.firstOrNull { it.key == active.id } ?: continue
            val center = active.top + item.size / 2f
            val fromStart = center - layout.viewportStartOffset
            val fromEnd = layout.viewportEndOffset - center
            val speed = when {
                fromStart < edge && listState.canScrollBackward -> -(1f - fromStart / edge).coerceIn(0f, 1f)
                fromEnd < edge && listState.canScrollForward -> (1f - fromEnd / edge).coerceIn(0f, 1f)
                else -> 0f
            }
            if (speed != 0f) {
                listState.scrollBy(speed * maxScroll)
                drag?.let(::movePastCenter)
            }
        }
    }

    LazyColumn(modifier.fillMaxWidth(), state = listState) {
        itemsIndexed(categories, key = { _, category -> category.id }) { index, category ->
            val active = drag?.takeIf { it.id == category.id }
            Surface(
                modifier = Modifier
                    .zIndex(if (active != null) 1f else 0f)
                    .graphicsLayer {
                        translationY = if (active != null) {
                            val offset = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == category.id }?.offset
                            if (offset != null) active.top - offset else 0f
                        } else 0f
                    },
                color = if (active != null) MaterialTheme.colorScheme.surfaceContainerHigh
                else MaterialTheme.colorScheme.surface,
            ) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 56.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CategoryIconBadge(category, allCategories, size = 40.dp)
                    Text(category.name, Modifier.weight(1f).padding(vertical = 8.dp))
                    CategoryOrderHandle(
                        name = category.name,
                        enabled = enabled,
                        onUp = if (index > 0) {
                            { step(category.id, index - 1) }
                        } else null,
                        onDown = if (index < categories.lastIndex) {
                            { step(category.id, index + 1) }
                        } else null,
                        modifier = Modifier.pointerInput(category.id, enabled) {
                            if (enabled) {
                                detectVerticalDragGestures(
                                    onDragStart = {
                                        listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == category.id }
                                            ?.let { drag = CategoryDrag(category.id, it.offset.toFloat()) }
                                    },
                                    onDragEnd = { drag = null },
                                    onDragCancel = { drag = null },
                                ) { _, delta ->
                                    val current = drag ?: return@detectVerticalDragGestures
                                    val updated = current.copy(top = current.top + delta)
                                    drag = updated
                                    movePastCenter(updated)
                                }
                            }
                        },
                    )
                }
            }
        }
    }
}

private fun LazyListState.dragTarget(drag: CategoryDrag, draftIndex: Int): Int? {
    val visible = layoutInfo.visibleItemsInfo
    val current = visible.firstOrNull { it.key == drag.id } ?: return null
    if (current.index != draftIndex) return null
    val center = drag.top + current.size / 2f
    val target = if (drag.top < current.offset) {
        visible.firstOrNull { it.index < current.index && center <= it.offset + it.size / 2f }
    } else {
        visible.lastOrNull { it.index > current.index && center >= it.offset + it.size / 2f }
    }
    return target?.index
}

@Composable
private fun CategoryOrderHandle(
    name: String,
    enabled: Boolean,
    onUp: (() -> Unit)?,
    onDown: (() -> Unit)?,
    modifier: Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    val up = stringResource(R.string.aj_order_category_up)
    val down = stringResource(R.string.aj_order_category_down)
    Box {
        IconButton(
            onClick = { expanded = true },
            enabled = enabled && (onUp != null || onDown != null),
            modifier = modifier.size(48.dp).semantics {
                customActions = if (enabled) buildList {
                    onUp?.let { move ->
                        add(CustomAccessibilityAction(up) {
                            move()
                            true
                        })
                    }
                    onDown?.let { move ->
                        add(CustomAccessibilityAction(down) {
                            move()
                            true
                        })
                    }
                } else emptyList()
            },
        ) {
            Icon(Icons.Default.DragHandle, contentDescription = stringResource(R.string.aj_order_category_move, name))
        }
        DropdownMenu(expanded = enabled && expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text(up) },
                onClick = {
                    expanded = false
                    onUp?.invoke()
                },
                enabled = onUp != null,
            )
            DropdownMenuItem(
                text = { Text(down) },
                onClick = {
                    expanded = false
                    onDown?.invoke()
                },
                enabled = onDown != null,
            )
        }
    }
}
