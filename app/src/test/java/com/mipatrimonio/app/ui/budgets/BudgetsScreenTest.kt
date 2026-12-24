package com.mipatrimonio.app.ui.budgets

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.db.SyncMovimientoEntity
import com.mipatrimonio.app.data.db.SyncProductoEntity
import com.mipatrimonio.app.data.db.toEntity
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.data.sync.SyncRepository
import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.AccountType
import com.mipatrimonio.app.domain.model.Budget
import com.mipatrimonio.app.domain.model.BudgetCategoryRule
import com.mipatrimonio.app.domain.model.BudgetPeriod
import com.mipatrimonio.app.domain.model.Category
import com.mipatrimonio.app.domain.model.InvestmentKind
import com.mipatrimonio.app.domain.model.Transaction
import com.mipatrimonio.app.domain.model.TransactionSource
import com.mipatrimonio.app.domain.model.TransactionType
import com.mipatrimonio.app.testutil.SettingsStoreRule
import com.mipatrimonio.app.ui.common.formatDate
import com.mipatrimonio.app.ui.theme.MiPatrimonioTheme
import java.time.LocalDate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-mdpi")
class BudgetsScreenTest {
    @get:Rule(order = 0)
    val settingsRule = SettingsStoreRule()

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val restoration by lazy { StateRestorationTester(compose) }
    private val today = LocalDate.of(2026, 3, 15)
    private lateinit var db: AppDatabase
    private lateinit var ledger: LedgerRepository

    @Before
    fun setUp() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        ledger = LedgerRepository(db)
        ledger.saveAccount(Account("cuenta", "Cuenta", AccountType.CORRIENTE, "EUR", 0L, false, 1L))
        ledger.saveCategory(category("ocio", "Ocio"))
        ledger.saveCategory(category("cine", "Cine", "ocio"))
        ledger.saveCategory(category("restaurante", "Restaurante", "ocio"))
        ledger.saveCategory(category("vieja", "Discoteca", "ocio"))
        ledger.saveCategory(category("casa", "Casa"))
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun `girar conserva el formulario en otra divisa y la seleccion a medias`() {
        saveBudget("Viajes", listOf(BudgetCategoryRule("ocio", true)), currency = "USD")
        show()
        openForm("Viajes")
        name().performTextInput("Mis ")
        openPicker()
        row("Casa").performClick()
        rotate()
        compose.onNodeWithText("5 categorías").assertIsDisplayed()
        assertEquals(ToggleableState.On, stateOf("Casa"))
        compose.onNodeWithText("Aceptar").performClick()
        rotate()
        compose.onNodeWithText("5 categorías").assertIsDisplayed()
        name().assertTextContains("Mis", substring = true)
        compose.onNodeWithText("USD").assertIsDisplayed()
        compose.onNodeWithText("Guardar").performClick()

        val saved = awaitBudget { it.name.contains("Mis") }
        assertEquals("USD", saved.currency)
        assertEquals(setOf(BudgetCategoryRule("ocio", true), BudgetCategoryRule("casa", true)), saved.categoryRules.toSet())
    }

    @Test
    fun `girar conserva Todas las categorias recien elegida`() {
        saveBudget("Salidas", listOf(BudgetCategoryRule("ocio", true)))
        show()
        openForm("Salidas")
        openPicker()
        compose.onNodeWithText("4 categorías").assertIsDisplayed()
        compose.onNodeWithText("Todas las categorías").performClick()
        rotate()
        compose.onNodeWithText("Sin compras, ventas ni dividendos. Una categoría en la que entra más de lo que sale cuenta 0 €.").assertIsDisplayed()
        assertEquals(ToggleableState.Off, stateOf("Ocio"))
        compose.onNodeWithText("Aceptar").performClick()
        rotate()
        compose.onNodeWithText("Todas las categorías").assertIsDisplayed()
        compose.onNodeWithText("Guardar").performClick()

        assertEquals(emptyList<BudgetCategoryRule>(), awaitBudget { it.categoryRules.isEmpty() }.categoryRules)
    }

    @Test
    fun `Atras vuelve de categorias al formulario sin aplicar y del formulario y el detalle a la lista`() {
        saveBudget("Salidas", listOf(BudgetCategoryRule("ocio", true)))
        show()
        openForm("Salidas")
        name().performTextInput("Mis ")
        openPicker()
        row("Ocio").performClick()
        compose.onNodeWithText("Sin compras", substring = true).assertIsDisplayed()
        back()
        compose.onNodeWithText("Editar presupuesto").assertIsDisplayed()
        compose.onNodeWithText("4 categorías").assertIsDisplayed()
        name().assertTextContains("Mis", substring = true)
        openPicker()
        assertEquals(ToggleableState.On, stateOf("Ocio"))
        compose.onNodeWithContentDescription("Atrás").performClick()
        compose.onNodeWithText("Editar presupuesto").assertIsDisplayed()
        back()
        compose.onNodeWithText("Presupuesto").assertIsDisplayed()
        compose.onNodeWithText("Salidas").performClick()
        scrollTo("Meses anteriores")
        compose.onNodeWithText("Meses anteriores").assertIsDisplayed()
        back()
        compose.onNodeWithText("Presupuesto").assertIsDisplayed()
    }

