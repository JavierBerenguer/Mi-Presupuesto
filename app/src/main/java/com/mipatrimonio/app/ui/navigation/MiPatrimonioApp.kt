package com.mipatrimonio.app.ui.navigation

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.padding
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.mipatrimonio.app.R
import com.mipatrimonio.app.AutomationNavigationRequest
import com.mipatrimonio.app.ui.budgets.BudgetsScreen
import com.mipatrimonio.app.ui.components.BottomNavBar
import com.mipatrimonio.app.ui.components.SecondaryTopBar
import com.mipatrimonio.app.ui.home.HomeScreen
import com.mipatrimonio.app.ui.portfolio.PortfolioScreen
import com.mipatrimonio.app.ui.portfolio.ProductDetailScreen
import com.mipatrimonio.app.ui.portfolio.RumboPanelScreen
import com.mipatrimonio.app.ui.movements.EntryFormScreen
import com.mipatrimonio.app.ui.movements.MovementsScreen
import com.mipatrimonio.app.ui.movements.SourceFilter
import com.mipatrimonio.app.ui.more.MoreScreen
import com.mipatrimonio.app.ui.accounts.AccountsScreen
import com.mipatrimonio.app.ui.settings.CategoriesScreen
import com.mipatrimonio.app.ui.settings.NotificationSettingsScreen
import com.mipatrimonio.app.ui.settings.NotificationDiagnosticsScreen
import com.mipatrimonio.app.ui.settings.PendingProposalsScreen
import com.mipatrimonio.app.ui.settings.SettingsScreen
import com.mipatrimonio.app.ui.recurring.RecurringFormScreen
import com.mipatrimonio.app.ui.recurring.RecurringListScreen
import com.mipatrimonio.app.ui.backup.BackupScreen
import com.mipatrimonio.app.ui.importer.TradeRepublicImportScreen
import com.mipatrimonio.app.ui.importer.NeverlessImportScreen
import com.mipatrimonio.app.ui.automation.AutomationScreen
import com.mipatrimonio.app.ui.automation.ConfigureRuleScreen
import com.mipatrimonio.app.ui.automation.TeachStructureScreen
import com.mipatrimonio.app.ui.automation.StructureDetailScreen
import com.mipatrimonio.app.ui.sync.SyncScreen

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MiPatrimonioApp(
    navigationRequest: AutomationNavigationRequest? = null,
    onNavigationRequestConsumed: () -> Unit = {},
) {
    val navController = rememberNavController()
    var automationPermissionRequested by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(navigationRequest) {
        navigationRequest?.let { request ->
            navController.navigate(Rutas.automatizacionNotificaciones(request.initialTab)) {
                popUpTo(Destino.rutaInicial) { inclusive = false }
                launchSingleTop = true
            }
            onNavigationRequestConsumed()
        }
    }
    val entry by navController.currentBackStackEntryAsState()
    val route = entry?.destination?.route
    val destino = Destino.entries.firstOrNull { it.ruta == route }
    val isMain = destino != null && destino in Destino.principales
    val hasOwnTopBar = route == Rutas.APUNTE || route == Rutas.ESTRUCTURA || destino == Destino.Inicio || destino == Destino.Movimientos ||
        destino == Destino.Presupuesto || destino == Destino.Cartera

    Scaffold(
        contentWindowInsets = if (hasOwnTopBar) WindowInsets(0) else ScaffoldDefaults.contentWindowInsets,
        topBar = {
            if (!hasOwnTopBar) {
                if (route != null && !isMain) {
                    SecondaryTopBar(
                        title = stringResource(titleFor(route, destino)),
                        onBack = { navController.popBackStack() },
                    )
                } else {
                    TopAppBar(title = { Text(stringResource(titleFor(route, destino))) })
                }
            }
        },
        bottomBar = {
            destino?.takeIf { isMain }?.let { selected ->
                BottomNavBar(selected = selected, onSelected = { item ->
                    navController.navigate(item.ruta) {
                        popUpTo(Destino.rutaInicial) { saveState = true }
                        launchSingleTop = true
                        restoreState = true
                    }
                })
            }
        },
    ) { padding ->
        AppNavHost(
            navController = navController,
            modifier = Modifier.padding(padding).consumeWindowInsets(padding),
            automationPermissionRequested = automationPermissionRequested,
            onAutomationPermissionRequested = { automationPermissionRequested = true },
        )
    }
}

