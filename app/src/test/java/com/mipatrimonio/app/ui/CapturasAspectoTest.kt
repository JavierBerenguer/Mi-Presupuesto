package com.mipatrimonio.app.ui

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.test.performTextReplacement
import com.mipatrimonio.app.data.db.SyncMovimientoEntity
import com.mipatrimonio.app.data.db.SyncProductoEntity
import com.mipatrimonio.app.data.db.SyncValoracionEntity
import com.mipatrimonio.app.data.sync.AllocationGoal
import com.mipatrimonio.app.data.sync.ExposureRow
import com.mipatrimonio.app.data.sync.FundGoal
import com.mipatrimonio.app.data.sync.Goals
import com.mipatrimonio.app.data.sync.LocalProduct
import com.mipatrimonio.app.domain.calc.motor.CandidatoReparto
import com.mipatrimonio.app.ui.goals.AllocationGoalContent
import com.mipatrimonio.app.ui.goals.FundGoalContent
import com.mipatrimonio.app.ui.goals.GoalsState
import com.mipatrimonio.app.ui.goals.MilestonesGoalContent
import com.mipatrimonio.app.ui.portfolio.ProductDetailContent
import com.mipatrimonio.app.ui.portfolio.ProductFormContent
import com.mipatrimonio.app.ui.portfolio.ProductFormState
import com.mipatrimonio.app.data.sync.SyncRepository
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.DrawerState
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mipatrimonio.app.R
import com.mipatrimonio.app.data.importer.CsvRow
import com.mipatrimonio.app.data.importer.CsvTable
import com.mipatrimonio.app.data.importer.ImportExecutionReport
import com.mipatrimonio.app.data.importer.ImportIssue
import com.mipatrimonio.app.data.importer.ImportRowStatus
import com.mipatrimonio.app.data.importer.ImportedKind
import com.mipatrimonio.app.data.importer.ImportedMovement
import com.mipatrimonio.app.data.importer.NeverlessIssue
import com.mipatrimonio.app.data.importer.NeverlessOperation
import com.mipatrimonio.app.data.importer.NeverlessPlan
import com.mipatrimonio.app.data.importer.NeverlessPreview
import com.mipatrimonio.app.data.importer.NeverlessWarning
import com.mipatrimonio.app.data.importer.PlannedImportRow
import com.mipatrimonio.app.data.importer.TradeRepublicImportPlan
import com.mipatrimonio.app.data.prices.DataProvider
import com.mipatrimonio.app.data.prices.ProviderFailure
import com.mipatrimonio.app.data.prices.ProviderSecret
import com.mipatrimonio.app.data.prices.ProviderSetting
import com.mipatrimonio.app.data.prices.ProviderSettings
import com.mipatrimonio.app.data.prices.ProviderStatus
import com.mipatrimonio.app.data.prices.ProvidersState
import com.mipatrimonio.app.data.repository.UndefinedAutomation
import com.mipatrimonio.app.data.sync.ExposureFraction
import com.mipatrimonio.app.data.sync.Portfolio
import com.mipatrimonio.app.data.sync.PortfolioClass
import com.mipatrimonio.app.data.sync.PortfolioComparison
import com.mipatrimonio.app.data.sync.PortfolioDetailParser
import com.mipatrimonio.app.data.sync.PortfolioExposure
import com.mipatrimonio.app.data.sync.PortfolioHistoryPoint
import com.mipatrimonio.app.data.sync.PortfolioIndex
import com.mipatrimonio.app.data.sync.PortfolioProduct
import com.mipatrimonio.app.data.sync.PortfolioSource
import com.mipatrimonio.app.data.sync.PortfolioSummary
import com.mipatrimonio.app.data.sync.PortfolioTotal
import com.mipatrimonio.app.domain.calc.BudgetCalculator
import com.mipatrimonio.app.domain.calc.CategoryBreakdown
import com.mipatrimonio.app.domain.calc.PortfolioFlow
import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.AccountType
import com.mipatrimonio.app.domain.model.Budget
import com.mipatrimonio.app.domain.model.BudgetCategoryRule
import com.mipatrimonio.app.domain.model.BudgetPeriod
import com.mipatrimonio.app.domain.model.Category
import com.mipatrimonio.app.domain.model.MoneyMath
import com.mipatrimonio.app.domain.model.Transaction
import com.mipatrimonio.app.domain.model.TransactionSource
import com.mipatrimonio.app.domain.model.TransactionType
import com.mipatrimonio.app.domain.usecase.Period
import com.mipatrimonio.app.ui.budgets.BudgetDetail
import com.mipatrimonio.app.ui.budgets.BudgetList
import com.mipatrimonio.app.ui.budgets.BudgetsUiState
import com.mipatrimonio.app.ui.categories.CategoriesBreakdownState
import com.mipatrimonio.app.ui.categories.CategoryBreakdownContent
import com.mipatrimonio.app.ui.categories.CategoryDetailContent
import com.mipatrimonio.app.ui.common.formatDate
import com.mipatrimonio.app.ui.common.formatDecimal
import com.mipatrimonio.app.ui.components.BottomNavBar
import com.mipatrimonio.app.ui.components.SecondaryTopBar
import com.mipatrimonio.app.ui.home.HomeContent
import com.mipatrimonio.app.ui.home.LiquidityCushion
import com.mipatrimonio.app.ui.home.buildHomeState
import com.mipatrimonio.app.ui.importer.ImportMenuScreen
import com.mipatrimonio.app.ui.importer.NeverlessImportContent
import com.mipatrimonio.app.ui.importer.NeverlessImportUiState
import com.mipatrimonio.app.ui.importer.TradeRepublicImportContent
import com.mipatrimonio.app.ui.importer.TradeRepublicImportUiState
import com.mipatrimonio.app.ui.navigation.AppMenu
import com.mipatrimonio.app.ui.navigation.Area
import com.mipatrimonio.app.ui.navigation.Destino
import com.mipatrimonio.app.ui.navigation.MenuSyncStatus
import com.mipatrimonio.app.ui.portfolio.AllocationCard
import com.mipatrimonio.app.ui.portfolio.OperationsContent
import com.mipatrimonio.app.ui.portfolio.PerformanceContent
import com.mipatrimonio.app.ui.portfolio.PortfolioContent
import com.mipatrimonio.app.ui.portfolio.PortfolioPeriod
import com.mipatrimonio.app.ui.portfolio.PortfolioStatus
import com.mipatrimonio.app.ui.portfolio.PortfolioUiState
import com.mipatrimonio.app.ui.portfolio.ProfileCurveCard
import com.mipatrimonio.app.ui.portfolio.ProfileFactsCard
import com.mipatrimonio.app.ui.portfolio.ProfileInsideCard
import com.mipatrimonio.app.ui.portfolio.buildPortfolioEvolution
import com.mipatrimonio.app.ui.portfolio.investmentOperations
import com.mipatrimonio.app.ui.portfolio.signedPercent
import com.mipatrimonio.app.ui.settings.PriceProvidersContent
import com.mipatrimonio.app.ui.settings.ProviderScreenState
import com.mipatrimonio.app.ui.settings.buildPriceProvidersState
import com.mipatrimonio.app.ui.theme.MiPatrimonioTheme
import com.mipatrimonio.app.ui.wealth.EmergencyFundContent
import com.mipatrimonio.app.ui.wealth.MilestonesContent
import com.mipatrimonio.app.ui.wealth.MonthContent
import com.mipatrimonio.app.ui.components.WealthContent
import com.mipatrimonio.app.ui.components.WealthState
import java.io.File
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h2300dp-mdpi")
class CapturasAspectoTest {
    @Test
    @Config(qualifiers = "w390dp-h844dp-mdpi")
    fun menuOscuro() = captureHome("Menu_oscuro", menu = true)

    @Test
    @Config(qualifiers = "w390dp-h844dp-mdpi")
    fun menuClaro() = captureHome("Menu_claro", dark = false, menu = true)

    @Test
    @Config(qualifiers = "w390dp-h844dp-mdpi")
    fun menuLetraGrande() = captureHome("Menu_letra_grande", fontScale = 1.3f, menu = true)

    @Test
    @Config(qualifiers = "w390dp-h844dp-mdpi")
    fun importarOscuro() = capture("Importar_oscuro", true, 1f, null, title = R.string.import_menu_title) {
        ImportMenuScreen({}, {}, {}, {})
    }

    @get:Rule val compose = createComposeRule()
    private val today = LocalDate.of(2026, 12, 23)

    @Test fun inicioOscuro() = captureHome("Inicio_oscuro")
    @Test fun inicioClaro() = captureHome("Inicio_claro", dark = false)

    @Test
    @Config(qualifiers = "w360dp-h2300dp-mdpi")
    fun inicioLetraGrande() = captureHome("Inicio_letra_grande", fontScale = 1.3f)

