package com.mipatrimonio.app.ui.recurring

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.sync.LocalProduct
import com.mipatrimonio.app.data.sync.SyncRepository
import com.mipatrimonio.app.data.db.SyncProductoEntity
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.data.repository.RecurringRepository
import com.mipatrimonio.app.data.repository.SettingsRepository
import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.AccountType
import com.mipatrimonio.app.domain.model.RecurringKind
import com.mipatrimonio.app.domain.model.RecurringPeriodUnit
import com.mipatrimonio.app.domain.model.RecurringRule
import com.mipatrimonio.app.domain.model.ReminderOption
import com.mipatrimonio.app.testutil.SettingsStoreRule
import com.mipatrimonio.app.testutil.awaitValue
import java.time.LocalDate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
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
class RecurringViewModelsTest {
    @get:Rule
    val settingsRule = SettingsStoreRule()

    private val dispatcher = UnconfinedTestDispatcher()
    private val today = LocalDate.of(2026, 9, 28)
    private lateinit var db: AppDatabase
    private lateinit var ledger: LedgerRepository
    private lateinit var recurring: RecurringRepository
    private lateinit var settings: SettingsRepository

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        ledger = LedgerRepository(db)
        recurring = RecurringRepository(db)
        settings = settingsRule.repository
    }

    @After
    fun tearDown() { db.close(); Dispatchers.resetMain() }

    @Test
    fun `formulario crea gasto con periodo expiracion y recordatorio personalizado`() = runTest {
        settings.setHideAmounts(false)
        ledger.saveAccount(Account("a", "Cuenta", AccountType.CORRIENTE, "EUR", 0, false, 1))
        val scheduled = CompletableDeferred<RecurringRule>()
        val viewModel = RecurringFormViewModel(recurring, ledger, null, { today }, { 10L }) { scheduled.complete(it) }
        viewModel.uiState.first { !it.isLoading }
        viewModel.setAmount("12,34")
        viewModel.setDescription("Suscripción")
        viewModel.setPeriodQuantity("2")
        viewModel.setPeriodUnit(RecurringPeriodUnit.MES)
        viewModel.setHasExpiration(true)
        viewModel.setEndDate(today.plusYears(1))
        viewModel.setReminder(ReminderOption.PERSONALIZADO)
        viewModel.setReminderCustomDays("0")
        viewModel.save()

        val saved = recurring.rules.awaitValue { rules -> rules.singleOrNull()?.amountMinor == 1_234L }.single()
        assertEquals(1_234L, saved.amountMinor)
        assertEquals(2, saved.periodQuantity)
        assertEquals(today.plusYears(1), saved.endDate)
        assertEquals(ReminderOption.PERSONALIZADO, saved.reminder)
        assertEquals(saved.id, scheduled.awaitValue().id)
    }

    @Test
    fun `formulario valida periodo y fecha de expiracion`() = runTest {
        ledger.saveAccount(Account("a", "Cuenta", AccountType.CORRIENTE, "EUR", 0, false, 1))
        val viewModel = RecurringFormViewModel(recurring, ledger, null, { today })
        viewModel.uiState.first { !it.isLoading }
        viewModel.setAmount("10")
        viewModel.setPeriodQuantity("0")
        viewModel.save()
        assertEquals(RecurringFormError.PERIOD, viewModel.uiState.first { it.error != null }.error)
        viewModel.setPeriodQuantity("1")
        viewModel.setHasExpiration(true)
        viewModel.setEndDate(today.minusDays(1))
        viewModel.save()
        assertEquals(RecurringFormError.END_DATE, viewModel.uiState.first { it.error != null }.error)
    }

    @Test
    fun `gestion lista proxima ejecucion archiva y cancela recordatorios`() = runTest {
        settings.setHideAmounts(false)
        ledger.saveAccount(Account("a", "Cuenta", AccountType.CORRIENTE, "EUR", 0, false, 1))
        recurring.saveRule(rule())
        recurring.generatePending(RecurringRepository.generationLimit(today))
        val cancelled = CompletableDeferred<String>()
        val viewModel = RecurringListViewModel(recurring, settings, { cancelled.complete(it) }, today = { today })
        val state = viewModel.uiState.first { !it.isLoading && it.items.isNotEmpty() }
        assertEquals(today.plusMonths(1), state.items.single().nextDate)
        assertFalse(state.hideAmounts)
        viewModel.setArchived("r", true)
        val archived = recurring.rules.awaitValue { rules -> rules.singleOrNull()?.archived == true }.single()
        assertTrue(archived.archived)
        assertEquals("r", cancelled.awaitValue())
    }

    @Test
    fun `gestion muestra inicio futuro sin generar movimientos`() = runTest {
        settings.setHideAmounts(false)
        ledger.saveAccount(Account("a", "Cuenta", AccountType.CORRIENTE, "EUR", 0, false, 1))
        val futureStart = today.plusDays(10)
        recurring.saveRule(rule().copy(id = "future", startDate = futureStart))
        recurring.generatePending(RecurringRepository.generationLimit(today))

        val viewModel = RecurringListViewModel(recurring, settings, today = { today })
        val state = viewModel.uiState.first { !it.isLoading && it.items.isNotEmpty() }

        assertEquals(futureStart, state.items.single().nextDate)
        assertEquals(listOf(futureStart), ledger.transactions.first().map { it.date })
    }

    @Test
    fun `compra recurrente permite seleccionar el fondo local sin cuenta conectada`() = runTest {
        val sync = SyncRepository(db, settings, ledger, { _, _ -> error("Sin red") }, clock = { 10L }, today = { today })
        val id = sync.localInvestments.saveProduct(product = LocalProduct("Fondo", "fondo", fuente = "yahoo", codigo = "F"))
        val vm = RecurringFormViewModel(
            recurring, ledger, null, { today },
            products = sync.productos,
        )
        vm.uiState.first { !it.isLoading && it.products.any { product -> product.id == id } }
        vm.setKind(RecurringKind.COMPRA)
        vm.setProduct(id)
        val state = vm.uiState.first { it.isInvestment && it.values.productId == id }
        assertEquals(id, state.products.single().id)
    }

    @Test
    fun `formulario muestra campos segun tipo de inversion`() = runTest {
        ledger.saveAccount(Account("a", "Cuenta", AccountType.CORRIENTE, "EUR", 0, false, 1))
        ledger.saveAccount(Account("external", "Neverless", AccountType.OTRA, "EUR", 0, false, 1, useInApp = false))
        ledger.saveAccount(Account("usd", "Dólares", AccountType.OTRA, "USD", 0, false, 1, useInApp = false))
        val products = flowOf(listOf(SyncProductoEntity(
            "p", "profile", "Fondo", "Fondo X", "fondo", "EUR", null, null,
            "2026-09-28T00:00:00Z", "morningstar",
        )))
        val viewModel = RecurringFormViewModel(recurring, ledger, null, { today }, products = products)
        viewModel.uiState.first { !it.isLoading && it.products.isNotEmpty() }

        viewModel.setKind(RecurringKind.COMPRA)
        var state = viewModel.uiState.first { it.values.kind == RecurringKind.COMPRA }
        assertTrue(state.isInvestment)
        assertTrue(state.showUnits)
        assertTrue(state.showCommission)
        assertFalse(state.showWithholding)
        assertFalse(state.showCategory)
        assertFalse(state.showMerchant)
        assertFalse(state.showDestinationAccount)
        assertEquals(setOf("a", "external"), state.activeAccounts.map { it.id }.toSet())

        viewModel.setKind(RecurringKind.DIVIDENDO)
        state = viewModel.uiState.first { it.values.kind == RecurringKind.DIVIDENDO }
        assertTrue(state.isInvestment)
        assertFalse(state.showUnits)
        assertFalse(state.showCommission)
        assertTrue(state.showWithholding)

        viewModel.setKind(RecurringKind.VENTA)
        state = viewModel.uiState.first { it.values.kind == RecurringKind.VENTA }
        assertTrue(state.showUnits)
        assertTrue(state.showCommission)
        assertTrue(state.showWithholding)

        viewModel.setKind(RecurringKind.COMISION)
        state = viewModel.uiState.first { it.values.kind == RecurringKind.COMISION }
        assertFalse(state.showUnits)
        assertFalse(state.showCommission)
        assertFalse(state.showWithholding)

        viewModel.setKind(RecurringKind.TRANSFERENCIA)
        state = viewModel.uiState.first { it.values.kind == RecurringKind.TRANSFERENCIA }
        assertFalse(state.isInvestment)
        assertTrue(state.showCategory)
        assertTrue(state.showMerchant)
        assertTrue(state.showDestinationAccount)
        assertFalse(state.showWithholding)
        assertEquals(listOf("a"), state.activeAccounts.map { it.id })
    }

    @Test
    fun `formulario guarda retencion fija de dividendo`() = runTest {
        ledger.saveAccount(Account("a", "Cuenta", AccountType.CORRIENTE, "EUR", 0, false, 1))
        val product = SyncProductoEntity(
            "p", "profile", "Fondo", "Fondo X", "fondo", "EUR", null, null,
            "2026-09-28T00:00:00Z", "morningstar",
        )
        // El repositorio valida el producto contra la base de datos, no contra el flujo del formulario.
        db.syncDao().upsertProducto(product)
        val products = flowOf(listOf(product))
        val viewModel = RecurringFormViewModel(recurring, ledger, null, { today }, products = products)
        viewModel.uiState.first { !it.isLoading && it.products.isNotEmpty() }

        viewModel.setKind(RecurringKind.DIVIDENDO)
        viewModel.setProduct("p")
        viewModel.setAmount("120")
        viewModel.setWithholding("30")
        viewModel.save()

        val saved = recurring.rules.awaitValue { rules -> rules.singleOrNull()?.withholdingMinor == 3_000L }.single()
        assertEquals(RecurringKind.DIVIDENDO, saved.kind)
        assertEquals(3_000L, saved.withholdingMinor)
    }

    private fun rule() = RecurringRule(
        "r", RecurringKind.INGRESO, 100, "EUR", "a", null, null, "Nómina", "", today,
        1, RecurringPeriodUnit.MES, null, ReminderOption.EXACTO, null, null, false, 1, 1,
    )
}
