package com.mipatrimonio.app.ui.navigation

import com.mipatrimonio.app.MainActivity
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDrawerState
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mipatrimonio.app.ui.common.LocalOnly
import com.mipatrimonio.app.ui.common.PortfolioEditable
import com.mipatrimonio.app.ui.portfolio.ProductFormScreen
import com.mipatrimonio.app.ui.portfolio.NewOperation
import com.mipatrimonio.app.ui.goals.WealthTargetScreen
import com.mipatrimonio.app.ui.portfolio.PeriodicScreen
import com.mipatrimonio.app.ui.portfolio.MonthlyReturnsScreen
import com.mipatrimonio.app.ui.portfolio.OperationScreen
import com.mipatrimonio.app.ui.portfolio.PortfolioAction
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.mipatrimonio.app.R
import com.mipatrimonio.app.AutomationNavigationRequest
import com.mipatrimonio.app.domain.model.TransactionType
import com.mipatrimonio.app.ui.budgets.BudgetsScreen
import com.mipatrimonio.app.ui.categories.CategoryBreakdownScreen
import com.mipatrimonio.app.ui.categories.CategoryDetailScreen
import com.mipatrimonio.app.ui.components.BottomNavBar
import com.mipatrimonio.app.ui.components.SecondaryTopBar
import com.mipatrimonio.app.ui.home.HomeScreen
import com.mipatrimonio.app.ui.goals.AllocationGoalScreen
import com.mipatrimonio.app.ui.goals.FundGoalScreen
import com.mipatrimonio.app.ui.goals.MilestonesGoalScreen
import com.mipatrimonio.app.ui.wealth.EmergencyFundScreen
import com.mipatrimonio.app.ui.wealth.MonthScreen
import com.mipatrimonio.app.ui.wealth.MilestonesScreen
import com.mipatrimonio.app.ui.wealth.TaxReportScreen
import com.mipatrimonio.app.ui.portfolio.PortfolioScreen
import com.mipatrimonio.app.ui.portfolio.ProductDetailScreen
import com.mipatrimonio.app.ui.portfolio.OperationsScreen
import com.mipatrimonio.app.ui.portfolio.PerformanceScreen
import com.mipatrimonio.app.ui.movements.EntryFormScreen
import com.mipatrimonio.app.ui.movements.MovementsScreen
import com.mipatrimonio.app.ui.common.appViewModel
import com.mipatrimonio.app.ui.accounts.AccountsScreen
import com.mipatrimonio.app.ui.settings.CategoriesScreen
import com.mipatrimonio.app.ui.settings.NotificationSettingsScreen
import com.mipatrimonio.app.ui.settings.NotificationDiagnosticsScreen
import com.mipatrimonio.app.ui.settings.PendingProposalsScreen
import com.mipatrimonio.app.ui.settings.PriceProvidersScreen
import com.mipatrimonio.app.ui.settings.SettingsScreen
import com.mipatrimonio.app.ui.recurring.RecurringFormScreen
import com.mipatrimonio.app.ui.recurring.RecurringListScreen
import com.mipatrimonio.app.ui.backup.BackupScreen
import com.mipatrimonio.app.ui.importer.TradeRepublicImportScreen
import com.mipatrimonio.app.ui.importer.NeverlessImportScreen
import com.mipatrimonio.app.ui.importer.ImportMenuScreen
import com.mipatrimonio.app.ui.importer.InvestmentImportScreen
import com.mipatrimonio.app.ui.automation.AutomationScreen
import com.mipatrimonio.app.ui.automation.ConfigureRuleScreen
import com.mipatrimonio.app.ui.automation.TeachStructureScreen
import com.mipatrimonio.app.ui.automation.StructureDetailScreen
import com.mipatrimonio.app.ui.sync.SyncScreen
import java.time.YearMonth
import kotlinx.coroutines.launch

// Android puede restaurar una pila guardada por una versión que aún tenía estas pantallas.
private const val LEGACY_MORE_ROUTE = "mas"
internal const val LEGACY_PANEL_ROUTE = "cartera/panel-rumbo"