    @Test fun inicioOculto() = captureHome("Inicio_oculto", hidden = true)
    @Test fun inicioPerdidas() = captureHome("Inicio_perdidas", loss = true)
    @Test fun inicioSinInversiones() = captureHome("Inicio_sin_inversiones", withInvestments = false)

    @Test
    @Config(qualifiers = "w390dp-h1540dp-mdpi")
    fun mesOscuro() = captureWealth("Mes_oscuro", Destino.Mes)

    @Test
    @Config(qualifiers = "w320dp-h1800dp-mdpi")
    fun mesLetraGrande() = captureWealth("Mes_letra_grande", Destino.Mes, fontScale = 1.3f)

    @Test
    @Config(qualifiers = "w390dp-h960dp-mdpi")
    fun fondoOscuro() = captureWealth("Fondo_oscuro", Destino.Fondo)

    @Test
    @Config(qualifiers = "w390dp-h960dp-mdpi")
    fun fondoClaro() = captureWealth("Fondo_claro", Destino.Fondo, dark = false)

    @Test
    @Config(qualifiers = "w390dp-h1380dp-mdpi")
    fun hitosOscuro() = captureWealth("Hitos_oscuro", Destino.Hitos)

    @Test
    @Config(qualifiers = "w390dp-h844dp-mdpi")
    fun patrimonioSinDatos() = captureWealth("Patrimonio_sin_datos", Destino.Mes, includeDetail = false)

    @Test
    @Config(qualifiers = "w390dp-h1380dp-mdpi")
    fun arrastrarLaProyeccionNoAbreElMenu() {
        val state = WealthState(summary(false).copy(detail = wealthDetail()), hidden = false, refreshing = false, failed = false)
        lateinit var drawer: DrawerState
        compose.setContent {
            MiPatrimonioTheme {
                drawer = rememberDrawerState(DrawerValue.Closed)
                AppMenu(drawer, Destino.Hitos.ruta, null, onNavigate = {}) {
                    WealthContent(R.string.wealth_milestones_projection, state, onConnect = {}, onRefresh = {}) { shown, amounts ->
                        MilestonesContent(shown, amounts)
                    }
                }
            }
        }
        // La zona accesible de la barra sobresale 10 dp por cada lado: el arrastre empieza ya dentro.
        compose.onNodeWithContentDescription("Años").performScrollTo()
            .performTouchInput { swipeRight(startX = left + 24.dp.toPx()) }
        compose.runOnIdle { assertTrue(drawer.isClosed) }
        compose.onNodeWithContentDescription("Evolución del patrimonio y de las aportaciones")
            .performScrollTo().performTouchInput { swipeRight() }
        compose.runOnIdle { assertTrue(drawer.isClosed) }
    }

    @Test
    @Config(qualifiers = "w390dp-h1500dp-mdpi")
    fun operacionesOscuro() {
        var opened: String? = null
        captureOperations("Operaciones_oscuro", onOpen = { opened = it }) {
            compose.onNodeWithText("Traspaso · Fondo Europa → Fondo Mundo").performScrollTo().performClick()
            compose.runOnIdle { assertEquals("product:p2", opened) }
            compose.onNodeWithText("Alquiler · Piso en alquiler").performScrollTo().performClick()
            compose.runOnIdle { assertEquals("m2", opened) }
        }
    }

    @Test
    @Config(qualifiers = "w320dp-h1900dp-mdpi")
    fun operacionesLetraGrande() = captureOperations("Operaciones_letra_grande", fontScale = 1.3f)

    @Test
    @Config(qualifiers = "w390dp-h1900dp-mdpi")
    fun aportacionesOscuro() = captureOperations("Aportaciones_oscuro") {
        compose.onNodeWithText("Aportaciones").performClick()
        compose.onNodeWithText("Aportaciones por mes").assertExists()
    }

    @Test
    @Config(qualifiers = "w320dp-h2400dp-mdpi")
    fun aportacionesLetraGrande() = captureOperations("Aportaciones_letra_grande", fontScale = 1.3f) {
        compose.onNodeWithText("Aportaciones").performClick()
    }

    @Test
    @Config(qualifiers = "w390dp-h1000dp-mdpi")
    fun operacionesOculto() = captureOperations("Aportaciones_oculto", hidden = true) {
        compose.onNodeWithText("Aportaciones").performClick()
        compose.onNodeWithText("Muestra los importes para ver la gráfica.").assertExists()
        assertTrue(compose.onAllNodesWithText("€", substring = true).fetchSemanticsNodes().isEmpty())
    }

    @Test
    @Config(qualifiers = "w390dp-h1700dp-mdpi")
    fun rendimientoOscuro() = capturePerformance("Rendimiento_oscuro")

    @Test
    @Config(qualifiers = "w390dp-h1700dp-mdpi")
    fun rendimientoClaro() = capturePerformance("Rendimiento_claro", dark = false)

    @Test
    @Config(qualifiers = "w320dp-h5200dp-mdpi")
    fun rendimientoLetraGrande() = capturePerformance("Rendimiento_letra_grande", fontScale = 1.3f) {
        compose.onAllNodesWithText("Por producto").fetchSemanticsNodes().indices.forEach {
            compose.onAllNodesWithText("Por producto")[it].performScrollTo().performClick()
        }
        compose.onNodeWithText("Más detalles").performScrollTo().performClick()
        compose.onAllNodesWithText("ya vendido").onFirst().assertExists()
        compose.onAllNodesWithText("Mayor caída").onFirst().assertExists()
    }

    @Test
    @Config(qualifiers = "w390dp-h900dp-mdpi")
    fun rendimientoSinHistorial() = capturePerformance(
        "Rendimiento_sin_historial",
        detail = """{"version":1,"fecha":"2026-12-23","nombres":{},"patrimonio":0}""",
    ) {
        compose.onNodeWithText("Todavía no hay cobros anotados.").assertExists()
        compose.onNodeWithText("Ningún producto tiene comisión anual anotada.").assertExists()
    }

    @Test
    @Config(qualifiers = "w390dp-h1250dp-mdpi")
    fun repartoOscuro() = captureAllocation("Reparto_oscuro")

    @Test
    @Config(qualifiers = "w320dp-h1900dp-mdpi")
    fun repartoLetraGrande() = captureAllocation("Reparto_letra_grande", fontScale = 1.3f) {
        val field = compose.onNodeWithText("Importe")
        field.performTextReplacement("1000,5")
        compose.onNodeWithText("Escribe cuánto vas a aportar.").assertDoesNotExist()
        field.performTextReplacement("x")
        compose.onNodeWithText("Escribe cuánto vas a aportar.").assertExists()
        field.performTextReplacement("600")
    }

    @Test
    @Config(qualifiers = "w390dp-h2300dp-mdpi")
    fun productoOscuro() = captureProduct("Producto_oscuro")

    @Test
    @Config(qualifiers = "w390dp-h2300dp-mdpi")
    fun productoPrecioClaro() = captureProduct("Producto_precio_claro", dark = false) {
        compose.onNodeWithText("Precio").performScrollTo().performClick().assertIsSelected()
        compose.onNodeWithContentDescription("Evolución del precio").assertExists()
    }

    @Test
    @Config(qualifiers = "w320dp-h2900dp-mdpi")
    fun productoLetraGrande() = captureProduct("Producto_letra_grande", fontScale = 1.3f)

    @Test
    @Config(qualifiers = "w390dp-h2300dp-mdpi")
    fun productoOculto() = captureProduct("Producto_oculto", hidden = true) {
        compose.onAllNodesWithText("€", substring = true).assertCountEquals(0)
    }

    private fun captureProduct(
        name: String, dark: Boolean = true, fontScale: Float = 1f, hidden: Boolean = false, before: () -> Unit = {},
    ) {
        val product = summary(loss = false).withExposure(countries = 9).products.first { it.id == "p1" }
        val profile = requireNotNull(investmentDetail().profiles).getValue("p1")
        capture(name, dark, fontScale, null, before, title = R.string.prod_facts) {
            Column(
                Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ProfileCurveCard(product, profile, hidden)
                ProfileInsideCard(product, profile)
                ProfileFactsCard(product, profile, hidden)
            }
        }
    }