private fun titleFor(route: String?, destino: Destino?): Int = when {
    destino != null -> destino.titulo
    route == Rutas.CUENTAS -> R.string.nav_cuentas
    route == Rutas.CATEGORIAS -> R.string.nav_categorias
    route == Rutas.NOTIFICACIONES -> R.string.notif_settings_title
    route == Rutas.PROPUESTAS -> R.string.notif_proposals_title
    route == Rutas.AUTOMATIZACION_NOTIFICACIONES || route == Rutas.AUTOMATIZACION_NOTIFICACIONES_ROUTE -> R.string.auto_title
    route == Rutas.ENSENAR_NOTIFICACION -> R.string.auto_teach
    route == Rutas.CONFIGURAR_REGLA -> R.string.auto_configure_merchant
    route == Rutas.DIAGNOSTICO_NOTIFICACIONES -> R.string.notif_diagnostics_title
    route == Rutas.AJUSTES -> R.string.nav_ajustes
    route == Rutas.RECURRENTES -> R.string.recurring_title
    route == Rutas.COPIAS -> R.string.backup_nav_title
    route == Rutas.IMPORTAR_TRADE_REPUBLIC -> R.string.import_tr_nav_title
    route == Rutas.IMPORTAR_NEVERLESS -> R.string.neverless_title
    route == Rutas.RECURRENTE -> R.string.recurring_edit
    route == Rutas.SINCRONIZACION -> R.string.sync_title
    route == Rutas.PRODUCTO_CARTERA -> R.string.cartera_products
    route == Rutas.PANEL_RUMBO -> R.string.rumbo_panel_title
    else -> R.string.app_name
}

