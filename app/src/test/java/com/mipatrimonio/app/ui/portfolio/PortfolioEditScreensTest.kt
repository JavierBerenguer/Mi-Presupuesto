package com.mipatrimonio.app.ui.portfolio

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.R
import com.mipatrimonio.app.data.db.SyncProductoEntity
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.data.repository.Settings
import com.mipatrimonio.app.data.sync.PortfolioProduct
import com.mipatrimonio.app.data.sync.PortfolioSource
import com.mipatrimonio.app.data.sync.PortfolioSummary
import com.mipatrimonio.app.data.sync.PortfolioSyncTest
import com.mipatrimonio.app.data.sync.PortfolioTotal
import com.mipatrimonio.app.data.sync.Goals
import com.mipatrimonio.app.data.sync.WealthTarget
import com.mipatrimonio.app.ui.goals.WealthTargetContent
import com.mipatrimonio.app.ui.goals.GoalPage
import com.mipatrimonio.app.ui.goals.GoalsState
import com.mipatrimonio.app.testutil.SettingsStoreRule
import com.mipatrimonio.app.ui.components.WealthAmounts
import com.mipatrimonio.app.ui.components.WealthState
import com.mipatrimonio.app.ui.movements.InvestmentMovementDialog
import com.mipatrimonio.app.ui.movements.InvestmentMovementFormViewModel
import com.mipatrimonio.app.ui.navigation.Destino
import com.mipatrimonio.app.ui.navigation.Rutas
import com.mipatrimonio.app.ui.settings.SettingsScreen
import com.mipatrimonio.app.ui.settings.SettingsViewModel
import com.mipatrimonio.app.ui.theme.MiPatrimonioTheme
import com.mipatrimonio.app.ui.wealth.EmergencyFundContent
import com.mipatrimonio.app.ui.wealth.MilestonesContent
import java.math.BigDecimal.ONE
import java.math.BigDecimal.ZERO
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-mdpi")
class PortfolioEditScreensTest {
    @get:Rule(order = 0) val settingsRule = SettingsStoreRule()
    @get:Rule(order = 1) val compose = createComposeRule()

    private val local = Settings("EUR", true)
    private val connected = local.copy(syncProfileId = "profile", syncEmail = "test@example.org")
    private var settings by mutableStateOf(local)
    private val product = PortfolioProduct("p", "Fondo", "fondo", 100, 100, 0, ZERO, null, ONE, 100, ONE)
    private val summary = PortfolioSummary(
        "2026-12-29", "EUR", PortfolioTotal(100, 100, 0, ZERO, null, 0),
        emptyList(), listOf(product), emptyList(), source = PortfolioSource.OWN,
    )

