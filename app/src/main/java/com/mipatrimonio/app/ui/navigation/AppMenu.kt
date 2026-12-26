package com.mipatrimonio.app.ui.navigation

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DrawerState
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mipatrimonio.app.R
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AppMenu(
    drawerState: DrawerState,
    currentRoute: String?,
    syncStatus: MenuSyncStatus?,
    onNavigate: (String) -> Unit,
    onOpening: suspend () -> Unit = {},
    content: @Composable () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var choosing by remember { mutableStateOf(false) }
    var drawerWidth by remember { mutableIntStateOf(0) }
    val refreshSyncStatus by rememberUpdatedState(onOpening)
    LaunchedEffect(drawerState) {
        snapshotFlow { drawerWidth > 0 && drawerState.currentOffset > -drawerWidth }
            .collectLatest { hasMoved -> if (hasMoved) refreshSyncStatus() }
    }
    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = isMenuRoute(currentRoute) && !choosing,
        drawerContent = {
            ModalDrawerSheet(
                drawerState = drawerState,
                modifier = Modifier.widthIn(max = 304.dp).fillMaxWidth()
                    .onSizeChanged { drawerWidth = it.width },
                drawerShape = RoundedCornerShape(topEnd = 24.dp, bottomEnd = 24.dp),
                drawerContainerColor = MaterialTheme.colorScheme.surface,
                drawerTonalElevation = 0.dp,
            ) {
                AppMenuContent(currentRoute, syncStatus) { route ->
                    if (drawerState.isOpen && !choosing) {
                        choosing = true
                        scope.launch {
                            try {
                                drawerState.close()
                                onNavigate(route)
                            } finally {
                                choosing = false
                            }
                        }
                    }
                }
            }
        },
        content = {
            content()
            // Se registra al abrir, después que las pantallas: así «atrás» cierra el menú y no cambia de pantalla.
            if (drawerState.targetValue == DrawerValue.Open) BackHandler { scope.launch { drawerState.close() } }
        },
    )
}

@Composable
internal fun AppMenuContent(
    currentRoute: String?,
    syncStatus: MenuSyncStatus?,
    onSelect: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 12.dp),
    ) {
        Column(Modifier.padding(start = 12.dp, top = 12.dp, end = 12.dp, bottom = 10.dp)) {
            Text(
                stringResource(R.string.app_name),
                Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleLarge,
            )
            Box(Modifier.fillMaxWidth()) {
                // La lectura puede tardar. Reserva el espacio del texto más largo antes de mover el panel.
                Text(
                    stringResource(R.string.menu_sync_date, "00/00/0000", "00:00"),
                    modifier = Modifier.alpha(0f).clearAndSetSemantics {},
                    style = MaterialTheme.typography.bodySmall,
                )
                if (syncStatus != null) {
                    Text(
                        stringResource(syncStatus.message, *syncStatus.arguments.toTypedArray()),
                        modifier = Modifier.matchParentSize(),
                        color = colors.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
        menuGroups.forEach { group ->
            group.title?.let { title ->
                Text(
                    stringResource(title),
                    Modifier.padding(start = 12.dp, top = 8.dp, end = 12.dp, bottom = 4.dp)
                        .semantics { heading() },
                    color = colors.onSurfaceVariant,
                    style = MaterialTheme.typography.titleSmall,
                )
            }
            group.entries.forEach { entry ->
                val selected = entry.route == currentRoute
                val color = if (selected) colors.primary else colors.onSurface
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (selected) colors.primaryContainer else Color.Transparent)
                        .selectable(selected, onClick = { onSelect(entry.route) })
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(entry.icon, contentDescription = null, modifier = Modifier.size(20.dp), tint = color)
                    Text(
                        stringResource(entry.title),
                        color = color,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    )
                }
            }
        }
    }
}