@Composable
private fun AppNavHost(
    navController: NavHostController,
    modifier: Modifier,
    automationPermissionRequested: Boolean,
    onAutomationPermissionRequested: () -> Unit,
) {
    val idArg = listOf(navArgument("id") { type = NavType.StringType })
    fun idOf(entry: androidx.navigation.NavBackStackEntry): String? =
        entry.arguments?.getString("id")?.takeIf { it != Rutas.NUEVO }

    NavHost(navController, startDestination = Destino.rutaInicial, modifier = modifier) {
        composable(Destino.Inicio.ruta) {
            HomeScreen(
                onOpenAccounts = { navController.navigate(Rutas.CUENTAS) },
                onOpenPortfolio = {
                    navController.navigate(Destino.Cartera.ruta) {
                        popUpTo(Destino.rutaInicial) { saveState = true }
                        launchSingleTop = true
                        restoreState = true
                    }
                },
                onOpenSync = { navController.navigate(Rutas.SINCRONIZACION) },
                onOpenAutomaticMovements = {
                    navController.navigate(Destino.Movimientos.ruta) { launchSingleTop = true }
                    navController.currentBackStackEntry?.savedStateHandle?.set(
                        Rutas.MOVEMENT_SOURCE_KEY,
                        SourceFilter.AUTOMATICOS.name,
                    )
                },
            )
        }
        composable(Destino.Movimientos.ruta) { entry ->
            MovementsScreen(
                onNewEntry = { navController.navigate(Rutas.apunte(null)) },
                onEditEntry = { navController.navigate(Rutas.apunte(it)) },
                onOpenAccounts = { navController.navigate(Rutas.CUENTAS) },
                onOpenInvestment = { target ->
                    if (target.startsWith("product:")) {
                        navController.navigate(Rutas.productoCartera(target.removePrefix("product:")))
                    } else {
                        navController.navigate(Rutas.apunte("investment:$target"))
                    }
                },
                initialSource = entry.savedStateHandle.remove<String>(Rutas.MOVEMENT_SOURCE_KEY)
                    ?.let(SourceFilter::valueOf),
            )
        }
        composable(Destino.Presupuesto.ruta) { BudgetsScreen() }
        composable(Destino.Cartera.ruta) {
            PortfolioScreen(
                onConnect = { navController.navigate(Rutas.SINCRONIZACION) },
                onOpenProduct = { navController.navigate(Rutas.productoCartera(it)) },
                onOpenRumboPanel = { navController.navigate(Rutas.PANEL_RUMBO) },
                onImportTradeRepublic = { navController.navigate(Rutas.IMPORTAR_TRADE_REPUBLIC) },
                onImportNeverless = { navController.navigate(Rutas.IMPORTAR_NEVERLESS) },
            )
        }
        composable(Destino.Mas.ruta) {
            MoreScreen(onNavigate = { navController.navigate(it) })
        }
        composable(Rutas.AJUSTES) {
            SettingsScreen(onNavigate = { navController.navigate(it) })
        }
        composable(Rutas.CUENTAS) { AccountsScreen() }
        composable(Rutas.CATEGORIAS) { CategoriesScreen() }
        composable(Rutas.NOTIFICACIONES) {
            NotificationSettingsScreen(
                onOpenDiagnostics = { navController.navigate(Rutas.DIAGNOSTICO_NOTIFICACIONES) },
            )
        }
        composable(Rutas.DIAGNOSTICO_NOTIFICACIONES) { NotificationDiagnosticsScreen() }
        composable(Rutas.PROPUESTAS) { PendingProposalsScreen() }
        composable(
            Rutas.AUTOMATIZACION_NOTIFICACIONES_ROUTE,
            arguments = listOf(navArgument("tab") {
                type = NavType.StringType
                defaultValue = com.mipatrimonio.app.MainActivity.TAB_PENDING
            }),
        ) { entry ->
            AutomationScreen(
                initialTab = entry.arguments?.getString("tab"),
                permissionAlreadyRequested = automationPermissionRequested,
                onPermissionRequested = onAutomationPermissionRequested,
                onTeach = { navController.navigate(Rutas.ensenarNotificacion(it)) },
                onConfigureRule = { navController.navigate(Rutas.configurarRegla(it)) },
                onOpenStructure = { navController.navigate(Rutas.estructura(it)) },
                onOpenNotificationSettings = { navController.navigate(Rutas.NOTIFICACIONES) },
            )
        }
        composable(Rutas.ENSENAR_NOTIFICACION, idArg) { entry ->
            TeachStructureScreen(entry.arguments?.getString("id").orEmpty(), onDone = { navController.popBackStack() })
        }
        composable(Rutas.CONFIGURAR_REGLA, idArg) { entry ->
            ConfigureRuleScreen(entry.arguments?.getString("id").orEmpty(), onDone = { navController.popBackStack() })
        }
        composable(Rutas.ESTRUCTURA, idArg) { entry ->
            StructureDetailScreen(entry.arguments?.getString("id").orEmpty(), onBack = { navController.popBackStack() })
        }
        composable(Rutas.RECURRENTES) {
            RecurringListScreen(
                onNew = { navController.navigate(Rutas.recurrente(null)) },
                onEdit = { navController.navigate(Rutas.recurrente(it)) },
            )
        }
        composable(Rutas.COPIAS) {
            BackupScreen(onOpenTradeRepublic = { navController.navigate(Rutas.IMPORTAR_TRADE_REPUBLIC) })
        }
        composable(Rutas.IMPORTAR_TRADE_REPUBLIC) { TradeRepublicImportScreen() }
        composable(Rutas.IMPORTAR_NEVERLESS) { NeverlessImportScreen() }
        composable(Rutas.RECURRENTE, idArg) { entry ->
            RecurringFormScreen(ruleId = idOf(entry), onDone = { navController.popBackStack() })
        }
        composable(Rutas.APUNTE, idArg) { entry ->
            EntryFormScreen(
                entryId = idOf(entry),
                onDone = { navController.popBackStack() },
                onOpenAccounts = { navController.navigate(Rutas.CUENTAS) },
                onOpenCategories = { navController.navigate(Rutas.CATEGORIAS) },
                onConfigureMerchant = { navController.navigate(Rutas.configurarRegla(it)) },
                onOpenProduct = { navController.navigate(Rutas.productoCartera(it)) },
            )
        }
        composable(Rutas.SINCRONIZACION) { SyncScreen() }
        composable(Rutas.PRODUCTO_CARTERA, idArg) { entry ->
            ProductDetailScreen(entry.arguments?.getString("id").orEmpty())
        }
        composable(Rutas.PANEL_RUMBO) {
            RumboPanelScreen(onOpenSync = { navController.navigate(Rutas.SINCRONIZACION) })
        }
    }
}