/** Mes elegido en el detalle desde el que se abre una subcategoría. */
private const val SELECTED_MONTH = "mes-elegido"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MiPatrimonioApp(
    navigationRequest: AutomationNavigationRequest? = null,
    onNavigationRequestConsumed: () -> Unit = {},
) {
    val navController = rememberNavController()
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val menuSyncViewModel = appViewModel { MenuSyncViewModel(it.sync, it.settings) }
    val menuOpen = drawerState.targetValue == DrawerValue.Open
    var syncStatus by remember { mutableStateOf<MenuSyncStatus?>(null) }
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
    val entry = navController.currentBackStackEntryAsState().value
    val route = entry?.destination?.route
    val destino = Destino.principales.firstOrNull { it.ruta == route }
    val area = rememberAreaDeBarra(destino)
    val hasOwnTopBar = destino != null || route == Rutas.APUNTE || route == Rutas.ESTRUCTURA

    LaunchedEffect(entry) {
        if (route == LEGACY_MORE_ROUTE) {
            navController.navigate(Destino.rutaInicial) {
                popUpTo(Destino.rutaInicial) { inclusive = true }
                launchSingleTop = true
            }
        }
        if (route == LEGACY_PANEL_ROUTE) navController.leaveLegacyPanel()
        if (entry != null) drawerState.close()
    }
    AppMenu(
        drawerState = drawerState,
        currentRoute = route,
        syncStatus = syncStatus,
        onOpening = { syncStatus = menuSyncViewModel.readStatus() },
        onNavigate = { selectedRoute ->
            if (entry != null && navController.currentBackStackEntry == entry) {
                val main = Destino.principales.firstOrNull { it.ruta == selectedRoute }
                if (main != null) navController.navigateMain(main)
                else navController.navigate(selectedRoute) { launchSingleTop = true }
            }
        },
    ) {
        Scaffold(
            contentWindowInsets = if (hasOwnTopBar) WindowInsets(0) else ScaffoldDefaults.contentWindowInsets,
            topBar = {
                if (!hasOwnTopBar) {
                    if (route != null) {
                        SecondaryTopBar(
                            title = stringResource(titleFor(route, entry)),
                            onBack = { navController.popBackStack() },
                        )
                    } else {
                        TopAppBar(title = { Text(stringResource(R.string.app_name)) })
                    }
                }
            },
            bottomBar = {
                destino?.let { selected ->
                    BottomNavBar(
                        selected = selected,
                        area = area,
                        onSelected = navController::navigateMain,
                        menuOpen = menuOpen,
                        onMenu = {
                            if (drawerState.isClosed && !menuOpen) {
                                scope.launch { drawerState.open() }
                            }
                        },
                    )
                }
            },
        ) { padding ->
            val config by menuSyncViewModel.preferences.collectAsStateWithLifecycle(initialValue = null)
            CompositionLocalProvider(
                LocalOnly provides (config?.localOnly == true),
                PortfolioEditable provides (config?.canEditPortfolio == true),
            ) {
                AppNavHost(
                    navController = navController,
                    hideAmounts = config?.hideAmounts ?: true,
                    modifier = Modifier.padding(padding).consumeWindowInsets(padding),
                    automationPermissionRequested = automationPermissionRequested,
                    onAutomationPermissionRequested = { automationPermissionRequested = true },
                )
            }
        }
    }
}

/** Sin guardar ni recuperar la pila: el panel se abría desde Cartera y volvería a quedar encima. */
internal fun NavHostController.leaveLegacyPanel() {
    navigate(Destino.Cartera.ruta) {
        popUpTo(Destino.rutaInicial)
        launchSingleTop = true
    }
}