    private fun captureAllocation(name: String, fontScale: Float = 1f, before: () -> Unit = {}) {
        val detail = investmentDetail()
        capture(name, true, fontScale, Destino.Cartera, before) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
                AllocationCard(requireNotNull(detail.allocation), 537_00L, hidden = false)
            }
        }
    }

    private fun capturePerformance(
        name: String, dark: Boolean = true, fontScale: Float = 1f, detail: String = INVESTMENT_DETAIL, before: () -> Unit = {},
    ) {
        val summary = summary(loss = false).let { base ->
            base.copy(detail = investmentDetail(detail), products = base.products.map { if (it.id == "p3") it.copy(type = "Inmueble") else it })
        }
        val state = WealthState(summary, hidden = false, refreshing = false, failed = false)
        capture(name, dark, fontScale, Destino.Rendimiento, before) {
            WealthContent(R.string.perf_title, state, onConnect = {}, onRefresh = {}) { shown, amounts ->
                PerformanceContent(shown, amounts, onOpenPortfolio = {})
            }
        }
    }

    private fun captureOperations(
        name: String, fontScale: Float = 1f, hidden: Boolean = false, onOpen: (String) -> Unit = {}, before: () -> Unit = {},
    ) {
        val state = WealthState(summary(loss = false).copy(detail = investmentDetail()), hidden, refreshing = false, failed = false)
        fun product(id: String, title: String, type: String) =
            SyncProductoEntity(id, "perfil", title, null, type, "EUR", null, null, "2026-01-01T00:00:00Z")
        fun movement(id: String, productId: String, type: String, day: String, amount: Long, units: String, destination: String? = null) =
            SyncMovimientoEntity(
                id, "perfil", productId, LocalDate.parse(day).toEpochDay(), type, units, amount, null,
                SyncRepository.accountIdToRemoteId("a"), "app", null, null, "2026-01-01T00:00:00Z", destinoId = destination,
            )
        val operations = investmentOperations(
            listOf(
                movement("m1", "p1", "compra", "2026-12-15", 500_00L, "1.3342"),
                movement("m2", "p3", "dividendo", "2026-12-05", 38_40L, "0"),
                movement("m3", "p2", "traspaso", "2026-12-02", 773_00L, "20.51", destination = "p1"),
                movement("m4", "p4", "comision", "2026-11-28", 1_00L, "0"),
                movement("m5", "p4", "venta", "2026-11-28", 1_204_55L, "3"),
                movement("m6", "borrado", "compra", "2026-11-03", 50_00L, "0.5"),
            ),
            listOf(
                product("p1", "Fondo Mundo", "fondo"), product("p2", "Fondo Europa", "fondo"),
                product("p3", "Piso en alquiler", "inmueble"), product("p4", "Acciones tecnología", "accion"),
            ),
            listOf(Account("a", "Bróker", AccountType.INVERSION, "EUR", 0, false, 1)),
        )
        capture(name, true, fontScale, Destino.Operaciones, before) { OperationsContent(state, operations, {}, {}, onOpen) }
    }

    private fun investmentDetail(json: String = INVESTMENT_DETAIL) = requireNotNull(PortfolioDetailParser.parse(JSONObject(json)))

    private fun captureWealth(
        name: String,
        destination: Destino,
        dark: Boolean = true,
        fontScale: Float = 1f,
        includeDetail: Boolean = true,
    ) {
        val summary = summary(loss = false).copy(detail = if (includeDetail) wealthDetail() else null)
        val state = WealthState(summary, hidden = false, refreshing = false, failed = false)
        val cushion = LiquidityCushion(858_000L, 138_300L, 188_300L, BigDecimal("6.2"), BigDecimal("4.6"))
        val title = when (destination) {
            Destino.Fondo -> R.string.wealth_fund
            Destino.Hitos -> R.string.wealth_milestones_projection
            else -> R.string.wealth_month
        }
        capture(name, dark, fontScale, destination, before = {
            val expected = when {
                !includeDetail -> "Abre Mi Patrimonio en el ordenador para que lleguen estos datos."
                destination == Destino.Fondo -> "6.2 meses"
                destination == Destino.Hitos -> "Siguiente hito"
                else -> "Cambio en lo que va de mes"
            }
            compose.onAllNodesWithText(expected).onFirst().assertExists()
        }) {
            WealthContent(title, state, onConnect = {}, onRefresh = {}) { shown, amounts ->
                when (destination) {
                    Destino.Fondo -> EmergencyFundContent(shown, amounts, cushion, "EUR")
                    Destino.Hitos -> MilestonesContent(shown, amounts)
                    else -> MonthContent(shown, amounts)
                }
            }
        }
    }

    private fun wealthDetail() = requireNotNull(PortfolioDetailParser.parse(JSONObject("""
        {
          "version": 1, "fecha": "2026-12-23", "patrimonio": 38650,
          "nombres": {"corriente":"Cuenta corriente", "monetario":"Fondo monetario", "mundo":"Fondo Mundo"},
          "mes": [
            {"mes":"2026-10","inicio":37000,"fin":37650,"ahorro":500,"mercado":150,"nuevo":0,
             "compras":0,"ventas":0,"rendimientos":0,"rentabilidad":0.004,"componentes":[]},
            {"mes":"2026-11","inicio":37650,"fin":37800,"ahorro":400,"mercado":-250,"nuevo":0,
             "compras":0,"ventas":0,"rendimientos":0,"rentabilidad":-0.007,"componentes":[]},
            {"mes":"2026-12","inicio":37800,"fin":38650,"ahorro":500,"mercado":450,"nuevo":-100,
             "compras":500,"ventas":0,"rendimientos":20,"rentabilidad":0.012,
             "componentes":[
               {"id":"mundo","inicio":14510,"fin":15460,"ahorro":0,"mercado":450,"nuevo":0,"compras":500,"ventas":0},
               {"id":"fuera_cuentas","inicio":0,"fin":-100,"ahorro":0,"mercado":0,"nuevo":-100,"compras":0,"ventas":0}
             ]}
          ],
          "fondo":{"liquidez":8580,"cuentas":[{"id":"corriente","valor":5200},{"id":"monetario","valor":3380}],
                   "objetivo":{"importe":8300,"modo":"meses","meses":6,"gastoMensual":1383.33}},
          "hitos":[{"importe":25000,"fecha":"2025-03-15"},{"importe":50000,"fecha":null},{"importe":100000,"fecha":null}],
          "proyeccion":{"valor":38650,"aportado":33200,"ritmoMensual":537}
        }
    """.trimIndent())))

    @Test
    @Config(qualifiers = "w390dp-h960dp-mdpi")
    fun categoriasOscuro() = captureCategories("Categorias_oscuro")

    @Test
    @Config(qualifiers = "w390dp-h960dp-mdpi")
    fun categoriasClaro() = captureCategories("Categorias_claro", dark = false)

    @Test
    @Config(qualifiers = "w320dp-h1350dp-mdpi")
    fun categoriasLetraGrande() = captureCategories("Categorias_letra_grande", fontScale = 1.3f)

    @Test
    @Config(qualifiers = "w390dp-h960dp-mdpi")
    fun categoriaDetalleOscuro() {
        val state = categoriesState()
        val node = requireNotNull(state.breakdown.find("alimentos"))
        capture("Categoria_detalle_oscuro", true, 1f, null, title = R.string.nav_categorias) {
            CategoryDetailContent(state, node, TransactionType.GASTO)
        }
    }

    /** Al elegir otro mes en el gráfico cambian el total, las subcategorías y los apuntes. */
    @Test
    @Config(qualifiers = "w390dp-h960dp-mdpi")
    fun categoriaDetalleOtroMes() {
        val state = categoriesState()
        val node = requireNotNull(state.breakdown.find("alimentos"))
        fun day(date: LocalDate) = formatDate(date)
        capture("Categoria_detalle_otro_mes", true, 1f, null, before = {
            compose.onAllNodesWithText(day(today.minusDays(2))).assertCountEquals(3)
            val chart = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions))
            chart.performTouchInput { click(Offset(width * 10.5f / 12f, height / 2f)) }
            // Una vez como subcategoría y otra como apunte.
            compose.onAllNodesWithText("Restaurantes").assertCountEquals(2)
            compose.onAllNodesWithText("70.80", substring = true).assertCountEquals(2)
            compose.onAllNodesWithText(day(today.minusDays(2))).assertCountEquals(0)
            compose.onAllNodesWithText(day(today.minusMonths(1))).assertCountEquals(3)
        }, title = R.string.nav_categorias) {
            var selected by remember { mutableStateOf(YearMonth.from(today)) }
            CategoryDetailContent(state, node, TransactionType.GASTO, selected, { selected = it })
        }
    }

    private fun captureCategories(name: String, dark: Boolean = true, fontScale: Float = 1f) {
        val state = categoriesState()
        val opened = mutableListOf<Triple<String, YearMonth, TransactionType>>()
        capture(
            name, dark, fontScale, Destino.Categorias,
            before = {
                val toggle = compose.onNodeWithContentDescription("Mostrar subcategorías de Alimentación")
                val row = compose.onNode(hasText("Alimentación") and hasClickAction())
                compose.onNodeWithText("Supermercado").assertDoesNotExist()
                toggle.performScrollTo().assertHeightIsAtLeast(48.dp).performTouchInput { click() }
                compose.onNodeWithText("Supermercado").assertExists()
                compose.onNodeWithText("Sin subcategoría").assertExists()
                compose.onNodeWithContentDescription("Ocultar subcategorías de Alimentación").assertExists()
                assertTrue(opened.isEmpty())
                row.assertHeightIsAtLeast(48.dp).performTouchInput { click() }
                assertEquals(listOf(Triple("alimentos", YearMonth.from(today), TransactionType.GASTO)), opened)
                compose.onNodeWithText("Supermercado").assertExists()
            },
        ) {
            CategoryBreakdownContent(state, {}, { id, month, type -> opened += Triple(id, month, type) })
        }
    }

    private fun categoriesState(): CategoriesBreakdownState {
        val categories = listOf(
            Category("vivienda", "Vivienda", null, 0xFF80CBAE, false, icon = "home"),
            Category("alimentos", "Alimentación", null, 0xFFDFB25C, false, icon = "shopping"),
            Category("supermercado", "Supermercado", "alimentos", 0xFFDFB25C, false),
            Category("restaurantes", "Restaurantes", "alimentos", 0xFFDFB25C, false),
            Category("transporte", "Transporte", null, 0xFF969ED9, false, icon = "car"),
            Category("hogar", "Hogar", null, 0xFFEB9B74, false, icon = "furniture"),
            Category("ocio", "Ocio", null, 0xFF969ED9, false),
        )
        val expenses = listOf(
            Triple("vivienda", 65_000L, 65_000L), Triple("supermercado", 25_270L, 27_770L),
            Triple("restaurantes", 7_750L, 7_080L), Triple("alimentos", 1_000L, 1_000L),
            Triple("transporte", 20_920L, 11_320L), Triple("hogar", 18_700L, 14_430L),
        )
        val names = categories.associate { it.id to it.name }
        val transactions = expenses.flatMap { (id, current, previous) ->
            listOf(
                transaction(id, TransactionType.GASTO, current).copy(categoryId = id, description = names.getValue(id)),
                transaction("$id-antes", TransactionType.GASTO, previous)
                    .copy(date = today.minusMonths(1), categoryId = id, description = names.getValue(id)),
            )
        } + (2L..11L).map { offset ->
            transaction("historia-$offset", TransactionType.GASTO, 20_000L + offset * 900L)
                .copy(date = today.minusMonths(offset), categoryId = "supermercado")
        }
        return CategoriesBreakdownState(
            CategoryBreakdown.calculate(transactions, categories, "EUR", YearMonth.from(today), today),
            listOf(Account("a", "Cuenta corriente", AccountType.CORRIENTE, "EUR", 0L, false, 1L)),
            categories, "EUR", false,
        )
    }

    @Test
    @Config(qualifiers = "w390dp-h2300dp-mdpi")
    fun inversionesOscuro() = capturePortfolio("Inversiones_oscuro") {
        compose.onAllNodes(hasText("La app incluye", substring = true)).assertCountEquals(0)
        val total = summary(loss = false).total
        compose.onNodeWithText(MoneyMath.format(total.valueMinor, "EUR")).assertExists()
        selectReturnCurve()
        compose.onNodeWithText("Máx").performScrollTo().performClick()
        val rate = BigDecimal(total.gainMinor).divide(BigDecimal(total.contributedMinor), MoneyMath.CONTEXT)
        val label = signedPercent(rate)
        compose.onNodeWithText("$label desde el inicio", substring = true).assertExists()
        compose.onNodeWithText(label).assertExists()
        compose.onNode(hasText("MSCI World") and hasClickAction()).assertIsSelected()
        compose.onNode(hasText("S&P 500") and hasClickAction()).performClick().assertIsSelected()
        compose.onNode(hasText("MSCI World") and hasClickAction()).assertIsSelected()
        compose.onAllNodes(hasText("Por delante", substring = true)).assertCountEquals(2)
        compose.onNode(hasText("MSCI World") and hasClickAction()).performClick().assertIsNotSelected()
        compose.onAllNodes(hasText("Por delante", substring = true)).assertCountEquals(1)
        compose.onNode(hasText("MSCI World") and hasClickAction()).performClick().assertIsSelected()
    }

    @Test fun inversionesOculto() = capturePortfolio("Inversiones_oculto", hidden = true, exposure = true) {
        fun assertNoEuros() {
            compose.onAllNodes(
                hasText("€", substring = true) or hasContentDescription("€", substring = true),
                useUnmergedTree = true,
            ).assertCountEquals(0)
        }

        listOf("Todas", "Neverless").forEach { portfolio ->
            compose.onNodeWithText(portfolio).performScrollTo().performClick().assertIsSelected()
            val curve = hasContentDescription("Evolución del valor de las inversiones.")
            val chartAmounts = compose.onAllNodes(
                hasText("••••") and hasAnyAncestor(curve),
                useUnmergedTree = true,
            )
            compose.onNode(curve).performScrollTo()
            val axisLabels = chartAmounts.fetchSemanticsNodes().size
            assertTrue(axisLabels > 0)
            compose.onNode(curve).performTouchInput { click() }
            chartAmounts.assertCountEquals(axisLabels + 1)

            compose.onNodeWithContentDescription("Ver en cuadrados").performScrollTo().performClick()
            assertNoEuros()
            compose.onNodeWithContentDescription("Ver en anillo").performClick()
            assertNoEuros()
            compose.onNode(hasScrollAction() and hasScrollToNodeAction()).performScrollToNode(hasText("Posiciones"))
            val units = formatDecimal(BigDecimal("0.0271"), 8)
            compose.onAllNodes(hasText("$units unidades"), useUnmergedTree = true).assertCountEquals(0)
            compose.onAllNodes(hasText("•••• unidades"), useUnmergedTree = true)
                .assertCountEquals(if (portfolio == "Todas") 6 else 1)
            assertNoEuros()
        }
        compose.onNodeWithText("Todas").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Ver en cuadrados").performScrollTo().performClick()
        selectReturnCurve()
        compose.onNodeWithText("% desde el inicio", substring = true).assertExists()
        assertNoEuros()
    }

    @Test
    @Config(qualifiers = "w390dp-h2300dp-mdpi")
    fun inversionesClaro() = capturePortfolio("Inversiones_claro", dark = false) { selectReturnCurve() }

    @Test
    @Config(qualifiers = "w360dp-h2300dp-mdpi")
    fun inversionesLetraGrande() = capturePortfolio("Inversiones_letra_grande", fontScale = 1.3f) { selectReturnCurve() }

    @Test
    @Config(qualifiers = "w390dp-h2300dp-mdpi")
    fun inversionesPerdidas() = capturePortfolio("Inversiones_perdidas", loss = true)

    @Test fun inversionesCarteraOscuro() = capturePortfolio("Inversiones_cartera_oscuro", portfolio = "Neverless") {
        selectReturnCurve()
    }

    @Test fun inversionesCarteraClaro() = capturePortfolio("Inversiones_cartera_claro", dark = false, portfolio = "Trade Republic") {
        selectReturnCurve()
    }

    @Test fun inversionesPestanasEligenCartera() {
        val chosen = mutableListOf<String?>()
        capturePortfolio("Inversiones_pestanas", portfolio = "Neverless", onSelectPortfolio = { chosen += it }) {
            compose.onNodeWithText("Neverless").assertIsSelected()
            listOf("Todas", "Trade Republic", "Neverless", "Equito").forEach { compose.onNodeWithText(it).performScrollTo().performClick() }
        }
        assertEquals(listOf(null, "Trade Republic", "Neverless", "Equito"), chosen)
    }

    @Test fun inversionesImportarExportar() {
        var calls = ""
        capturePortfolio("Inversiones_importar", onImportTradeRepublic = { calls += "t" }, onImportNeverless = { calls += "n" }, onExport = { calls += "e" }) {
            compose.onNode(hasScrollAction() and hasScrollToNodeAction()).performScrollToNode(hasText("Posiciones"))
            compose.onNodeWithContentDescription("Exportar posiciones").performScrollTo().performClick()
            compose.onNodeWithContentDescription("Importar operaciones").performClick()
            compose.onNodeWithText("Importar Trade Republic").performClick()
            compose.onNodeWithContentDescription("Importar operaciones").performClick()
            compose.onNodeWithText("Importar Neverless").performClick()
        }
        assertEquals("etn", calls)
    }

    @Test fun inversionesSinDatos() = capturePortfolio("Inversiones_sin_datos", withInvestments = false)

    @Test fun inversionesUnaOperacion() = capturePortfolio("Inversiones_una_operacion", pendingOperations = 1) {
        compose.onNodeWithText("La app incluye 1 operación posterior.").assertExists()
    }

    @Test
    @Config(qualifiers = "w320dp-h2300dp-mdpi")
    fun inversionesOperacionesLetraGrande() = capturePortfolio(
        "Inversiones_operaciones_letra_grande", fontScale = 1.3f, pendingOperations = 12,
    ) {
        compose.onNodeWithText("La app incluye 12 operaciones posteriores.").assertExists()
    }

    @Test
    @Config(qualifiers = "w390dp-h2300dp-mdpi")
    fun inversionesAnillo() = capturePortfolio("Inversiones_anillo") {
        compose.onNodeWithContentDescription("Ver en anillo").performClick()
    }

    @Test
    @Config(qualifiers = "w390dp-h3000dp-mdpi")
    fun inversionesTodosLosPaises() = capturePortfolio("Inversiones_todos_los_paises", exposure = true, countries = 55) {
        compose.onNodeWithText("País").performScrollTo().performClick()
        compose.onNodeWithText("Qué hay en «Otros»").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w390dp-h3000dp-mdpi")
    fun inversionesPaisesAgrupados() = capturePortfolio("Inversiones_paises_agrupados", dark = false, exposure = true, countries = 55) {
        compose.onNodeWithText("País").performScrollTo().performClick()
        compose.onNodeWithText("Agrupar menores del 1 %").performClick().assertIsOn()
        compose.onNodeWithText("Qué hay en «Otros»").performScrollTo().performClick()
        compose.onNodeWithText("País 55").assertExists()
    }

    @Test fun inversionesReparto() = capturePortfolio("Inversiones_reparto", exposure = true) {
        compose.onNodeWithText("País").performScrollTo().performClick()
        selectReturnCurve()
    }

    @Test
    @Config(qualifiers = "w320dp-h2600dp-mdpi")
    fun inversionesRepartoLetraGrande() = capturePortfolio("Inversiones_reparto_letra_grande", dark = false, fontScale = 1.3f, exposure = true) {
        compose.onNodeWithContentDescription("Ver en anillo").performClick()
        compose.onNodeWithText("Sector").performScrollTo().performClick()
        selectReturnCurve()
    }

    @Test fun presupuestosOscuro() = captureBudgets("Presupuestos_oscuro")
    @Test fun presupuestosClaro() = captureBudgets("Presupuestos_claro", dark = false)
    @Test
    @Config(qualifiers = "w360dp-h2300dp-mdpi")
    fun presupuestosLetraGrande() = captureBudgets("Presupuestos_letra_grande", fontScale = 1.3f)
    @Test fun presupuestosSuperado() = captureBudgets("Presupuestos_superado", exceeded = true)
    @Test fun presupuestosOculto() = captureBudgets("Presupuestos_oculto", hidden = true)
    @Test fun detallePresupuestoOscuro() = captureBudgets("Detalle_presupuesto_oscuro", detail = true)
    @Test fun detallePresupuestoClaro() = captureBudgets("Detalle_presupuesto_claro", detail = true, dark = false)
    @Test
    @Config(qualifiers = "w360dp-h2300dp-mdpi")
    fun detallePresupuestoLetraGrande() = captureBudgets("Detalle_presupuesto_letra_grande", detail = true, fontScale = 1.3f)
    @Test fun detallePresupuestoSuperado() = captureBudgets("Detalle_presupuesto_superado", detail = true, exceeded = true)
    @Test fun detallePresupuestoOculto() = captureBudgets("Detalle_presupuesto_oculto", detail = true, hidden = true)
    @Test fun neverlessNovedades() = captureNeverless("Neverless_novedades")
    @Test fun neverlessSinNovedades() = captureNeverless("Neverless_sin_novedades", new = false)
    @Test fun neverlessAvisos() = captureNeverless("Neverless_avisos", warnings = true)
    @Test fun neverlessOculto() = captureNeverless("Neverless_oculto", hidden = true)
    @Test fun tradeRepublicNovedades() = captureTradeRepublic("TradeRepublic_novedades")
    @Test fun tradeRepublicSinNovedades() = captureTradeRepublic("TradeRepublic_sin_novedades", new = false)
    @Test fun tradeRepublicAvisos() = captureTradeRepublic("TradeRepublic_avisos", warnings = true)
    @Test fun tradeRepublicOculto() = captureTradeRepublic("TradeRepublic_oculto", hidden = true)

    @Test fun proveedoresOscuro() = captureProviders("Proveedores_oscuro")
    @Test fun proveedoresClaro() = captureProviders("Proveedores_claro", dark = false)
    @Test fun proveedoresLetraGrande() = captureProviders("Proveedores_letra_grande", fontScale = 1.3f)

    private fun captureProviders(name: String, dark: Boolean = true, fontScale: Float = 1f) {
        val secret = ProviderSecret("clave-que-no-se-ve")
        val data = ProvidersState(
            ProviderSettings(mapOf(
                DataProvider.MORNINGSTAR to ProviderSetting(false, 1),
                DataProvider.EODHD to ProviderSetting(true, 3, secret),
            )),
            mapOf(DataProvider.YAHOO to ProviderStatus(null), DataProvider.EODHD to ProviderStatus(ProviderFailure.LIMIT)),
        )
        capture(name, dark, fontScale, null, title = R.string.prov_title) {
            PriceProvidersContent(buildPriceProvidersState(data, ProviderScreenState(loading = false)))
        }
    }

    private fun captureBudgets(
        name: String,
        detail: Boolean = false,
        dark: Boolean = true,
        fontScale: Float = 1f,
        exceeded: Boolean = false,
        hidden: Boolean = false,
    ) {
        val category = Category("studies", "Estudios", null, 0xFF2BB0D1, false, icon = "education")
        val courses = Category("courses", "Cursos", category.id, category.colorArgb, false)
        val supplies = Category("supplies", "Material", category.id, category.colorArgb, false)
        val budget = Budget("b", "Estudios", 20_000L, "EUR", BudgetPeriod.MENSUAL,
            today.minusMonths(5).withDayOfMonth(1), null, 90,
            listOf(BudgetCategoryRule(category.id, true)), false)
        val categories = listOf(category, courses, supplies)
        val movements = listOf(4_000L, 0L, 21_000L, 9_500L, 0L).mapIndexed { index, amount ->
            transaction("h$index", TransactionType.GASTO, amount).copy(
                date = budget.startDate.plusMonths(index.toLong()).plusDays(2),
                categoryId = courses.id,
            )
        } + listOf(
            transaction("course", TransactionType.GASTO, if (exceeded) 20_000L else 10_000L),
            transaction("help", TransactionType.INGRESO, 4_000L),
            transaction("books", TransactionType.GASTO, 6_000L),
        ).mapIndexed { index, row -> row.copy(
            categoryId = if (index == 2) supplies.id else courses.id, date = today.minusDays(9L + index * 5L),
            description = listOf("Matrícula de idiomas", "Ayuda familiar", "Libros")[index],
        ) }
        val history = (5 downTo 0).map {
            BudgetCalculator.status(budget, movements, categories, today.minusMonths(it.toLong()), today)
        }
        val global = budget.copy(id = "global", name = "Presupuesto global", limitMinor = 100_000L, categoryRules = emptyList())
        val globalStatus = BudgetCalculator.status(global, movements, categories, today, today)
        val state = BudgetsUiState(
            loading = false, statuses = listOf(globalStatus, history.last()), budgets = listOf(global, budget),
            transactions = movements, categories = categories, hideAmounts = hidden,
            selectedMonth = YearMonth.from(today), today = today, historyByBudgetId = mapOf(budget.id to history),
        )
        capture(name, dark, fontScale, Destino.Presupuesto, before = {
            if (hidden) assertAmountsHidden(12_000L, 20_000L, 21_000L, 4_000L)
        }) {
            if (detail) BudgetDetail(budget, state, {}, {}, {}, {}, {})
            else BudgetList(state, {}, {}, {}, {})
        }
    }

    private fun captureNeverless(name: String, new: Boolean = true, warnings: Boolean = false, hidden: Boolean = false) {
        val operations = if (new) (0..3).map { index ->
            NeverlessOperation(index + 2, "n$index", listOf("compra", "compra", "venta", "dividendo")[index],
                "btc", today.minusDays(index * 7L + 1), BigDecimal("0.0012"),
                listOf(8_500L, 8_000L, 2_910L, 145L)[index], null, null, "Bitcoin")
        } else emptyList()
        val plan = NeverlessPlan(operations, 118, 0, emptyMap(), 0, 0, emptySet(),
            if (warnings) listOf(NeverlessWarning(NeverlessIssue.INVALID_ROW, 3, today)) else emptyList(),
            mapOf("BTC" to BigDecimal("0.002")))
        val table = CsvTable(listOf("Date"), List(122) { CsvRow(it + 2, mapOf("Date" to today.minusDays(1).toString())) })
        val state = NeverlessImportUiState(preview = NeverlessPreview(plan, "Neverless", table, "p", "a"))
        capture(name, true, 1f, null, before = {
            if (hidden) assertAmountsHidden(8_500L, 8_000L, 2_910L, 145L)
        }, title = R.string.neverless_title) {
            NeverlessImportContent(state, hideAmounts = hidden)
        }
    }

    private fun captureTradeRepublic(name: String, new: Boolean = true, warnings: Boolean = false, hidden: Boolean = false) {
        val account = Account("a", "Trade Republic", AccountType.CORRIENTE, "EUR", 0L, false, 0L)
        val movement = ImportedMovement(
            externalId = "tr", date = today, kind = ImportedKind.INGRESO, amountCents = 1_200L,
            currency = "EUR", description = "Intereses", counterparty = null, isin = null, assetName = null,
            shares = null, price = null, feeCents = 0, taxCents = 0, originalAmountCents = null,
            originalCurrency = null, fxRate = null, mccCode = null, needsReview = false,
            reviewReason = null, rawType = "Interest",
        )
        val rows = listOf(PlannedImportRow(movement,
            if (new) ImportRowStatus.CREATE else ImportRowStatus.ALREADY_IMPORTED,
            cashEffectMinor = if (new) 1_200L else 0L)) +
            if (warnings) listOf(PlannedImportRow(
                movement.copy(externalId = "review", description = "Abono pendiente", needsReview = true),
                ImportRowStatus.REVIEW, reason = "Revisar categoría",
            )) else emptyList()
        val plan = TradeRepublicImportPlan(rows,
            if (warnings) listOf(ImportIssue(3, "Fecha inválida")) else emptyList(), emptyList())
        val state = TradeRepublicImportUiState(loading = false, accounts = listOf(account),
            accountId = account.id, fileName = "extracto.csv", plan = plan)
        capture(name, true, 1f, null, before = {
            if (hidden) assertAmountsHidden(1_200L, 1_234L)
        }, title = R.string.import_tr_nav_title) {
            // El motivo de una fila omitida puede llevar el importe de otro dividendo.
            val report = ImportExecutionReport(1, omitted = 1, omittedByReason = mapOf(
                "Hay un dividendo de este producto el 2026-12-01 con otro importe (${MoneyMath.format(1_234L, "EUR")}): revisa si es el mismo" to 1,
            ))
            TradeRepublicImportContent(if (hidden) state.copy(report = report) else state, hideAmounts = hidden)
        }
    }

    private fun assertAmountsHidden(vararg amounts: Long) {
        amounts.forEach { minor ->
            val amount = MoneyMath.format(minor, "EUR")
            compose.onAllNodes(
                hasText(amount, substring = true) or hasContentDescription(amount, substring = true),
                useUnmergedTree = true,
            ).assertCountEquals(0)
        }
    }

    @Test fun inicioPorDefinir() {
        captureHome("Inicio_por_definir", automation = UndefinedAutomation(notifications = 2, merchants = 1))
    }

    @Test
    @Config(qualifiers = "w390dp-h2300dp-mdpi")
    fun inicioCuadradosOscuro() = captureHomeSquares("Inicio_cuadrados_oscuro")

    @Test
    @Config(qualifiers = "w360dp-h2600dp-mdpi")
    fun inicioCuadradosLetraGrande() = captureHomeSquares("Inicio_cuadrados_letra_grande", dark = false, fontScale = 1.3f)

    @Test
    @Config(qualifiers = "w390dp-h2300dp-mdpi")
    fun inicioCuadradosOculto() = captureHomeSquares("Inicio_cuadrados_oculto", hidden = true)

    private fun captureHomeSquares(name: String, dark: Boolean = true, fontScale: Float = 1f, hidden: Boolean = false) {
        val data = categoriesState()
        val spent = listOf("vivienda" to 65_000L, "supermercado" to 34_020L, "transporte" to 20_920L, "hogar" to 18_700L)
        val state = buildHomeState(
            "EUR", data.accounts,
            spent.map { (id, amount) -> transaction(id, TransactionType.GASTO, amount).copy(categoryId = id) },
            emptyList(), data.categories, emptyList(), today, Period.MES, hideAmounts = hidden,
        )
        capture(name, dark, fontScale, Destino.Inicio, before = {
            compose.onNodeWithContentDescription("Ver en cuadrados").performScrollTo().performClick().assertIsSelected()
            val tile = compose.onNode(hasContentDescription("Vivienda, ", substring = true))
            tile.assertExists().performClick()
            if (hidden) assertAmountsHidden(65_000L, 138_640L)
        }) { HomeContent(state, data.categories) }
    }

    private fun captureHome(
        name: String,
        dark: Boolean = true,
        fontScale: Float = 1f,
        hidden: Boolean = false,
        loss: Boolean = false,
        withInvestments: Boolean = true,
        automation: UndefinedAutomation = UndefinedAutomation(),
        menu: Boolean = false,
        localOnly: Boolean = false,
    ) {
        val state = buildHomeState(
            localOnly = localOnly,
            baseCurrency = "EUR",
            accounts = listOf(Account("a", "Cuenta corriente", AccountType.CORRIENTE, "EUR", 1_133_640L, false, 0L)),
            transactions = listOf(
                transaction("i", TransactionType.INGRESO, 245_000L),
                transaction("g", TransactionType.GASTO, 138_640L),
            ),
            transfers = emptyList(),
            categories = emptyList(),
            budgets = emptyList(),
            today = today,
            period = Period.ANIO,
            hideAmounts = hidden,
            portfolioSummary = if (withInvestments) summary(loss).copy(source = if (localOnly) PortfolioSource.OWN else PortfolioSource.PUBLISHED) else null,
        )
        capture(name, dark, fontScale, Destino.Inicio, menu = menu) {
            HomeContent(state, emptyList(), automation = automation)
        }
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-mdpi")
    fun inversionesLocalesVacias() = capturePortfolio(
        "Inversiones_local_vacia", localOnly = true, withInvestments = false, fontScale = 1.3f,
    ) {
        compose.onNodeWithText("Añadir producto").assertExists()
        compose.onNodeWithText("Conectar con la versión web").assertExists()
        compose.onNodeWithText("Registrar operación").assertDoesNotExist()
    }

    @Test fun inversionesLocales() = capturePortfolio("Inversiones_local", localOnly = true)

    @Test fun inversionesLocalesOcultas() = capturePortfolio(
        "Inversiones_local_oculta", localOnly = true, hidden = true, fontScale = 1.3f,
    ) {
        assertTrue(compose.onAllNodesWithText("€", substring = true).fetchSemanticsNodes().isEmpty())
        compose.onNodeWithText("TIR", substring = true).assertExists()
        compose.onNodeWithText("ordenador", substring = true, ignoreCase = true).assertDoesNotExist()
    }

    @Test fun inicioLocal() = captureHome("Inicio_local", localOnly = true)

    @Test fun inicioLocalSinProductos() = captureHome("Inicio_local_vacio", localOnly = true, withInvestments = false)

    @Test fun formularioLocal() = capture("Producto_local", true, 1.3f, null, title = R.string.product_form_add) {
        ProductFormContent(ProductFormState(product = LocalProduct("Piso en alquiler", "inmueble")))
    }

    @Test fun composicionAMano() = capture("Producto_composicion", true, 1f, null, before = {
        compose.onNodeWithText("Añadir sector").performScrollTo()
    }, title = R.string.product_form_edit) {
        ProductFormContent(ProductFormState(product = LocalProduct(
            "Fondo indexado", "fondo", comision = "0.12", riesgo = 4,
            paises = listOf(ExposureRow("Estados Unidos", "62.5"), ExposureRow("Zona euro", "20")),
            sectores = listOf(ExposureRow("Tecnología", "31")),
        )))
    }

    private val candidates = listOf(
        CandidatoReparto("f", "Fondo indexado", "Renta variable", 12_000.0, true),
        CandidatoReparto("b", "Bonos", "Renta fija", 4_000.0, true),
        CandidatoReparto("c", "Banco", "Efectivo", 3_000.0, null),
    )

    @Test fun objetivoDelFondo() {
        var saved: FundGoal? = null
        captureGoal("Objetivo_fondo", R.string.goal_fund_title, before = {
            compose.onNodeWithText("Guardar").performScrollTo().performClick()
        }) {
            FundGoalContent(FundGoal.Months(java.math.BigDecimal("4.5"), 1_200_00L), GoalsState(Goals()), LiquidityCushion(
                9_000_00L, 1_150_00L, 1_700_00L, java.math.BigDecimal.ONE, null)) { saved = it }
        }
        assertEquals(FundGoal.Months(java.math.BigDecimal("4.5"), 1_200_00L), saved)
    }

    @Test fun objetivoDeHitos() = captureGoal("Objetivo_hitos", R.string.goal_milestones_title, 1.3f) {
        MilestonesGoalContent(listOf(10_000_00L, 25_000_00L, 1_000_000_00L), GoalsState(Goals(), error = "Deja al menos un hito.")) {}
    }

    @Test fun objetivoDelReparto() {
        var saved: AllocationGoal? = null
        val goal = AllocationGoal(weights = mapOf("Renta variable" to 70.toBigDecimal(), "Renta fija" to 30.toBigDecimal()),
            counts = mapOf("c" to true, "ya no existe" to true))
        captureGoal("Objetivo_reparto", R.string.alloc_title, before = {
            // Al dar un porcentaje al efectivo, el banco cuenta solo y ya no hace falta recordarlo.
            compose.onNodeWithText("Renta fija").performScrollTo().performTextReplacement("20")
            compose.onNodeWithText("Efectivo").performScrollTo().performTextReplacement("10")
            compose.onNodeWithText("Bonos").performScrollTo().performClick()
            compose.onNodeWithText("Suman 100 %").assertExists()
            compose.onNodeWithText("Mixtos").assertDoesNotExist()
            compose.onNodeWithText("Mostrar los demás tipos").performScrollTo().performClick()
            compose.onNodeWithText("Mixtos").assertExists()
            compose.onNodeWithText("Guardar").performScrollTo().performClick()
            compose.onNodeWithText("Renta variable").performScrollTo()
        }) { AllocationGoalContent(goal, GoalsState(Goals(), candidates)) { saved = it } }
        assertEquals(mapOf("Renta variable" to 70, "Renta fija" to 20, "Efectivo" to 10), saved?.weights?.mapValues { it.value.toInt() })
        assertEquals(mapOf("b" to false), saved?.counts)
    }

    private fun captureGoal(name: String, title: Int, fontScale: Float = 1f, before: () -> Unit = {}, content: @Composable () -> Unit) =
        capture(name, true, fontScale, null, before, title = title) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) { content() }
        }

    @Test fun fichaManual() = capture("Ficha_local", true, 1f, null, title = R.string.cartera_products) {
        val state = PortfolioUiState(
            loading = false, status = PortfolioStatus.READY, localOnly = true, summary = summary(false).copy(source = PortfolioSource.OWN),
            products = listOf(localProperty),
        )
        ProductDetailContent("p3", state, listOf(
            SyncValoracionEntity("v2", "local", "p3", "2026-12-01", 579_750L, 590_000L),
            SyncValoracionEntity("v1", "local", "p3", "2026-11-01", 575_000L, 590_000L),
        ))
    }

    private val localProperty = SyncProductoEntity(
        "p3", "local", "Piso en alquiler", null, "inmueble", "EUR", null, null, "2026-01-01T00:00:00Z", fuente = "manual",
    )

    private fun capturePortfolio(
        name: String,
        dark: Boolean = true,
        fontScale: Float = 1f,
        loss: Boolean = false,
        withInvestments: Boolean = true,
        portfolio: String? = null,
        pendingOperations: Int = 0,
        localOnly: Boolean = false,
        exposure: Boolean = false,
        countries: Int = 0,
        hidden: Boolean = false,
        onSelectPortfolio: (String?) -> Unit = {},
        onImportTradeRepublic: () -> Unit = {},
        onImportNeverless: () -> Unit = {},
        onExport: () -> Unit = {},
        before: () -> Unit = {},
    ) {
        val summary = if (withInvestments && localOnly) {
            summary(loss).copy(source = PortfolioSource.OWN, history = null, localPricesAt = java.time.Instant.parse("2026-12-15T12:00:00Z"))
        } else if (withInvestments) {
            val whole = summary(loss).withPortfolios().copy(pendingOperations = pendingOperations)
            if (exposure) whole.withExposure(countries) else whole
        } else null
        val selection = mutableStateOf(portfolio)
        val period = mutableStateOf(PortfolioPeriod.ANIO)
        val groupSmall = mutableStateOf(false)
        capture(name, dark, fontScale, Destino.Cartera, before) {
            val state = PortfolioUiState(
                loading = false,
                status = if (summary == null) PortfolioStatus.NO_SUMMARY else PortfolioStatus.READY,
                summary = summary,
                period = period.value,
                portfolio = selection.value,
                hideAmounts = hidden,
                groupSmallExposures = groupSmall.value,
                localOnly = localOnly,
                products = if (localOnly && summary != null) listOf(localProperty) else emptyList(),
            ).let {
                it.copy(
                    evolution = buildPortfolioEvolution(it.shown?.history, period.value, today),
                )
            }
            PortfolioContent(
                state = state,
                onConnect = {},
                onOpenProduct = {},
                onRefresh = {},
                onSelectPeriod = { period.value = it },
                onBuy = {},
                onSelectPortfolio = {
                    selection.value = it
                    onSelectPortfolio(it)
                },
                onGroupSmall = { groupSmall.value = it },
                onImportTradeRepublic = onImportTradeRepublic,
                onImportNeverless = onImportNeverless,
                onExport = onExport,
            )
        }
    }

    private fun selectReturnCurve() {
        compose.onNodeWithText("Rentabilidad").performScrollTo().performClick().assertIsSelected()
        compose.onNodeWithContentDescription("Rentabilidad de tu cartera y de los índices seleccionados.").assertExists()
    }

    private fun PortfolioSummary.withExposure(countries: Int): PortfolioSummary {
        fun parts(vararg rows: Pair<String, String>) = rows.map { ExposureFraction(it.first, BigDecimal(it.second)) }
        val world = PortfolioExposure(
            parts("Norteamérica" to "0.7", "Europa" to "0.2", "Asia" to "0.1"),
            if (countries == 0) parts("Estados Unidos" to "0.66", "Reino Unido" to "0.12", "Japón" to "0.1", "Francia" to "0.08", "Canadá" to "0.04")
            else parts("Estados Unidos" to "0.45") + (2..countries).map { ExposureFraction("País $it", BigDecimal(0.08 * Math.pow(0.86, it - 2.0))) },
            parts("Tecnología" to "0.4", "Finanzas" to "0.25", "Salud" to "0.2", "Consumo discrecional" to "0.15"),
        )
        val unknown = parts("Sin clasificar" to "1").let { PortfolioExposure(it, it, it) }
        return copy(
            products = products.map { it.copy(exposure = if (it.type == "Fondo") world else unknown) },
        )
    }

    private fun PortfolioSummary.withComparison(): PortfolioSummary {
        val points = requireNotNull(history)
        val dates = points.map { it.date }
        val values = points.map { MoneyMath.toDecimal(it.investmentMinor, currency) }
        fun index(id: String, name: String, step: Long) =
            PortfolioIndex(id, name, dates.indices.map { BigDecimal(10_000L + it * step) })
        return copy(comparison = PortfolioComparison(
            dates, values.last(), values,
            listOf(PortfolioFlow(dates.first(), -MoneyMath.toDecimal(total.contributedMinor, currency))),
            listOf(
                index("mundo", "MSCI World", 12), index("sp500", "S&P 500", 18),
                index("6040", "60/40", 7), index("sinriesgo", "Sin riesgo", 4),
            ),
        ))
    }

    private fun capture(
        name: String,
        dark: Boolean,
        fontScale: Float,
        destination: Destino?,
        before: () -> Unit = {},
        title: Int? = null,
        menu: Boolean = false,
        content: @Composable () -> Unit,
    ) {
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                MiPatrimonioTheme(modoOscuro = dark) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        val body: @Composable () -> Unit = {
                            Column(Modifier.fillMaxSize()) {
                                if (title != null) SecondaryTopBar(stringResource(title), {})
                                Box(Modifier.weight(1f)) { content() }
                                if (destination != null) BottomNavBar(destination, destination.area ?: Area.DiaADia, {}, {}, menuOpen = menu)
                            }
                        }
                        if (menu) {
                            AppMenu(
                                rememberDrawerState(DrawerValue.Open),
                                destination?.ruta,
                                MenuSyncStatus(R.string.menu_sync_today, listOf("13:40")),
                                onNavigate = {},
                                content = body,
                            )
                        } else body()
                    }
                }
            }
        }
        before()
        compose.waitForIdle()
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        val module = if (File("src/main").isDirectory) File(".") else File("app")
        val file = File(module, "build/capturas/$name.png")
        file.parentFile?.mkdirs()
        file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        assertTrue(file.isFile && file.length() > 0)
    }

    private fun transaction(id: String, type: TransactionType, amount: Long) = Transaction(
        id, type, amount, "EUR", today.minusDays(2), "a", null, "", "", "",
        TransactionSource.MANUAL, 0L, 0L,
    )

    private fun summary(loss: Boolean): PortfolioSummary {
        val contributed = if (loss) 4_000_000L else 3_320_000L
        val value = 3_865_000L
        val gain = value - contributed
        val rate = if (loss) BigDecimal("-0.03375") else BigDecimal("0.1642")
        val products = listOf(
            product("p1", "Fondo Mundo", "Fondo", 1_546_000L, if (loss) 1_970_000L else 1_290_000L, "412.3", "0.4"),
            product("p2", "Fondo Europa", "Fondo", 773_000L, 700_000L, "205.1", "0.2"),
            product("p3", "Piso en alquiler", "Inmobiliario", 579_750L, 590_000L, "58.9", "0.15"),
            product("p4", "Acciones tecnología", "Acciones", 463_800L, 330_000L, "24", "0.12"),
            product("p5", "Fondo emergentes", "Fondo", 309_200L, 0L, "131.7", "0.08"),
            product("p6", "Bitcoin", "Criptomoneda", 193_250L, 140_000L, "0.0271", "0.05"),
        )
        val classes = products.groupBy { it.type }.map { (type, items) ->
            val total = items.sumOf { it.valueMinor }
            PortfolioClass(type, total, BigDecimal(total).divide(BigDecimal(value), 4, java.math.RoundingMode.HALF_UP))
        }
        val waves = listOf(0L, 3L, -2L, 4L, 1L, -3L, 2L)
        val history = (52 downTo 0).map { week ->
            val drift = (if (loss) 1 else -1) * week * 14_000L
            PortfolioHistoryPoint(today.minusWeeks(week.toLong()), value + drift + if (week == 0) 0L else waves[week % 7] * 9_000L)
        }
        return PortfolioSummary(
            today.toString(), "EUR", PortfolioTotal(value, contributed, gain, rate, rate, 30_000L),
            classes, products, emptyList(), history,
        )
    }

    private fun PortfolioSummary.withPortfolios(): PortfolioSummary {
        val shares = listOf("Trade Republic" to listOf("p1", "p2", "p4", "p5"), "Neverless" to listOf("p6"), "Equito" to listOf("p3"))
        return withComparison().copy(portfolios = shares.map { (name, ids) ->
            val held = products.filter { it.id in ids }
            val value = held.sumOf { it.valueMinor }
            val contributed = held.sumOf { it.contributedMinor }
            val gain = held.sumOf { it.gainMinor }
            val rate = BigDecimal(gain).divide(BigDecimal(contributed), 4, java.math.RoundingMode.HALF_UP)
            fun share(part: Long) = BigDecimal(part).divide(BigDecimal(value), 4, java.math.RoundingMode.HALF_UP)
            Portfolio(name, copy(
                total = PortfolioTotal(value, contributed, gain, rate, rate, 0L),
                classes = held.groupBy { it.type }.map { (type, items) -> items.sumOf { it.valueMinor }.let { PortfolioClass(type, it, share(it)) } },
                products = held.map { it.copy(weight = share(it.valueMinor)) },
                history = history?.map { it.copy(investmentMinor = it.investmentMinor * value / total.valueMinor) },
            ).withComparison())
        })
    }

    private fun product(id: String, name: String, type: String, value: Long, contributed: Long, units: String, weight: String): PortfolioProduct {
        val gain = if (contributed == 0L) 0L else value - contributed
        val rate = if (contributed == 0L) BigDecimal.ZERO else BigDecimal(gain).divide(BigDecimal(contributed), 4, java.math.RoundingMode.HALF_UP)
        return PortfolioProduct(id, name, type, value, contributed, gain, rate, null, BigDecimal(units), null, BigDecimal(weight))
    }
}