    private fun expectActions(visible: Boolean, vararg labels: Int) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        for (label in labels) {
            val node = compose.onNodeWithText(context.getString(label))
            if (visible) node.assertExists() else node.assertDoesNotExist()
        }
    }

    private fun checkModes(vararg labels: Int) {
        expectActions(true, *labels)
        compose.runOnIdle { settings = connected }
        expectActions(true, *labels)
        compose.runOnIdle { settings = connected.copy(liteMode = true) }
        expectActions(false, *labels)
    }

    @Test fun `ajustes solo muestra el interruptor con sesión y permite activar y desactivar lite`() = runTest {
        val repository = settingsRule.repository
        val model = SettingsViewModel(repository)
        compose.setContent { MiPatrimonioTheme { SettingsScreen(onNavigate = {}, viewModel = model) } }
        expectActions(true, R.string.aj_dark_mode)
        expectActions(false, R.string.aj_lite_mode)
        repository.setSyncEmail(connected.syncEmail)
        expectActions(true, R.string.aj_lite_mode, R.string.aj_lite_mode_note)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val toggle = compose.onNodeWithText(context.getString(R.string.aj_lite_mode))
        toggle.assertIsOff().performClick()
        toggle.assertIsOn().performClick()
        toggle.assertIsOff()
        repository.setSyncEmail(null)
        expectActions(false, R.string.aj_lite_mode)
    }

    @Test fun `añadir el primer producto sin esperar un resumen del ordenador`() {
        compose.setContent {
            MiPatrimonioTheme {
                PortfolioContent(
                    state = PortfolioUiState(
                        loading = false, status = PortfolioStatus.NO_SUMMARY,
                        localOnly = settings.localOnly, canEditPortfolio = settings.canEditPortfolio,
                    ),
                    onConnect = {}, onOpenProduct = {}, onRefresh = {}, onSelectPeriod = {}, onBuy = {},
                    onSelectPortfolio = {}, onGroupSmall = {}, onImportTradeRepublic = {},
                    onImportNeverless = {}, onExport = {},
                )
            }
        }
        checkModes(R.string.product_form_add)
        expectActions(true, R.string.cartera_no_summary)
    }

    @Test
    @Config(qualifiers = "w320dp-h1000dp-mdpi")
    fun `detalle en 320 dp ofrece las cuatro acciones salvo en lite`() {
        val actions = mutableListOf<PortfolioAction>()
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.3f)) {
                MiPatrimonioTheme {
                    val row = SyncProductoEntity(
                        product.id, requireNotNull(settings.investmentProfile), product.name, null, product.type,
                        "EUR", null, null, summary.generated, fuente = "yahoo",
                    )
                    ProductDetailContent(product.id, PortfolioUiState(
                        loading = false, status = PortfolioStatus.READY, products = listOf(row),
                        summary = summary, localOnly = settings.localOnly, canEditPortfolio = settings.canEditPortfolio,
                    ), onOperation = { action, _ -> actions.add(action) })
                }
            }
        }
        val labels = intArrayOf(R.string.ops_transfer, R.string.port_adjust, R.string.port_move, R.string.periodic_title)
        val context = ApplicationProvider.getApplicationContext<Context>()
        labels.forEach { label ->
            compose.onNodeWithText(context.getString(label)).performScrollTo().assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp).performClick()
        }
        compose.runOnIdle { assertEquals(PortfolioAction.entries - PortfolioAction.RETURNS, actions) }
        checkModes(*labels)
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-mdpi")
    fun `operaciones en 320 dp abre el selector salvo en lite`() {
        var opened = false
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.3f)) {
                MiPatrimonioTheme {
                    val state = WealthState(
                        summary, hidden = false, refreshing = false, failed = false,
                        localOnly = settings.localOnly, canEditPortfolio = settings.canEditPortfolio,
                    )
                    OperationsContent(state, emptyList(), {}, {}, {}, onNew = { opened = true })
                }
            }
        }
        val context = ApplicationProvider.getApplicationContext<Context>()
        compose.onNodeWithText(context.getString(R.string.port_new)).assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp).performClick()
        compose.runOnIdle { assertEquals(true, opened) }
        checkModes(R.string.port_new)
    }

    @Test
    @Config(qualifiers = "w320dp-h1000dp-mdpi")
    fun rendimientosSoloEnPrivateEquityFueraDeLite() {
        var type by mutableStateOf("fondo")
        var opened = false
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.3f)) {
                MiPatrimonioTheme {
                    val row = SyncProductoEntity(
                        product.id, requireNotNull(settings.investmentProfile), product.name, null, type, "EUR",
                        null, null, summary.generated, fuente = "manual",
                    )
                    ProductDetailContent(product.id, PortfolioUiState(
                        loading = false, status = PortfolioStatus.READY, products = listOf(row),
                        summary = summary.copy(products = listOf(product.copy(type = type))),
                        localOnly = settings.localOnly, canEditPortfolio = settings.canEditPortfolio,
                    ), onOperation = { action, id -> opened = action == PortfolioAction.RETURNS && id == null })
                }
            }
        }
        expectActions(false, R.string.pe_returns)
        compose.runOnIdle { type = "private_equity" }
        val context = ApplicationProvider.getApplicationContext<Context>()
        compose.onNodeWithText(context.getString(R.string.pe_returns)).performScrollTo().assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp).performClick()
        compose.runOnIdle { assertEquals(true, opened) }
        checkModes(R.string.pe_returns)
    }

    @Test fun `editar producto y valor manual salvo en lite o cuenta presentada como producto`() {
        var id by mutableStateOf(product.id)
        compose.setContent {
            MiPatrimonioTheme {
                val row = SyncProductoEntity(
                    id, requireNotNull(settings.investmentProfile), product.name, null, product.type, "EUR",
                    null, null, "2026-12-29", fuente = "manual",
                )
                ProductDetailContent(id, PortfolioUiState(
                    loading = false, status = PortfolioStatus.READY, products = listOf(row).filter { it.id == product.id },
                    summary = summary.copy(products = listOf(product.copy(id = id))),
                    localOnly = settings.localOnly, canEditPortfolio = settings.canEditPortfolio,
                ))
            }
        }
        checkModes(R.string.common_edit, R.string.common_delete, R.string.valuation_add)
        compose.runOnIdle {
            settings = connected
            id = "cuenta_app:1"
        }
        expectActions(false, R.string.common_edit, R.string.common_delete, R.string.valuation_add)
    }

    @Test
    @Config(qualifiers = "w320dp-h568dp-mdpi")
    fun objetivoPropioConLetraGrande() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val goal = WealthTarget(true, 200L, "Entrada")
        val state = GoalsState(Goals(target = goal))
        var saved: WealthTarget? = null
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.3f)) {
                MiPatrimonioTheme {
                    GoalPage(state, {}) { WealthTargetContent(it.target, state) { saved = it } }
                }
            }
        }
        compose.onNodeWithText("2").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(goal.label).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.wealth_target_switch))
            .performScrollTo().assertIsOn().assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithText(goal.label).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.common_save)).performScrollTo().performClick()
        compose.runOnIdle { assertEquals(goal.copy(active = false), saved) }
    }

    @Test fun `editar objetivos aunque aún no haya hitos ni fondo`() {
        compose.setContent {
            MiPatrimonioTheme {
                val amounts = WealthAmounts(WealthState(
                    summary, hidden = false, refreshing = false, failed = false,
                    localOnly = settings.localOnly, canEditPortfolio = settings.canEditPortfolio,
                ), "")
                Column {
                    EmergencyFundContent(summary, amounts, null, "EUR")
                    MilestonesContent(summary, amounts)
                }
            }
        }
        checkModes(R.string.goal_fund_set, R.string.goal_milestones_edit, R.string.wealth_target_edit)
    }
}

