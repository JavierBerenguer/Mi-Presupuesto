package com.mipatrimonio.app.aprobacion.ui

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.aprobacion.Aprobar
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.data.repository.SettingsRepository
import com.mipatrimonio.app.data.sync.SyncRepository
import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.AccountType
import com.mipatrimonio.app.domain.model.Category
import com.mipatrimonio.app.domain.model.Transaction
import com.mipatrimonio.app.domain.model.TransactionSource
import com.mipatrimonio.app.domain.model.TransactionType
import com.mipatrimonio.app.testutil.SettingsStoreRule
import com.mipatrimonio.app.ui.budgets.BudgetsScreen
import com.mipatrimonio.app.ui.budgets.BudgetsViewModel
import com.mipatrimonio.app.ui.movements.EntryFormScreen
import com.mipatrimonio.app.ui.movements.EntryFormViewModel
import com.mipatrimonio.app.ui.movements.InvestmentMovementFormViewModel
import com.mipatrimonio.app.ui.movements.MovementsScreen
import com.mipatrimonio.app.ui.movements.MovementsViewModel
import com.mipatrimonio.app.ui.theme.MiPatrimonioTheme
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-mdpi")
class UiMutationApprovalTest {
    @get:Rule(order = 0)
    val settingsRule = SettingsStoreRule()

    @get:Rule(order = 1)
    val compose = createComposeRule()

    private val today = LocalDate.of(2026, 12, 15)
    private lateinit var db: AppDatabase
    private lateinit var ledger: LedgerRepository
    private lateinit var settings: SettingsRepository

    @Before
    fun setUp() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        ledger = LedgerRepository(db, clock = { 1_800_000_000_000L })
        settings = settingsRule.repository
        ledger.saveAccount(account("cuenta-origen", "Cuenta diaria", 1L))
        ledger.saveAccount(account("cuenta-destino", "Cuenta ahorro", 2L))
        ledger.saveCategory(Category("alimentacion", "Alimentación", null, 0xFF3A7052, false))
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `anade un gasto desde controles semanticos y persiste la fila`() {
        val closed = AtomicBoolean(false)
        val viewModel = entryViewModel()
        val investmentViewModel = investmentViewModel()
        compose.setContent {
            MiPatrimonioTheme {
                EntryFormScreen(
                    entryId = null,
                    onDone = { closed.set(true) },
                    onOpenAccounts = {},
                    onOpenCategories = {},
                    viewModel = viewModel,
                    investmentViewModel = investmentViewModel,
                )
            }
        }

        compose.waitForContentDescription("Título")
        compose.onNodeWithText("Nuevo gasto").assertIsDisplayed()
        compose.onNodeWithContentDescription("Título").performTextInput("Compra semanal")
        compose.onNodeWithContentDescription("Importe").performTextInput("23,45")
        compose.onNodeWithContentDescription("Categoría").performClick()
        compose.onNodeWithText("Alimentación").performClick()
        compose.onNodeWithText("Guardar").performClick()
        compose.waitDump { closed.get() }

        val saved = runBlocking { withTimeout(5_000) { ledger.transactions.first { it.size == 1 }.single() } }
        Aprobar.verificar(
            "movil_ui_gasto_anadir",
            linkedMapOf(
                "textosVisibles" to listOf("Nuevo gasto", "Gasto", "Título", "Importe", "Categoría", "Guardar"),
                "fila" to transactionSnapshot(saved),
                "formularioCerrado" to closed.get(),
            ),
        )
    }

    @Test
    fun `edita y elimina un gasto mediante la interfaz`() {
        runBlocking {
            ledger.saveTransaction(
                Transaction(
                    "gasto-ui", TransactionType.GASTO, 1_200L, "EUR", today,
                    "cuenta-origen", "alimentacion", "Compra inicial", "", "",
                    TransactionSource.MANUAL, 10L, 10L,
                ),
            )
        }
        var showingForm by mutableStateOf(true)
        val editViewModel = entryViewModel("gasto-ui")
        val investmentViewModel = investmentViewModel()
        val movementsViewModel = MovementsViewModel(ledger, settings, today = { today })
        compose.setContent {
            MiPatrimonioTheme {
                if (showingForm) {
                    EntryFormScreen(
                        entryId = "gasto-ui",
                        onDone = { showingForm = false },
                        onOpenAccounts = {},
                        onOpenCategories = {},
                        viewModel = editViewModel,
                        investmentViewModel = investmentViewModel,
                    )
                } else {
                    MovementsScreen({}, {}, {}, {}, viewModel = movementsViewModel)
                }
            }
        }

        compose.waitForContentDescription("Título")
        compose.onNodeWithText("Editar gasto").assertIsDisplayed()
        compose.onNodeWithContentDescription("Título").performTextClearance()
        compose.onNodeWithContentDescription("Título").performTextInput("Compra corregida")
        compose.onNodeWithContentDescription("Importe").performTextClearance()
        compose.onNodeWithContentDescription("Importe").performTextInput("19,90")
        compose.onNodeWithText("Guardar").performClick()
        compose.waitUntil(5_000) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            compose.onAllNodesWithText("Compra corregida").fetchSemanticsNodes().isNotEmpty()
        }
        val edited = runBlocking {
            withTimeout(5_000) {
                ledger.transactions.first { rows -> rows.singleOrNull()?.description == "Compra corregida" }.single()
            }
        }
        val editedSnapshot = transactionSnapshot(edited)