    @Test
    fun `si Android cierra la app con el formulario abierto vuelve a la lista`() {
        saveBudget("Salidas", emptyList())
        var viewModel = viewModel()
        restoration.setContent { MiPatrimonioTheme { BudgetsScreen(viewModel) } }
        openForm("Salidas")
        viewModel = viewModel()
        rotate()
        waitUntil { compose.onAllNodesWithText("Presupuesto").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Salidas").assertIsDisplayed()
    }

    @Test
    fun `desmarcar una hija conserva la archivada y buscar mantiene lo marcado`() {
        saveBudget("Salidas", listOf(BudgetCategoryRule("ocio", true)))
        runBlocking { ledger.saveCategory(category("vieja", "Discoteca", "ocio").copy(archived = true)) }
        show()
        openForm("Salidas")
        compose.onNodeWithText("4 categorías").assertIsDisplayed()
        openPicker()
        compose.onNodeWithText("4 categorías").assertIsDisplayed()
        compose.onNodeWithContentDescription("Mostrar subcategorías").performClick()
        compose.onNodeWithText("Archivada").assertIsDisplayed()
        row("Cine").assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(ToggleableState.Indeterminate, stateOf("Ocio"))
        assertEquals("Marcada en parte", row("Ocio").fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription))
        compose.onNodeWithText("Buscar categorías").performTextInput("resta")
        assertEquals(ToggleableState.On, stateOf("Restaurante (Ocio)"))
        compose.onNodeWithText("3 categorías").assertIsDisplayed()
        rotate()
        assertEquals(ToggleableState.On, stateOf("Restaurante (Ocio)"))
        compose.onNodeWithText("Aceptar").performClick()
        compose.onNodeWithText("3 categorías").assertIsDisplayed()
        compose.onNodeWithText("Guardar").performClick()

        val saved = awaitBudget { it.categoryRules.size == 3 }
        assertEquals(setOf("ocio", "restaurante", "vieja").map { BudgetCategoryRule(it, false) }.toSet(), saved.categoryRules.toSet())
    }

    @Test
    fun `el detalle ensena categoria signo y producto y respeta ocultar importes`() {
        runBlocking {
            ledger.saveCategory(category("inversiones", "Inversiones"))
            db.categoryDao().upsert(category("compra", "Compra", "inversiones").copy(investmentKind = InvestmentKind.COMPRA).toEntity(updatedAt = 1))
            ledger.saveTransaction(transaction("cena", TransactionType.GASTO, 100_00, "restaurante", "Cena"))
            ledger.saveTransaction(transaction("bizum", TransactionType.INGRESO, 40_00, "ocio", "Bizum de Ana"))
            settingsRule.repository.setSyncProfile("perfil")
            db.syncDao().upsertProducto(SyncProductoEntity("fondo", "perfil", "Fondo mundial", null, "fondo", "EUR", null, null, "now"))
            db.syncDao().upsertMovimiento(SyncMovimientoEntity(
                "m1", "perfil", "fondo", today.toEpochDay(), "compra", "1", 25_00, null,
                SyncRepository.accountIdToRemoteId("cuenta"), "escritorio", null, null, "now",
            ))
        }
        saveBudget("Salidas", listOf(BudgetCategoryRule("ocio", true), BudgetCategoryRule("inversiones", true)))
        show()
        compose.onNodeWithText("Salidas").performClick()
        listOf(
            "85.00 €", "de 200.00 €", "Cena", "Ocio › Restaurante · ${formatDate(today)}", "−100.00 €", "Bizum de Ana", "+40.00 €",
            "Compra · Fondo mundial", "Inversiones › Compra · ${formatDate(today)}", "−25.00 €",
        ).forEach {
            scrollTo(it)
            compose.onNodeWithText(it).performScrollTo().assertIsDisplayed()
        }

        runBlocking { settingsRule.repository.setHideAmounts(true) }
        waitUntil { compose.onAllNodesWithText("−25.00 €").fetchSemanticsNodes().isEmpty() }
        scrollTo("Compra · Fondo mundial")
        assertEquals(0, compose.onAllNodesWithText("€", substring = true).fetchSemanticsNodes().size)
    }