internal class NewOperationDialogTest : PortfolioSyncTest() {
    @get:Rule val compose = createComposeRule()

    @Test fun `volver a abrir compra desde operaciones descarta el importe anterior`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        lateinit var form: InvestmentMovementFormViewModel
        compose.setContent {
            MiPatrimonioTheme {
                val nav = rememberNavController()
                NavHost(nav, startDestination = Destino.Operaciones.ruta) {
                    composable(Destino.Operaciones.ruta) {
                        OperationsContent(
                            WealthState(null, false, false, false, localOnly = true, canEditPortfolio = true),
                            emptyList(), {}, {}, {}, onNew = { nav.navigate(Rutas.NUEVA_OPERACION) },
                        )
                    }
                    composable(Rutas.NUEVA_OPERACION) {
                        NewOperation(
                            onDismiss = { nav.popBackStack() },
                            ordinaryDialog = { dismiss ->
                                form = viewModel<InvestmentMovementFormViewModel> {
                                    InvestmentMovementFormViewModel(sync, LedgerRepository(db), requireAccount = false, today = { day })
                                }
                                InvestmentMovementDialog(requireAccount = false, onDismiss = dismiss, viewModel = form)
                            },
                            onAction = {},
                        )
                    }
                }
            }
        }
        fun openPurchase() {
            compose.onNodeWithText(context.getString(R.string.port_new)).performClick()
            compose.onNodeWithText(context.getString(R.string.port_ordinary)).performClick()
            compose.onNode(isDialog()).assertExists()
            compose.waitUntil(5_000) { !form.uiState.value.loading }
        }
        openPurchase()
        compose.runOnIdle { form.setAmount("123") }
        compose.waitUntil(5_000) { form.uiState.value.values.amount == "123" }
        compose.onNode(hasText(context.getString(R.string.common_cancel)) and hasAnyAncestor(isDialog())).performClick()
        openPurchase()
        compose.runOnIdle { assertEquals("", form.uiState.value.values.amount) }
    }
}
