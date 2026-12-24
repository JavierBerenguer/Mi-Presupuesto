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
import com.mipatrimonio.app.ui.home.buildHomeState
import com.mipatrimonio.app.domain.usecase.Period
import com.mipatrimonio.app.data.sync.mapInvestmentCashFlows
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
    fun `estados vacio superado umbral noventa cambio de mes anual y subcategoria propia`() = runTest {
        val month = YearMonth.of(2026, 3)
        ledger.saveCategory(category("parent", "Vivienda"))
        ledger.saveCategory(category("child", "Alquiler", parentId = "parent"))
        val viewModel = BudgetsViewModel(ledger, settings, today = { YearMonth.of(2026, 3).atEndOfMonth() })
        assertTrue(viewModel.uiState.first { !it.loading }.statuses.isEmpty())

        ledger.saveBudget(Budget("global", null, BudgetPeriod.MENSUAL, 1_000_00, "EUR", false))
        ledger.saveBudget(Budget("parent-budget", "parent", BudgetPeriod.MENSUAL, 1_000_00, "EUR", false))
        ledger.saveBudget(Budget("child-budget", "child", BudgetPeriod.MENSUAL, 500_00, "EUR", false))
        ledger.saveBudget(Budget("annual", "parent", BudgetPeriod.ANUAL, 10_000_00, "EUR", false))
        ledger.saveTransaction(tx("expense", 901_00, month.atDay(10), "eur", "EUR", "child"))
        ledger.saveTransaction(tx("income", 50_00, month.atDay(10), "eur", "EUR", null, TransactionType.INGRESO))

        val populated = viewModel.uiState.first { it.statuses.size == 4 && it.transactions.size == 2 }
        val global = populated.statuses.first { it.budget.id == "global" }
        val parent = populated.statuses.first { it.budget.id == "parent-budget" }
        val child = populated.statuses.first { it.budget.id == "child-budget" }
        val annual = populated.statuses.first { it.budget.id == "annual" }
        assertFalse(global.remainingMinor < 0)
        assertTrue(usesExpenseWarning(parent))
        assertTrue(child.remainingMinor < 0)
        assertEquals(901_00L, child.spentMinor)
        assertEquals(901_00L, annual.spentMinor)

        viewModel.previousMonth()
        val previous = viewModel.uiState.first { it.selectedMonth == month.minusMonths(1) }
        assertEquals(0L, previous.statuses.first { it.budget.id == "global" }.spentMinor)
    }

    @Test
    fun `admite global sin categorias categoria sin global`() = runTest {
        val month = YearMonth.of(2026, 3)
        ledger.saveBudget(Budget("global", null, BudgetPeriod.MENSUAL, 1_000_00, "EUR", false))
        ledger.saveTransaction(tx("only", 100_00, month.atDay(5), "eur", "EUR", null))
        val viewModel = BudgetsViewModel(ledger, settings, today = { YearMonth.of(2026, 3).atEndOfMonth() })

        val globalOnly = viewModel.uiState.first { it.statuses.singleOrNull()?.budget?.id == "global" }
        assertTrue(globalOnly.statuses.none { it.budget.categoryId != null })

        ledger.deleteBudget("global")
        ledger.saveCategory(category("food", "Alimentación"))
        ledger.saveBudget(Budget("food-budget", "food", BudgetPeriod.MENSUAL, 500_00, "EUR", false))
        val categoryOnly = viewModel.uiState.first { it.statuses.singleOrNull()?.budget?.id == "food-budget" }
        assertTrue(categoryOnly.statuses.none { it.budget.categoryId == null })
    }

    @Test fun `comision remota cuenta en su presupuesto y dividendo no cuenta en ocio`() = runTest {
        val date = YearMonth.of(2026, 3).atDay(10)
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
        val state = viewModel.uiState.first { it.statuses.size == 2 && it.transactions.size == 2 }

        assertEquals(1_00L, state.statuses.single { it.budget.id == "fee-budget" }.spentMinor)
        assertEquals(0L, state.statuses.single { it.budget.id == "leisure-budget" }.spentMinor)
    }

    @Test fun `Inicio lista y detalle dan la misma cifra con operaciones y el detalle nombra el producto`() = runTest {
        val date = LocalDate.of(2026, 3, 15)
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
        val included = status.included
        val accounts = ledger.accounts.first()
        val home = buildHomeState(
            "EUR", accounts, emptyList(), emptyList(), state.categories, state.budgets, date, Period.MES,
            investmentCashFlows = mapInvestmentCashFlows(sync.movimientos.first { it.size == 2 }, accounts),
        )

        assertEquals(100_00L, status.spentMinor)
        assertEquals(100_00L, included.sumOf { if (it.type == TransactionType.GASTO) it.amountMinor else -it.amountMinor })
        assertEquals(status.remainingMinor, home.budgetRemaining?.remainingMinor)
        assertEquals(
            setOf(InvestmentKind.COMPRA to "Fondo mundial", InvestmentKind.VENTA to "Fondo mundial"),
            included.map { it.investmentKind to it.description }.toSet(),
        )
    }

    @Test
    fun `formulario valida nombre importe fechas unico y umbral y duplica`() = runTest {
        val date = LocalDate.of(2026, 3, 15)
        val viewModel = BudgetsViewModel(ledger, settings, today = { date })
        assertEquals(YearMonth.from(date), viewModel.uiState.first { !it.loading }.selectedMonth)
        viewModel.startDraft(null)
        assertEquals(date.withDayOfMonth(1), viewModel.draft?.startDate)
        var result: BudgetSaveResult? = null
        val valid = requireNotNull(viewModel.draft).copy(name = "Comida", amount = "100", currency = "EUR")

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
        viewModel.startDraft(original, "Comida (copia)")
        val copy = requireNotNull(viewModel.draft)
        assertEquals(null, copy.id)
        assertEquals("Comida (copia)", copy.name)
        assertEquals(1, ledger.budgets.first().size)
        viewModel.save(copy) { result = it }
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
        assertEquals("detail-expense", current.included.single().id)
        val history = state.historyByBudgetId.getValue(budget.id)
        assertEquals(listOf(0L, 0L, 100_00L), history.map { it.spentMinor })
        assertEquals(current, history.last())

        viewModel.setArchived(budget, true)
        assertTrue(ledger.budgets.first { list -> list.single().archived }.single().archived)
    }

    @Test
    fun `historial mensual conserva seis periodos y cambia con el mes seleccionado`() = runTest {
        val date = LocalDate.of(2026, 12, 22)
        ledger.saveCategory(category("food", "Comida"))
        ledger.saveBudget(Budget(
            "monthly", "Comida", 100_00, "EUR", BudgetPeriod.MENSUAL,
            LocalDate.of(2026, 1, 1), null, 90, listOf(BudgetCategoryRule("food", false)), false,
        ))
        ledger.saveTransaction(tx("july", 20_00, date.withMonth(7), "eur", "EUR", "food"))
        ledger.saveTransaction(tx("november", 120_00, date.withMonth(11), "eur", "EUR", "food"))
        ledger.saveTransaction(tx("december", 15_00, date, "eur", "EUR", "food", TransactionType.INGRESO))
        val vm = BudgetsViewModel(ledger, settings, today = { date })
        val state = vm.uiState.first { it.statuses.size == 1 && it.transactions.size == 3 }
        val history = state.historyByBudgetId.getValue("monthly")
        assertEquals((7..12).toList(), history.map { it.range.start.monthValue })
        assertEquals(listOf(20_00L, 0L, 0L, 0L, 120_00L, -15_00L), history.map { it.spentMinor })
        assertEquals(state.statuses.single(), history.last())

        vm.previousMonth()
        val previous = vm.uiState.first { it.selectedMonth == YearMonth.of(2026, 11) && it.statuses.size == 1 }
        val previousHistory = previous.historyByBudgetId.getValue("monthly")
        assertEquals((6..11).toList(), previousHistory.map { it.range.start.monthValue })
        assertEquals(120_00L, previousHistory.last().spentMinor)
        assertEquals(previous.statuses.single(), previousHistory.last())
    }

    @Test
    fun `historial semanal distingue semanas dentro del mismo mes`() = runTest {
        val date = LocalDate.of(2026, 3, 20)
        ledger.saveCategory(category("food", "Comida"))
        ledger.saveBudget(Budget(
            "weekly", "Comida semanal", 100_00, "EUR", BudgetPeriod.SEMANAL,
            LocalDate.of(2026, 1, 5), null, 90, listOf(BudgetCategoryRule("food", false)), false,
        ))
        ledger.saveTransaction(tx("week-one", 10_00, LocalDate.of(2026, 2, 4), "eur", "EUR", "food"))
        ledger.saveTransaction(tx("week-two", 30_00, LocalDate.of(2026, 2, 11), "eur", "EUR", "food"))
        ledger.saveTransaction(tx("week-current", 50_00, LocalDate.of(2026, 2, 25), "eur", "EUR", "food"))
        val vm = BudgetsViewModel(ledger, settings, today = { date })
        val state = vm.uiState.first { it.statuses.size == 1 && it.transactions.size == 3 }
        val history = state.historyByBudgetId.getValue("weekly")
        assertEquals((0L..5L).map { LocalDate.of(2026, 1, 19).plusWeeks(it) }, history.map { it.range.start })
        assertEquals(listOf(0L, 0L, 10_00L, 30_00L, 0L, 50_00L), history.map { it.spentMinor })
        assertEquals(state.statuses.single(), history.last())
    }

    @Test
    fun `presupuesto unico no tiene historial`() = runTest {
        val date = LocalDate.of(2026, 3, 15)
        ledger.saveBudget(Budget(
            "unique", "Único", 100_00, "EUR", BudgetPeriod.UNICO,
            date.minusDays(5), date.plusDays(5), 90, emptyList(), false,
        ))
        val vm = BudgetsViewModel(ledger, settings, today = { date })
        val state = vm.uiState.first { it.statuses.size == 1 }
        assertTrue(state.historyByBudgetId.getValue("unique").isEmpty())
    }

    @Test fun `descarta reglas inexistentes y bloquea guardar si eran las unicas`() = runTest {
        ledger.saveCategory(category("food", "Comida"))
        val vm = BudgetsViewModel(ledger, settings, today = { LocalDate.of(2026, 3, 15) })
        vm.uiState.first { it.categories.any { category -> category.id == "food" } }
        val original = Budget("b", "missing", BudgetPeriod.MENSUAL, 100_00, "EUR", false)
        val active = BudgetCategoryRule("food", false)
        vm.startDraft(original.copy(categoryRules = original.categoryRules + active))
        assertEquals(listOf(active), vm.draft?.categoryRules)
        vm.startDraft(original)
        val draft = requireNotNull(vm.draft)
        assertTrue(draft.categoryRules.isEmpty())
        var result: BudgetSaveResult? = null
        vm.save(draft) { result = it }
        assertEquals(BudgetSaveResult.MissingCategories, result)
        vm.updatePendingRules(listOf(active))
        vm.applyCategories()
        assertFalse(requireNotNull(vm.draft).needsCategories)
    }

    @Test fun `copia omite archivadas y comunica el rechazo si se archiva una antes de guardar`() = runTest {
        ledger.saveCategory(category("old", "Antigua").copy(archived = true))
        ledger.saveCategory(category("food", "Comida"))
        val vm = BudgetsViewModel(ledger, settings, today = { LocalDate.of(2026, 3, 15) })
        vm.uiState.first { state -> state.categories.any { it.id == "food" } }
        val original = Budget("b", "old", BudgetPeriod.MENSUAL, 100_00, "EUR", false)
        val active = BudgetCategoryRule("food", false)
        vm.startDraft(original.copy(categoryRules = original.categoryRules + active), "Comida (copia)")
        val copy = requireNotNull(vm.draft)
        assertEquals(listOf(active), copy.categoryRules)
        ledger.saveCategory(category("food", "Comida").copy(archived = true))
        val result = kotlinx.coroutines.CompletableDeferred<BudgetSaveResult>()
        vm.save(copy) { result.complete(it) }
        kotlinx.coroutines.withContext(Dispatchers.Default) {
            assertEquals(BudgetSaveResult.ArchivedCategory, kotlinx.coroutines.withTimeout(10_000) { result.await() })
        }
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