/** Cifras inventadas de Operaciones, Rendimiento y reparto objetivo. */
private const val INVESTMENT_DETAIL = """
{
  "version": 1, "fecha": "2026-12-23", "patrimonio": 38650,
  "nombres": {"p1":"Fondo Mundo", "p2":"Fondo Europa", "p3":"Piso en alquiler", "p4":"Acciones tecnología"},
  "aportaciones": {
    "meses": ["2025-09","2026-01","2026-02","2026-04","2026-05","2026-07","2026-10","2026-12"],
    "total": [900,600,450,700,300,520,410,500],
    "productos": [
      {"id":"p1","importes":[900,600,0,700,0,520,0,500]},
      {"id":"p2","importes":[0,0,450,0,300,0,410,0]}
    ],
    "lista": [
      {"fecha":"2026-12-15","id":"p1","importe":500,"valor":508.4},
      {"fecha":"2026-10-06","id":"p2","importe":410,"valor":396.15},
      {"fecha":"2026-10-01","id":"p4","importe":120,"valor":null}
    ]
  },
  "anual": {
    "anos": [2023,2024,2025,2026], "parcial": [true,false,false,true], "cartera": [0.041,-0.062,0.118,0.0913],
    "productos": [
      {"id":"p1","valores":[0.041,-0.062,0.131,0.102],"desde":["2023-04-05",null,null,null],"vendido":[false,false,false,false]},
      {"id":"p4","valores":[null,0.21,-0.034,null],"desde":[null,"2024-02-12",null,null],"vendido":[false,false,false,true]}
    ]
  },
  "indexado": {
    "tuTir": 0.0874,
    "referencias": [
      {"id":"mundo","nombre":"MSCI World","detalle":"ETF de unas 1 400 empresas de 23 países, en euros.","tir":0.1012,"aviso":null},
      {"id":"sp500","nombre":"S&P 500","detalle":"ETF de las 500 mayores empresas de EE. UU., en euros.","tir":0.1265,"aviso":"Tienes aportaciones anteriores a los precios de esta referencia."}
    ],
    "riesgo": [
      {"nombre":"Mi cartera","real":true,"rentTotal":0.194,"cagr":0.0874,"vol":0.112,"sharpe":0.62,"maxDD":-0.098,"desde":"2023-04-05","hasta":"2026-12-23"},
      {"nombre":"100 % bolsa mundial","real":false,"rentTotal":0.312,"cagr":0.1012,"vol":0.141,"sharpe":null,"maxDD":-0.171,"desde":"2023-04-05","hasta":"2026-12-23"}
    ]
  },
  "dividendos": {
    "total": 1184.4, "ultimos12": 522.6, "rentabilidad": 0.0135, "porAno": [["2024",210.3],["2025",451.5],["2026",522.6]],
    "productos": [
      {"id":"p3","total":980.4,"ultimos12":460.8,"sobreValor":0.0795,"sobreCoste":0.0781,"cobros":24,"ultimo":"2026-12-05"},
      {"id":"p4","total":204,"ultimos12":61.8,"sobreValor":null,"sobreCoste":0.0187,"cobros":5,"ultimo":"2026-11-20"}
    ]
  },
  "comisiones": {
    "anual": 46.38, "base": 23190, "terPonderado": 0.002,
    "lineas": [{"nombre":"Fondo Mundo","ter":0.0012,"valor":15460,"anual":18.55},{"nombre":"Fondo Europa","ter":0.0036,"valor":7730,"anual":27.83}]
  },
  "reparto": {
    "por": "clase", "vigilar": 3, "rebalancear": 7, "total": 38650,
    "filas": [
      {"nombre":"Renta variable","valor":30920,"ahora":80,"objetivo":70,"desviacion":10,"estado":"rebalancear","productos":["Fondo Mundo","Fondo Europa","Acciones tecnología","Fondo emergentes","Oro"]},
      {"nombre":"Renta fija","valor":5797.5,"ahora":15,"objetivo":25,"desviacion":-10,"estado":"rebalancear","productos":["Bonos"]},
      {"nombre":"Criptoactivos","valor":1932.5,"ahora":5,"objetivo":5,"desviacion":0,"estado":"ok","productos":["Bitcoin"]}
    ],
    "fuera": ["Piso en alquiler"]
  },
  "fichas": {
    "fechas": ["2026-05-20","2026-06-24","2026-07-22","2026-08-19","2026-09-16","2026-10-14","2026-11-11","2026-12-09","2026-12-23"],
    "productos": [{
      "id":"p1", "etqPrecio":"Valor liquidativo", "etqUnidades":"Participaciones", "papel":"El núcleo de la cartera.", "indiceDetalle":null,
      "datos":[["ISIN","IE00B03HCZ61"],["Índice que replica","MSCI World Net Total Return EUR"],["Entidad","Bróker inventado"],["Fuente del precio","Yahoo Finance · EJEMPLO"]],
      "ter":0.0012, "precioMedio":351.27, "desde":"2025-09-10", "realizado":212.4, "costeVendido":900,
      "alquiler":null, "ventanas":{"1m":0.0121,"3m":-0.0184,"6m":0.0467,"ytd":0.102,"1a":0.1132},
      "serie":{"inicio":1,"valor":[12100,12480,12950,13020,13890,14220,14950,15460],"aportado":[11800,12320,12320,12320,12730,12730,12730,13230],"precio":[352.1,361.4,370.02,366.8,377.15,381.9,379.4,384.6]},
      "dentro":{"fecha":"2026-11-30","fuente":"Morningstar","empresas":1320,"principales":[["Empresa Uno",5.12],["Empresa Dos",4.4]]}
    }]
  }
}
"""