        compose.waitForContentDescription("Más opciones")
        compose.onAllNodesWithContentDescription("Más opciones").onFirst().performClick()
        compose.onNodeWithText("Eliminar").performClick()
        compose.onNodeWithText("Eliminar movimiento").assertIsDisplayed()
        compose.onNodeWithText("Eliminar").performClick()
        runBlocking { withTimeout(5_000) { ledger.transactions.first { it.isEmpty() } } }

        Aprobar.verificar(
            "movil_ui_gasto_editar_eliminar",
            linkedMapOf(
                "trasEditar" to editedSnapshot,
                "dialogoConfirmacion" to "Eliminar movimiento",
                "filasTrasEliminar" to 0,
            ),
        )
    }

    @Test
    fun `crea una transferencia sin convertirla en ingreso ni gasto`() {
        val closed = AtomicBoolean(false)
        val viewModel = entryViewModel()
        val investmentViewModel = investmentViewModel()
        compose.setContent {
            MiPatrimonioTheme {
                EntryFormScreen(
                    entryId = null,
                    onDone = { closed.set(true) },
                    onOpenAccounts = {},
                    onOpenCategories = {},
                    viewModel = viewModel,
                    investmentViewModel = investmentViewModel,
                )
            }
        }

        compose.waitForContentDescription("Título")
        compose.onNodeWithText("Transferencia").performClick()
        compose.onNodeWithText("Nueva transferencia").assertIsDisplayed()
        compose.onNodeWithContentDescription("Título").performTextInput("Ahorro mensual")
        compose.onNodeWithContentDescription("Importe de origen").performTextInput("150")
        compose.onNodeWithText("Guardar").performClick()
        compose.waitDump { closed.get() }

        val transfer = runBlocking { withTimeout(5_000) { ledger.transfers.first { it.size == 1 }.single() } }
        val transactionCount = runBlocking { ledger.transactions.first().size }
        Aprobar.verificar(
            "movil_ui_transferencia_crear",
            linkedMapOf(
                "textosVisibles" to listOf("Nueva transferencia", "Origen", "Destino", "Importe de origen", "Importe de destino"),
                "fila" to linkedMapOf(
                    "origen" to transfer.fromAccountId,
                    "destino" to transfer.toAccountId,
                    "importeOrigenMinor" to transfer.fromAmountMinor,
                    "importeDestinoMinor" to transfer.toAmountMinor,
                    "fecha" to transfer.date.toString(),
                    "descripcion" to transfer.description,
                ),
                "apuntesIngresoOGasto" to transactionCount,
            ),
        )
    }

    @Test
    fun `crea un presupuesto desde el estado vacio`() {
        val viewModel = BudgetsViewModel(ledger, settings, today = { today })
        compose.setContent {
            MiPatrimonioTheme { BudgetsScreen(viewModel) }
        }

        compose.waitUntil(5_000) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            compose.onAllNodesWithText("Crear presupuesto").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Presupuesto").assertIsDisplayed()
        compose.onAllNodesWithText("Crear presupuesto").onFirst().performClick()
        compose.onNodeWithText("Nuevo presupuesto").assertIsDisplayed()
        compose.onNodeWithText("Nombre").performTextInput("Comida mensual")
        compose.onNodeWithText("Importe").performTextInput("350")
        compose.onNodeWithText("Guardar").performClick()

        val budget = runBlocking { withTimeout(5_000) { ledger.budgets.first { it.size == 1 }.single() } }
        compose.waitUntil(5_000) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            compose.onAllNodesWithText("Comida mensual").fetchSemanticsNodes().isNotEmpty()
        }
        Aprobar.verificar(
            "movil_ui_presupuesto_crear",
            linkedMapOf(
                "textosVisibles" to listOf("Presupuesto", "Nuevo presupuesto", "Nombre", "Importe", "Guardar"),
                "fila" to linkedMapOf(
                    "nombre" to budget.name,
                    "limiteMinor" to budget.limitMinor,
                    "divisa" to budget.currency,
                    "periodo" to budget.period.name,
                    "umbralPct" to budget.alertThresholdPct,
                    "categorias" to budget.categoryRules.size,
                    "archivado" to budget.archived,
                ),
                "visibleTrasGuardar" to "Comida mensual",
            ),
        )
    }

    private fun entryViewModel(id: String? = null) = EntryFormViewModel(
        ledger = ledger,
        entryId = id,
        today = { today },
        clock = { 1_800_000_000_000L },
    )

    private fun investmentViewModel(): InvestmentMovementFormViewModel {
        val sync = SyncRepository(db, settings, ledger, { _, _ -> error("La prueba no usa red") }, today = { today })
        return InvestmentMovementFormViewModel(sync, ledger, requireAccount = true, today = { today })
    }

    private fun account(id: String, name: String, createdAt: Long) = Account(
        id, name, AccountType.CORRIENTE, "EUR", 0L, false, createdAt,
    )

    private fun transactionSnapshot(value: Transaction) = linkedMapOf(
        "tipo" to value.type.name,
        "importeMinor" to value.amountMinor,
        "divisa" to value.currency,
        "fecha" to value.date.toString(),
        "cuentaId" to value.accountId,
        "categoriaId" to value.categoryId,
        "descripcion" to value.description,
        "origen" to value.source.name,
    )

    private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.waitDump(cond: () -> Boolean) {
        waitUntil(5_000) { org.robolectric.shadows.ShadowLooper.idleMainLooper(); cond() }
    }

    private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.waitForContentDescription(value: String) {
        waitUntil(5_000) { org.robolectric.shadows.ShadowLooper.idleMainLooper(); onAllNodesWithContentDescription(value).fetchSemanticsNodes().isNotEmpty() }
    }
}