internal fun NavHostController.navigateMain(destination: Destino) {
    navigate(destination.ruta) {
        popUpTo(Destino.rutaInicial) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}

private fun NavHostController.openInvestment(target: String) {
    val route = if (target.startsWith("product:")) {
        Rutas.productoCartera(target.removePrefix("product:"))
    } else {
        Rutas.apunte("investment:$target")
    }
    navigate(route)
}

private fun NavBackStackEntry.operationAction() =
    PortfolioAction.entries.find { it.name == arguments?.getString("accion") }

private fun titleFor(route: String, entry: NavBackStackEntry?): Int = when {
    route == Rutas.NUEVA_OPERACION -> R.string.port_new
    route == Rutas.OPERACION -> {
        val action = entry?.operationAction()
        if (action == PortfolioAction.TRANSFER && entry?.arguments?.getString("operacion") != null)
            R.string.port_edit else action?.title ?: R.string.port_new
    }
    route == Rutas.RENTA -> R.string.tax_title
    route == Rutas.CUENTAS -> R.string.nav_cuentas
    route == Rutas.CATEGORIAS_GESTION -> R.string.menu_edit_categories
    route == Rutas.CATEGORIA -> R.string.nav_categorias
    route == Rutas.NOTIFICACIONES -> R.string.notif_settings_title
    route == Rutas.PROPUESTAS -> R.string.notif_proposals_title
    route == Rutas.PROVEEDORES -> R.string.prov_title
    route == Rutas.AUTOMATIZACION_NOTIFICACIONES || route == Rutas.AUTOMATIZACION_NOTIFICACIONES_ROUTE -> R.string.auto_title
    route == Rutas.ENSENAR_NOTIFICACION -> R.string.auto_teach
    route == Rutas.CONFIGURAR_REGLA -> R.string.auto_configure_merchant
    route == Rutas.DIAGNOSTICO_NOTIFICACIONES -> R.string.notif_diagnostics_title
    route == Rutas.AJUSTES -> R.string.nav_ajustes
    route == Rutas.RECURRENTES -> R.string.recurring_title
    route == Rutas.COPIAS -> R.string.backup_nav_title
    route == Rutas.IMPORTAR -> R.string.import_menu_title
    route == Rutas.IMPORTAR_TRADE_REPUBLIC -> R.string.import_tr_nav_title
    route == Rutas.IMPORTAR_NEVERLESS -> R.string.neverless_title
    route == Rutas.IMPORTAR_MYINVESTOR -> R.string.inv_my
    route == Rutas.IMPORTAR_PLANTILLA -> R.string.inv_template
    route == Rutas.RECURRENTE -> R.string.recurring_edit
    route == Rutas.SINCRONIZACION -> R.string.sync_title
    route == Rutas.OBJETIVO_FONDO -> R.string.goal_fund_title
    route == Rutas.OBJETIVO_HITOS -> R.string.goal_milestones_title
    route == Rutas.OBJETIVO_PATRIMONIO -> R.string.wealth_target_title
    route == Rutas.OBJETIVO_REPARTO -> R.string.alloc_title
    route == Rutas.NUEVO_PRODUCTO -> R.string.product_form_add
    route == Rutas.EDITAR_PRODUCTO -> R.string.product_form_edit
    route == Rutas.REGISTRAR_PRODUCTO || route == Rutas.PRODUCTO_CARTERA -> R.string.cartera_products
    else -> R.string.app_name
}

@Composable
private fun AppNavHost(
    navController: NavHostController,
    hideAmounts: Boolean,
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
                onOpenPortfolio = { navController.navigateMain(Destino.Cartera) },
                onOpenFund = { navController.navigateMain(Destino.Fondo) },
                onOpenSync = { navController.navigate(Rutas.SINCRONIZACION) },
                onOpenAutomation = { undefined ->
                    navController.navigate(Rutas.automatizacionNotificaciones(
                        if (undefined.mostlyNewMerchants) MainActivity.TAB_NEW_MERCHANTS else MainActivity.TAB_PENDING,
                    )) { launchSingleTop = true }
                },
            )
        }
        composable(Destino.Movimientos.ruta) {
            MovementsScreen(
                onNewEntry = { navController.navigate(Rutas.apunte(null)) },
                onEditEntry = { navController.navigate(Rutas.apunte(it)) },
                onOpenAccounts = { navController.navigate(Rutas.CUENTAS) },
                onOpenInvestment = navController::openInvestment,
            )
        }
        composable(Destino.Categorias.ruta) {
            CategoryBreakdownScreen(
                onManage = { navController.navigate(Rutas.CATEGORIAS_GESTION) },
                onOpenCategory = { id, month, type -> navController.navigate(Rutas.categoria(id, month, type)) },
            )
        }
        composable(Destino.Presupuesto.ruta) { BudgetsScreen() }
        composable(Destino.Mes.ruta) {
            MonthScreen(onConnect = { navController.navigate(Rutas.SINCRONIZACION) })
        }
        composable(Destino.Fondo.ruta) {
            EmergencyFundScreen(
                onConnect = { navController.navigate(Rutas.SINCRONIZACION) },
                onEditGoal = { navController.navigate(Rutas.OBJETIVO_FONDO) },
            )
        }
        composable(Destino.Hitos.ruta) {
            MilestonesScreen(
                onConnect = { navController.navigate(Rutas.SINCRONIZACION) },
                onEditMilestones = { navController.navigate(Rutas.OBJETIVO_HITOS) },
                onEditTarget = { navController.navigate(Rutas.OBJETIVO_PATRIMONIO) },
            )
        }
        composable(Destino.Cartera.ruta) {
            PortfolioScreen(
                onConnect = { navController.navigate(Rutas.SINCRONIZACION) },
                onOpenProduct = { navController.navigate(Rutas.productoCartera(it)) },
                onImportTradeRepublic = { navController.navigate(Rutas.IMPORTAR_TRADE_REPUBLIC) },
                onImportNeverless = { navController.navigate(Rutas.IMPORTAR_NEVERLESS) },
                onAddProduct = { navController.navigate(Rutas.NUEVO_PRODUCTO) },
                onEditAllocation = { navController.navigate(Rutas.OBJETIVO_REPARTO) },
            )
        }
        composable(Destino.Operaciones.ruta) {
            OperationsScreen(
                onConnect = { navController.navigate(Rutas.SINCRONIZACION) },
                onOpenInvestment = navController::openInvestment,
                onNew = { navController.navigate(Rutas.NUEVA_OPERACION) },
                onEdit = { action, product, movement ->
                    navController.navigate(Rutas.operacion(action.name, product, movement))
                },
            )
        }
        composable(Rutas.NUEVA_OPERACION) {
            if (PortfolioEditable.current) NewOperation(
                onDismiss = { navController.popBackStack() },
                onAction = { action ->
                    navController.navigate(Rutas.operacion(action.name)) {
                        popUpTo(Rutas.NUEVA_OPERACION) { inclusive = true }
                    }
                },
            )
        }
        composable(Rutas.OPERACION, listOf(
            navArgument("accion") { type = NavType.StringType },
            navArgument("producto") { type = NavType.StringType; nullable = true },
            navArgument("operacion") { type = NavType.StringType; nullable = true },
        )) { entry ->
            val action = entry.operationAction()
            if (PortfolioEditable.current && action != null) {
                val product = entry.arguments?.getString("producto")
                if (action == PortfolioAction.RETURNS) {
                    if (product != null) MonthlyReturnsScreen(product, hideAmounts)
                } else if (action == PortfolioAction.PERIODIC) {
                    PeriodicScreen(product, { navController.popBackStack() }, entry.savedStateHandle)
                } else OperationScreen(action, product, entry.arguments?.getString("operacion")) {
                    navController.popBackStack()
                }
            }
        }
        composable(Destino.Rendimiento.ruta) {
            PerformanceScreen(
                onConnect = { navController.navigate(Rutas.SINCRONIZACION) },
                onOpenPortfolio = { navController.navigateMain(Destino.Cartera) },
            )
        }
        composable(Rutas.RENTA) { TaxReportScreen() }
        composable(LEGACY_MORE_ROUTE) {}
        composable(LEGACY_PANEL_ROUTE) {}
        composable(Rutas.AJUSTES) {
            SettingsScreen(onNavigate = { navController.navigate(it) })
        }
        composable(Rutas.CUENTAS) { AccountsScreen() }
        composable(Rutas.CATEGORIAS_GESTION) { CategoriesScreen() }
        composable(
            Rutas.CATEGORIA,
            arguments = idArg + listOf(
                navArgument("mes") { type = NavType.StringType },
                navArgument("tipo") { type = NavType.StringType },
            ),
        ) { entry ->
            val id = entry.arguments?.getString("id")
            val month = entry.arguments?.getString("mes")?.let { runCatching { YearMonth.parse(it) }.getOrNull() }
            val type = TransactionType.entries.firstOrNull { it.name == entry.arguments?.getString("tipo") }
            if (id == null || month == null || type == null) {
                LaunchedEffect(entry) {
                    if (navController.currentBackStackEntry == entry) navController.popBackStack()
                }
            } else {
                CategoryDetailScreen(
                    categoryId = id,
                    month = month,
                    type = type,
                    onBack = { if (navController.currentBackStackEntry == entry) navController.popBackStack() },
                    onOpenCategory = { category, selected ->
                        navController.navigate(Rutas.categoria(category, month, type))
                        // Fuera de la ruta: con otro patrón, Android no podría restaurar las pilas de versiones anteriores.
                        navController.currentBackStackEntry?.savedStateHandle?.set(SELECTED_MONTH, selected.toString())
                    },
                    onOpenEntry = { navController.navigate(Rutas.apunte(it)) },
                    onOpenInvestment = navController::openInvestment,
                    initialSelection = entry.savedStateHandle.get<String>(SELECTED_MONTH)?.let(YearMonth::parse) ?: month,
                )
            }
        }
        composable(Rutas.NOTIFICACIONES) {
            NotificationSettingsScreen(
                onOpenDiagnostics = { navController.navigate(Rutas.DIAGNOSTICO_NOTIFICACIONES) },
            )
        }
        composable(Rutas.DIAGNOSTICO_NOTIFICACIONES) { NotificationDiagnosticsScreen() }
        composable(Rutas.PROPUESTAS) { PendingProposalsScreen() }
        composable(Rutas.PROVEEDORES) { PriceProvidersScreen() }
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
        composable(Rutas.COPIAS) { BackupScreen() }
        composable(Rutas.IMPORTAR) {
            ImportMenuScreen(
                onTradeRepublic = { navController.navigate(Rutas.IMPORTAR_TRADE_REPUBLIC) { launchSingleTop = true } },
                onNeverless = { navController.navigate(Rutas.IMPORTAR_NEVERLESS) { launchSingleTop = true } },
                onMyInvestor = { navController.navigate(Rutas.IMPORTAR_MYINVESTOR) { launchSingleTop = true } },
                onTemplate = { navController.navigate(Rutas.IMPORTAR_PLANTILLA) { launchSingleTop = true } },
            )
        }
        composable(Rutas.IMPORTAR_TRADE_REPUBLIC) { TradeRepublicImportScreen() }
        composable(Rutas.IMPORTAR_NEVERLESS) { NeverlessImportScreen() }
        composable(Rutas.IMPORTAR_MYINVESTOR) {
            if (PortfolioEditable.current) InvestmentImportScreen(myInvestor = true)
        }
        composable(Rutas.IMPORTAR_PLANTILLA) {
            if (PortfolioEditable.current) InvestmentImportScreen(myInvestor = false)
        }
        composable(Rutas.RECURRENTE, idArg) { entry ->
            RecurringFormScreen(ruleId = idOf(entry), onDone = { navController.popBackStack() })
        }
        composable(Rutas.APUNTE, idArg) { entry ->
            EntryFormScreen(
                entryId = idOf(entry),
                onDone = { navController.popBackStack() },
                onOpenAccounts = { navController.navigate(Rutas.CUENTAS) },
                onOpenCategories = { navController.navigate(Rutas.CATEGORIAS_GESTION) },
                onConfigureMerchant = { navController.navigate(Rutas.configurarRegla(it)) },
                onOpenProduct = { navController.navigate(Rutas.productoCartera(it)) },
            )
        }
        composable(Rutas.SINCRONIZACION) { SyncScreen() }
        composable(Rutas.OBJETIVO_FONDO) { FundGoalScreen(onDone = { navController.popBackStack() }) }
        composable(Rutas.OBJETIVO_HITOS) { MilestonesGoalScreen(onDone = { navController.popBackStack() }) }
        composable(Rutas.OBJETIVO_PATRIMONIO) {
            if (PortfolioEditable.current) WealthTargetScreen(onDone = { navController.popBackStack() })
        }
        composable(Rutas.OBJETIVO_REPARTO) { AllocationGoalScreen(onDone = { navController.popBackStack() }) }
        fun openRegistration(id: String, action: String) {
            navController.navigate("cartera/registrar/$id/$action") {
                popUpTo(Rutas.NUEVO_PRODUCTO) { inclusive = true }
            }
        }
        fun editProduct(id: String) = navController.navigate("cartera/editar/$id")
        listOf(Rutas.NUEVO_PRODUCTO, Rutas.EDITAR_PRODUCTO).forEach { route ->
            composable(route, if (route == Rutas.EDITAR_PRODUCTO) idArg else emptyList()) { entry ->
                ProductFormScreen(
                    productId = idOf(entry), onBack = { navController.popBackStack() },
                    onOperation = { openRegistration(it, "operacion") },
                    onValuation = { openRegistration(it, "valor") },
                )
            }
        }
        val registrationArgs = idArg + navArgument("accion") { type = NavType.StringType }
        listOf(Rutas.PRODUCTO_CARTERA to idArg, Rutas.REGISTRAR_PRODUCTO to registrationArgs).forEach { (route, args) ->
            composable(route, args) { entry ->
                val id = entry.arguments?.getString("id").orEmpty()
                val action = entry.arguments?.getString("accion")
                ProductDetailScreen(
                    id, onEditProduct = { editProduct(id) }, onDeleted = { navController.leaveLegacyPanel() },
                    openValuation = action == "valor", openMovement = action == "operacion",
                    onOperation = { operation, movement ->
                        navController.navigate(Rutas.operacion(operation.name, id, movement))
                    },
                )
            }
        }
    }
}