    @Test
    fun `un neto negativo se dice con palabras`() {
        runBlocking { ledger.saveTransaction(transaction("ayuda", TransactionType.INGRESO, 40_00, "ocio", "Ayuda")) }
        saveBudget("Estudios", listOf(BudgetCategoryRule("ocio", true)))
        show()
        waitUntil { compose.onAllNodesWithText("Quedan 240.00 €").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Ha entrado más de lo que ha salido en este presupuesto.").assertIsDisplayed()
        compose.onNodeWithText("0 %").assertIsDisplayed()
    }

    @Test fun `duplicar con la unica categoria archivada exige elegir antes de guardar`() {
        saveBudget("Salidas", listOf(BudgetCategoryRule("vieja", false)))
        runBlocking { ledger.saveCategory(category("vieja", "Discoteca", "ocio").copy(archived = true)) }
        show()
        compose.onNodeWithText("Salidas").performClick()
        scrollTo("Duplicar")
        compose.onNodeWithText("Duplicar").performClick()
        name().assertTextContains("Salidas (copia)")
        compose.onNodeWithText("Guardar").assertIsNotEnabled()
        compose.onNodeWithText("Las categorías originales", substring = true).assertIsDisplayed()
        openPicker()
        row("Casa").performClick()
        compose.onNodeWithText("Aceptar").performClick()
        compose.onNodeWithText("Guardar").performClick()
        val copy = awaitBudget { it.name == "Salidas (copia)" }
        assertEquals(listOf(BudgetCategoryRule("casa", true)), copy.categoryRules)
    }

    @Test fun `una hija marcada de principal archivada se ve y se puede desmarcar`() {
        saveBudget("Salidas", listOf(BudgetCategoryRule("cine", false)))
        runBlocking { db.categoryDao().upsert(category("ocio", "Ocio").copy(archived = true).toEntity(updatedAt = 2)) }
        show()
        openForm("Salidas")
        openPicker()
        assertEquals(ToggleableState.On, stateOf("Cine (Ocio)"))
        row("Cine (Ocio)").performClick()
        assertEquals(ToggleableState.Off, stateOf("Cine (Ocio)"))
    }

    private fun show() {
        val viewModel = viewModel()
        restoration.setContent { MiPatrimonioTheme { BudgetsScreen(viewModel) } }
        waitUntil { compose.onAllNodesWithText("Presupuesto").fetchSemanticsNodes().isNotEmpty() }
    }

    private fun viewModel(): BudgetsViewModel {
        val sync = SyncRepository(db, settingsRule.repository, ledger, { _, _ -> error("La prueba no usa red") })
        return BudgetsViewModel(ledger, settingsRule.repository, today = { today }, sync = sync)
    }

    private fun openForm(budget: String) {
        waitUntil { compose.onAllNodesWithText(budget).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(budget).performClick()
        compose.onNodeWithContentDescription("Editar").performClick()
    }

    private fun openPicker() = compose.onNodeWithText("Categorías").performClick()
    private fun rotate() = restoration.emulateSavedInstanceStateRestore()
    private fun back() {
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
    }

    private fun name() = compose.onNode(hasSetTextAction() and hasText("Nombre"))
    private fun row(title: String): SemanticsNodeInteraction = compose.onNode(isToggleable() and hasText(title) and hasClickAction())
    private fun stateOf(title: String) = row(title).fetchSemanticsNode().config.getOrNull(SemanticsProperties.ToggleableState)
    private fun scrollTo(text: String) = compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(text))
    private fun waitUntil(condition: () -> Boolean) =
        compose.waitUntil(5_000) { ShadowLooper.idleMainLooper(); condition() }

    private fun awaitBudget(condition: (Budget) -> Boolean): Budget {
        compose.waitForIdle()
        return runBlocking { withTimeout(5_000) { ledger.budgets.first { it.any(condition) }.first(condition) } }
    }

    private fun saveBudget(name: String, rules: List<BudgetCategoryRule>, currency: String = "EUR") = runBlocking {
        ledger.saveBudget(Budget(name, name, 200_00, currency, BudgetPeriod.MENSUAL, today.withDayOfMonth(1), null, 90, rules, false))
    }

    private fun category(id: String, name: String, parentId: String? = null) = Category(id, name, parentId, 0xFF3A7052, false)

    private fun transaction(id: String, type: TransactionType, amount: Long, categoryId: String, description: String) = Transaction(
        id, type, amount, "EUR", today, "cuenta", categoryId, description, "", "", TransactionSource.MANUAL, 1, 1,
    )
}
