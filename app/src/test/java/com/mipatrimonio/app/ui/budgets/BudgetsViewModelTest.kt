package com.mipatrimonio.app.ui.budgets

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.db.SyncMovimientoEntity
import com.mipatrimonio.app.data.db.SyncProductoEntity
import com.mipatrimonio.app.data.db.toEntity
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.data.repository.SettingsRepository
import com.mipatrimonio.app.data.sync.SyncRepository
import com.mipatrimonio.app.testutil.SettingsStoreRule
import com.mipatrimonio.app.ui.home.HomeViewModel
import com.mipatrimonio.app.domain.calc.BudgetCalculator
import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.AccountType
import com.mipatrimonio.app.domain.model.Budget
import com.mipatrimonio.app.domain.model.BudgetPeriod
import com.mipatrimonio.app.domain.model.Category
import com.mipatrimonio.app.domain.model.BudgetCategoryRule
import com.mipatrimonio.app.domain.model.InvestmentKind
import com.mipatrimonio.app.domain.model.Transaction
import com.mipatrimonio.app.domain.model.TransactionSource
import com.mipatrimonio.app.domain.model.TransactionType
import com.mipatrimonio.app.domain.model.Transfer
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BudgetsViewModelTest {
    @get:Rule
    val settingsRule = SettingsStoreRule()

    private val dispatcher = UnconfinedTestDispatcher()
    private lateinit var db: AppDatabase
    private lateinit var ledger: LedgerRepository
    private lateinit var settings: SettingsRepository

    @Before
    fun setUp() = runBlocking {
        Dispatchers.setMain(dispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        ledger = LedgerRepository(db)
        settings = settingsRule.repository
        settings.setHideAmounts(false)
        ledger.saveAccount(account("eur", "EUR", 100_000_00))
        ledger.saveAccount(account("eur2", "EUR", 0))
        ledger.saveAccount(account("usd", "USD", 100_000_00))
    }

    @After
    fun tearDown() {
        db.close()
        Dispatchers.resetMain()
    }

    @Test
    fun `top cinco mas otros suma cien agrega subcategorias y excluye transferencias y divisas`() = runTest {
        val month = YearMonth.now()
        val roots = (1..6).map { index -> category("c$index", "Categoría $index") }
        roots.forEach { ledger.saveCategory(it) }
        ledger.saveCategory(category("sub", "Subcategoría", parentId = "c1"))
        val amounts = listOf(600_00L, 900_00L, 800_00L, 700_00L, 600_00L, 500_00L)
        amounts.forEachIndexed { index, amount ->
            ledger.saveTransaction(tx("t$index", amount, month.atDay(10), "eur", "EUR", "c${index + 1}"))
        }
        ledger.saveTransaction(tx("sub-tx", 400_00, month.atDay(11), "eur", "EUR", "sub"))
        ledger.saveTransaction(tx("foreign", 999_00, month.atDay(12), "usd", "USD", "c1"))
        ledger.saveTransfer(Transfer("transfer", "eur", "eur2", 5_000_00, 5_000_00, month.atDay(13), "", 1))
        settings.setHideAmounts(true)

        val viewModel = BudgetsViewModel(ledger, settings, today = { YearMonth.now().atEndOfMonth() })
        val state = viewModel.uiState.first {
            it.expenseStatistics.totalMinor == 4_500_00L && it.hideAmounts
        }

        assertEquals(6, state.expenseStatistics.categories.size)
        assertEquals(100, state.expenseStatistics.categories.sumOf { it.percentage })
        assertEquals(1, state.expenseStatistics.excludedCount)
        assertEquals(1_000_00L, state.expenseStatistics.categories.first { it.categoryId == "c1" }.amountMinor)
        assertEquals(500_00L, state.expenseStatistics.categories.single { it.isOther }.amountMinor)
        assertEquals(4_500_00L, state.expenseStatistics.totalMinor)
    }

    @Test
    fun `estados vacio superado umbral noventa cambio de mes anual y subcategoria propia`() = runTest {
        val month = YearMonth.now()
        ledger.saveCategory(category("parent", "Vivienda"))
        ledger.saveCategory(category("child", "Alquiler", parentId = "parent"))
        val viewModel = BudgetsViewModel(ledger, settings, today = { YearMonth.now().atEndOfMonth() })
        assertTrue(viewModel.uiState.first { !it.loading }.statuses.isEmpty())

        ledger.saveBudget(Budget("global", null, BudgetPeriod.MENSUAL, 1_000_00, "EUR", false))
        ledger.saveBudget(Budget("parent-budget", "parent", BudgetPeriod.MENSUAL, 1_000_00, "EUR", false))
        ledger.saveBudget(Budget("child-budget", "child", BudgetPeriod.MENSUAL, 500_00, "EUR", false))
        ledger.saveBudget(Budget("annual", "parent", BudgetPeriod.ANUAL, 10_000_00, "EUR", false))
        ledger.saveTransaction(tx("expense", 901_00, month.atDay(10), "eur", "EUR", "child"))
        ledger.saveTransaction(tx("income", 50_00, month.atDay(10), "eur", "EUR", null, TransactionType.INGRESO))

        val populated = viewModel.uiState.first { it.statuses.size == 4 && it.expenseStatistics.totalMinor == 901_00L }
        val global = populated.statuses.first { it.budget.id == "global" }
        val parent = populated.statuses.first { it.budget.id == "parent-budget" }
        val child = populated.statuses.first { it.budget.id == "child-budget" }
        val annual = populated.statuses.first { it.budget.id == "annual" }
        assertFalse(global.remainingMinor < 0)
        assertTrue(usesExpenseWarning(parent))
        assertTrue(child.remainingMinor < 0)
        assertEquals(901_00L, child.spentMinor)
        assertEquals(901_00L, annual.spentMinor)
        assertEquals(50_00L, populated.incomeStatistics.totalMinor)

        viewModel.previousMonth()
        val previous = viewModel.uiState.first { it.selectedMonth == month.minusMonths(1) }
        assertTrue(previous.expenseStatistics.categories.isEmpty())
        assertEquals(0L, previous.statuses.first { it.budget.id == "global" }.spentMinor)
    }

    @Test
    fun `admite global sin categorias categoria sin global y un solo segmento`() = runTest {
        val month = YearMonth.now()
        ledger.saveBudget(Budget("global", null, BudgetPeriod.MENSUAL, 1_000_00, "EUR", false))
        ledger.saveTransaction(tx("only", 100_00, month.atDay(5), "eur", "EUR", null))
        val viewModel = BudgetsViewModel(ledger, settings, today = { YearMonth.now().atEndOfMonth() })

        val globalOnly = viewModel.uiState.first { it.statuses.singleOrNull()?.budget?.id == "global" }
        assertEquals(1, globalOnly.expenseStatistics.categories.size)
        assertEquals(100, globalOnly.expenseStatistics.categories.single().percentage)
        assertTrue(globalOnly.statuses.none { it.budget.categoryId != null })

        ledger.deleteBudget("global")
        ledger.saveCategory(category("food", "Alimentación"))
        ledger.saveBudget(Budget("food-budget", "food", BudgetPeriod.MENSUAL, 500_00, "EUR", false))
        val categoryOnly = viewModel.uiState.first { it.statuses.singleOrNull()?.budget?.id == "food-budget" }
        assertTrue(categoryOnly.statuses.none { it.budget.categoryId == null })
    }

    @Test fun `comision remota cuenta en su presupuesto y dividendo no cuenta en ocio`() = runTest {
        val date = YearMonth.now().atDay(10)
        ledger.saveCategory(Category("invest", "Inversiones", null, 0, false))
        // saveCategory no deja poner la marca desde fuera (T-097): se inserta directamente, como hace la asignación.
        db.categoryDao().upsert(Category("fee", "Comisión", "invest", 0, false, investmentKind = InvestmentKind.COMISION).toEntity(updatedAt = 1))
        db.categoryDao().upsert(Category("div", "Dividendo", "invest", 0, false, investmentKind = InvestmentKind.DIVIDENDO).toEntity(updatedAt = 1))
        ledger.saveCategory(Category("leisure", "Ocio", null, 0, false))
        ledger.saveBudget(Budget(
            "fee-budget", "Comisiones", 100_00, "EUR", BudgetPeriod.MENSUAL, date.withDayOfMonth(1), null, 90,
            listOf(BudgetCategoryRule("fee", false)), false,
        ))
        ledger.saveBudget(Budget(
            "leisure-budget", "Ocio", 100_00, "EUR", BudgetPeriod.MENSUAL, date.withDayOfMonth(1), null, 90,
            listOf(BudgetCategoryRule("leisure", false)), false,
        ))
        settings.setSyncProfile("profile")
        listOf("comision" to 1_00L, "dividendo" to 20_00L).forEachIndexed { index, (type, amount) ->
            db.syncDao().upsertMovimiento(SyncMovimientoEntity(
                "m$index", "profile", "product", date.toEpochDay(), type, "1", amount, null,
                SyncRepository.accountIdToRemoteId("eur"), "escritorio", null, null, "now",
            ))
        }
        val sync = SyncRepository(db, settings, ledger, { _, _ -> error("No se usa autenticación") })
        val viewModel = BudgetsViewModel(ledger, settings, today = { date }, sync = sync)
        val state = viewModel.uiState.first { it.statuses.size == 2 && it.incomeStatistics.totalMinor == 20_00L }

        assertEquals(1_00L, state.statuses.single { it.budget.id == "fee-budget" }.spentMinor)
        assertEquals(0L, state.statuses.single { it.budget.id == "leisure-budget" }.spentMinor)
        assertEquals(1_00L, state.expenseStatistics.totalMinor)
    }

    @Test fun `Inicio lista y detalle dan la misma cifra con operaciones y el detalle nombra el producto`() = runTest {
        val date = LocalDate.now()
        ledger.saveCategory(Category("invest", "Inversiones", null, 0, false))
        db.categoryDao().upsert(Category("buy", "Compra", "invest", 0, false, investmentKind = InvestmentKind.COMPRA).toEntity(updatedAt = 1))
        db.categoryDao().upsert(Category("sell", "Venta", "invest", 0, false, investmentKind = InvestmentKind.VENTA).toEntity(updatedAt = 1))
        ledger.saveAccount(account("eur", "EUR", 0).copy(shareBasisPoints = 5_000))
        ledger.saveBudget(Budget(
            "invest-budget", "Inversiones", 500_00, "EUR", BudgetPeriod.MENSUAL, date.withDayOfMonth(1), null, 90,
            listOf(BudgetCategoryRule("invest", true)), false,
        ))
        settings.setSyncProfile("profile")
        db.syncDao().upsertProducto(SyncProductoEntity(
            "product", "profile", "Fondo mundial", null, "fondo", "EUR", null, null, "now",
        ))
        listOf("compra" to 300_00L, "venta" to 100_00L).forEach { (type, amount) ->
            db.syncDao().upsertMovimiento(SyncMovimientoEntity(
                type, "profile", "product", date.toEpochDay(), type, "1", amount, null,
                SyncRepository.accountIdToRemoteId("eur"), "escritorio", null, null, "now",
            ))
        }
        val sync = SyncRepository(db, settings, ledger, { _, _ -> error("No se usa autenticación") })
        val state = BudgetsViewModel(ledger, settings, today = { date }, sync = sync).uiState
            .first { it.budgets.size == 1 && it.transactions.size == 2 && it.transactions.all { tx -> tx.description.isNotEmpty() } }
        val status = state.statuses.single()
        val included = BudgetCalculator.matchingTransactions(status.budget, state.transactions, state.categories, status.range, date)
        val home = HomeViewModel(ledger, settings, sync).state.first { it?.budgetRemaining?.remainingMinor == 400_00L }

        assertEquals(100_00L, status.spentMinor)
        assertEquals(100_00L, included.sumOf { if (it.type == TransactionType.GASTO) it.amountMinor else -it.amountMinor })
        assertEquals(status.remainingMinor, home?.budgetRemaining?.remainingMinor)
        assertEquals(
            setOf(InvestmentKind.COMPRA to "Fondo mundial", InvestmentKind.VENTA to "Fondo mundial"),
            included.map { it.investmentKind to it.description }.toSet(),
        )
    }

    @Test
    fun `formulario valida nombre importe fechas unico y umbral y duplica`() = runTest {
        val viewModel = BudgetsViewModel(ledger, settings)
        viewModel.uiState.first { !it.loading }
        var result: BudgetSaveResult? = null
        val valid = BudgetDraft(name = "Comida", amount = "100", currency = "EUR")

        viewModel.save(valid.copy(name = "")) { result = it }
        assertEquals(BudgetSaveResult.InvalidName, result)
        viewModel.save(valid.copy(amount = "0")) { result = it }
        assertEquals(BudgetSaveResult.InvalidLimit, result)
        viewModel.save(valid.copy(endDate = valid.startDate.minusDays(1))) { result = it }
        assertEquals(BudgetSaveResult.InvalidDates, result)
        viewModel.save(valid.copy(period = BudgetPeriod.UNICO)) { result = it }
        assertEquals(BudgetSaveResult.MissingUniqueEnd, result)
        viewModel.save(valid.copy(alertThresholdPct = 49)) { result = it }
        assertEquals(BudgetSaveResult.InvalidThreshold, result)

        val saved = kotlinx.coroutines.CompletableDeferred<BudgetSaveResult>()
        viewModel.save(valid) { saved.complete(it) }
        assertEquals(
            BudgetSaveResult.Success,
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                kotlinx.coroutines.withTimeout(10_000) { saved.await() }
            },
        )
        viewModel.uiState.first { it.budgets.any { budget -> budget.name == "Comida" } }
        viewModel.save(valid) { result = it }
        assertEquals(BudgetSaveResult.Duplicate, result)
        val original = viewModel.uiState.first { it.budgets.size == 1 }.budgets.single()
        viewModel.save(valid.copy(name = "Comida (copia)")) { result = it }
        val duplicated = viewModel.uiState.first { it.budgets.size == 2 }
        assertEquals(2, duplicated.budgets.size)
        assertEquals(BudgetSaveResult.Success, result)
    }

    @Test
    fun `detalle obtiene ventana historial movimientos y permite archivar con Room`() = runTest {
        val date = LocalDate.of(2026, 3, 15)
        ledger.saveBudget(
            Budget(
                "detail", "Comida", 500_00, "EUR", BudgetPeriod.MENSUAL,
                LocalDate.of(2026, 1, 1), null, 90, emptyList(), false,
            ),
        )
        ledger.saveTransaction(tx("detail-expense", 100_00, date, "eur", "EUR", null))
        val viewModel = BudgetsViewModel(ledger, settings, today = { date })
        val state = viewModel.uiState.first { it.budgets.size == 1 && it.transactions.size == 1 }
        val budget = state.budgets.single()
        val current = BudgetCalculator.status(
            budget, state.transactions, state.categories, date, date,
        )
        assertEquals(100_00L, current.spentMinor)
        assertEquals(3, BudgetCalculator.recentWindows(budget, current.range.endInclusive).size)
        assertEquals("detail-expense", BudgetCalculator.matchingTransactions(
            budget, state.transactions, state.categories, current.range, date,
        ).single().id)

        viewModel.setArchived(budget, true)
        assertTrue(ledger.budgets.first { list -> list.single().archived }.single().archived)
    }

    private fun account(id: String, currency: String, initial: Long) =
        Account(id, "Cuenta $id", AccountType.CORRIENTE, currency, initial, false, 1)

    private fun category(id: String, name: String, parentId: String? = null) =
        Category(id, name, parentId, 0xFF336655, false)

    private fun tx(
        id: String,
        amount: Long,
        date: LocalDate,
        accountId: String,
        currency: String,
        categoryId: String?,
        type: TransactionType = TransactionType.GASTO,
    ) = Transaction(
        id, type, amount, currency, date, accountId, categoryId, "", "", "",
        TransactionSource.MANUAL, 1, 1,
    )
}
