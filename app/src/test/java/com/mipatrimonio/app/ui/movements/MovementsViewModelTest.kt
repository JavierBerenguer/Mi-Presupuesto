package com.mipatrimonio.app.ui.movements

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.db.NotificationRecordEntity
import com.mipatrimonio.app.data.db.NotificationStructureEntity
import com.mipatrimonio.app.data.db.toEntity
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.data.repository.SettingsRepository
import com.mipatrimonio.app.testutil.SettingsStoreRule
import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.AccountType
import com.mipatrimonio.app.domain.model.Transaction
import com.mipatrimonio.app.domain.model.TransactionSource
import com.mipatrimonio.app.domain.model.TransactionType
import com.mipatrimonio.app.domain.model.Transfer
import com.mipatrimonio.app.domain.notifications.NotificationRecordStatus
import com.mipatrimonio.app.domain.notifications.NotificationTemplate
import com.mipatrimonio.app.domain.notifications.NotificationTemplateJson
import com.mipatrimonio.app.domain.notifications.TemplateSegment
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
class MovementsViewModelTest {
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
        settings.setMovementsIncludedAccountIds(emptySet())
        settings.setMovementsAllAccounts(true)
        settings.setMovementsVisibleAccounts(true, emptySet())
    }

    @After
    fun tearDown() {
        db.close()
        Dispatchers.resetMain()
    }

    @Test
    fun `agrupa por dia excluye transferencias del saldo y filtra automaticos`() = runTest {
        val today = LocalDate.now()
        ledger.saveAccount(Account("a", "Origen", AccountType.CORRIENTE, "EUR", 1_000_00, false, 1))
        ledger.saveAccount(Account("b", "Destino", AccountType.CORRIENTE, "EUR", 0, false, 2))
        ledger.saveTransaction(tx("income", TransactionType.INGRESO, 100_00, today, TransactionSource.MANUAL))
        ledger.saveTransaction(tx("auto", TransactionType.GASTO, 30_00, today, TransactionSource.NOTIFICACION))
        ledger.saveTransfer(Transfer("move", "a", "b", 500_00, 500_00, today, "", 1))
        settings.setHideAmounts(true)
        val viewModel = MovementsViewModel(ledger, settings)

        val all = viewModel.uiState.first { it.dayGroups.singleOrNull()?.items?.size == 3 }
        assertEquals(70_00L, all.dayGroups.single().balanceMinor)
        assertTrue(all.hideAmounts)

        viewModel.setSource(SourceFilter.AUTOMATICOS)
        val automatic = viewModel.uiState.first { it.filters.source == SourceFilter.AUTOMATICOS }
        assertEquals(1, automatic.visibleItems.size)
        val item = automatic.visibleItems.single() as MovementItem.Tx
        assertEquals(TransactionSource.NOTIFICACION, item.transaction.source)
        assertTrue(item.isAutomatic)
        assertTrue(automatic.dayGroups.single().items.single() is MovementItem.Tx)

        viewModel.previousMonth()
        val previous = viewModel.uiState.first { it.selectedMonth == java.time.YearMonth.from(today).minusMonths(1) }
        assertTrue(previous.dayGroups.isEmpty())
    }

    @Test
    fun `setMonth cambia el mes y recalcula los apuntes como las flechas`() = runTest {
        val targetMonth = YearMonth.now().minusMonths(4)
        val targetDate = targetMonth.atDay(10)
        ledger.saveAccount(Account("a", "Cuenta", AccountType.CORRIENTE, "EUR", 0, false, 1))
        ledger.saveTransaction(tx("target", TransactionType.GASTO, 25_00, targetDate, TransactionSource.MANUAL))
        val viewModel = MovementsViewModel(ledger, settings)

        viewModel.setMonth(targetMonth)
        val selected = viewModel.uiState.first {
            it.selectedMonth == targetMonth && it.visibleItems.singleOrNull()?.date == targetDate
        }
        assertEquals("target", (selected.visibleItems.single() as MovementItem.Tx).transaction.id)

        viewModel.nextMonth()
        val next = viewModel.uiState.first { it.selectedMonth == targetMonth.plusMonths(1) }
        assertTrue(next.visibleItems.isEmpty())

        viewModel.previousMonth()
        val returned = viewModel.uiState.first {
            it.selectedMonth == targetMonth && it.visibleItems.singleOrNull()?.date == targetDate
        }
        assertEquals("target", (returned.visibleItems.single() as MovementItem.Tx).transaction.id)
    }

    @Test
    fun `mes anterior calcula saldo a cierre y cuentas visibles no lo cambian`() = runTest {
        val today = LocalDate.of(2026, 6, 15)
        val currentMonth = YearMonth.from(today)
        val previousMonth = currentMonth.minusMonths(1)
        ledger.saveAccount(Account("a", "Cuenta", AccountType.CORRIENTE, "EUR", 1_000, false, 1))
        ledger.saveTransaction(
            tx("previous", TransactionType.INGRESO, 100, previousMonth.atDay(10), TransactionSource.MANUAL),
        )
        ledger.saveTransaction(
            tx("current", TransactionType.INGRESO, 200, today, TransactionSource.MANUAL),
        )
        val viewModel = MovementsViewModel(ledger, settings, today = { today })
        viewModel.setMonth(currentMonth)
        assertEquals(1_300L, viewModel.uiState.first { it.selectedMonth == currentMonth }.balanceMinor)

        viewModel.previousMonth()
        val previous = viewModel.uiState.first { it.selectedMonth == previousMonth }
        assertEquals(1_100L, previous.balanceMinor)
        assertEquals("previous", (previous.visibleItems.single() as MovementItem.Tx).transaction.id)

        viewModel.setAllVisibleAccounts(false)
        val hidden = viewModel.uiState.first { !it.visibleAllAccounts && it.visibleItems.isEmpty() }
        assertEquals(1_100L, hidden.balanceMinor)
    }

    @Test fun `saldo actual resta pendiente sin anadir filas`() = runTest {
        val today = LocalDate.now()
        val account = Account("a", "Cuenta", AccountType.CORRIENTE, "EUR", 100_00, false, 1,
            roundUpMultiplier = 2, roundUpSettledAt = 0)
        db.accountDao().upsert(account.toEntity(updatedAt = 1))
        val payment = tx("payment", TransactionType.GASTO, 17_80, today, TransactionSource.NOTIFICACION)
        ledger.saveTransaction(payment)
        val template = NotificationTemplate(listOf(TemplateSegment.Literal("Pago "), TemplateSegment.Amount, TemplateSegment.Variable))
        db.notificationDao().upsertStructure(NotificationStructureEntity("s", "bank", "Pago",
            NotificationTemplateJson.encode(template), "GASTO", null, null, null, true, 1, 1, generatesRoundUp = true))
        db.notificationDao().upsertRecord(NotificationRecordEntity("r", "bank", 1, "", 17_80, "EUR", "s", null,
            null, NotificationRecordStatus.AUTOMATIZADA.name, payment.id, 1))

        val state = MovementsViewModel(ledger, settings, today = { today }).uiState.first { !it.isLoading }

        assertEquals(40L, state.roundUpPendingMinor)
        assertEquals(100_00L - 17_80L - 40L, state.balanceMinor)
        assertEquals(1, state.allItems.size)
    }

    @Test
    fun `expone la fecha de un apunte futuro en el estado`() = runTest {
        val futureDate = LocalDate.now().plusDays(1)
        ledger.saveAccount(Account("a", "Cuenta", AccountType.CORRIENTE, "EUR", 0, false, 1))
        ledger.saveTransaction(tx("future", TransactionType.INGRESO, 40_00, futureDate, TransactionSource.RECURRENTE))
        val viewModel = MovementsViewModel(ledger, settings)

        viewModel.setMonth(YearMonth.from(futureDate))
        val state = viewModel.uiState.first {
            it.selectedMonth == YearMonth.from(futureDate) && it.visibleItems.singleOrNull()?.date == futureDate
        }

        assertEquals(futureDate, state.visibleItems.single().date)
        assertTrue(state.visibleItems.single().date.isAfter(LocalDate.now()))
    }

    @Test
    fun `cuentas visibles filtran lista y saldo diario sin cambiar saldo principal`() = runTest {
        val today = LocalDate.now()
        ledger.saveAccount(Account("a", "Incluida", AccountType.CORRIENTE, "EUR", 1_000, false, 1))
        ledger.saveAccount(Account("b", "Excluida", AccountType.CORRIENTE, "EUR", 9_000, false, 2))
        ledger.saveTransaction(tx("income", TransactionType.INGRESO, 500, today, TransactionSource.MANUAL, "a"))
        ledger.saveTransaction(tx("expense", TransactionType.GASTO, 200, today, TransactionSource.MANUAL, "b"))
        settings.setMovementsIncludedAccountIds(setOf("a"))
        settings.setMovementsAllAccounts(false)
        val viewModel = MovementsViewModel(ledger, settings)

        val initial = viewModel.uiState.first { !it.isLoading && it.visibleItems.size == 2 }
        assertEquals(1_500L, initial.balanceMinor)
        assertEquals(setOf("a"), initial.includedAccountIds)
        assertEquals(300L, initial.dayGroups.single().balanceMinor)

        viewModel.setAllVisibleAccounts(false)
        viewModel.uiState.first { !it.visibleAllAccounts && it.visibleAccountIds.isEmpty() }
        viewModel.toggleVisibleAccount("b")
        val onlyB = viewModel.uiState.first { !it.visibleAllAccounts && it.visibleItems.size == 1 }
        assertEquals("expense", (onlyB.visibleItems.single() as MovementItem.Tx).transaction.id)
        assertEquals(-200L, onlyB.dayGroups.single().balanceMinor)
        assertEquals(1_500L, onlyB.balanceMinor)

        viewModel.setQuery("Incluida")
        assertTrue(viewModel.uiState.first { it.filters.query == "Incluida" }.allFilteredItemsHiddenByAccounts)
        viewModel.setQuery("")
        viewModel.uiState.first { it.filters.query.isEmpty() && it.visibleItems.size == 1 }

        settings.setMovementsIncludedAccountIds(setOf("b"))
        val changedBalanceAccounts = viewModel.uiState.first { it.balanceMinor == 8_800L }
        assertEquals(listOf("expense"), changedBalanceAccounts.visibleItems.map { (it as MovementItem.Tx).transaction.id })
    }

    @Test
    fun `ajustes antiguos no alteran saldo fijo ni ocultan futuros de la lista`() = runTest {
        val today = LocalDate.of(2026, 6, 15)
        val future = today.plusDays(1)
        ledger.saveAccount(Account("a", "Cuenta", AccountType.CORRIENTE, "EUR", 1_000, false, 1))
        ledger.saveTransaction(tx("today", TransactionType.INGRESO, 100, today, TransactionSource.MANUAL))
        ledger.saveTransaction(tx("future", TransactionType.INGRESO, 900, future, TransactionSource.RECURRENTE))
        settingsRule.edit {
            this[stringPreferencesKey("movements_calculation_mode")] = "INGRESOS_MENSUALES"
            this[booleanPreferencesKey("movements_daily_balance")] = false
            this[booleanPreferencesKey("movements_hide_future")] = true
            this[booleanPreferencesKey("movements_ignore_transfers")] = true
        }
        val viewModel = MovementsViewModel(ledger, settings) { today }
        viewModel.setMonth(YearMonth.from(future))

        val state = viewModel.uiState.first { it.visibleItems.size == 2 }
        assertEquals(1_100L, state.balanceMinor)
        assertEquals(setOf("today", "future"), state.visibleItems.map { (it as MovementItem.Tx).transaction.id }.toSet())
    }

    @Test fun `transiciones normalizan todas vacia e identificadores inexistentes`() = runTest {
        val today = LocalDate.now()
        ledger.saveAccount(Account("a", "A", AccountType.CORRIENTE, "EUR", 0, false, 1))
        ledger.saveAccount(Account("b", "B", AccountType.CORRIENTE, "EUR", 0, false, 2))
        ledger.saveAccount(Account("c", "C", AccountType.CORRIENTE, "EUR", 0, false, 3))
        ledger.saveTransaction(tx("a1", TransactionType.INGRESO, 10, today, TransactionSource.MANUAL, "a"))
        ledger.saveTransaction(tx("b1", TransactionType.INGRESO, 20, today, TransactionSource.MANUAL, "b"))
        ledger.saveTransaction(tx("c1", TransactionType.INGRESO, 30, today, TransactionSource.MANUAL, "c"))
        val viewModel = MovementsViewModel(ledger, settings)
        viewModel.uiState.first { it.visibleItems.size == 3 }

        settings.setMovementsVisibleAccounts(false, setOf("a", "b"))
        val several = viewModel.uiState.first { !it.visibleAllAccounts && it.visibleAccountIds.size == 2 }
        assertEquals(2, several.visibleItems.size)
        viewModel.setAllVisibleAccounts(true)
        viewModel.uiState.first { it.visibleAllAccounts }

        viewModel.toggleVisibleAccount("a")
        val withoutA = viewModel.uiState.first { !it.visibleAllAccounts && it.visibleAccountIds == setOf("b", "c") }
        assertEquals(setOf("b1", "c1"), withoutA.visibleItems.map { (it as MovementItem.Tx).transaction.id }.toSet())
        viewModel.toggleVisibleAccount("a")
        assertTrue(viewModel.uiState.first { it.visibleAllAccounts }.visibleAllAccounts)

        viewModel.setAllVisibleAccounts(false)
        val none = viewModel.uiState.first { !it.visibleAllAccounts && it.visibleAccountIds.isEmpty() }
        assertTrue(none.visibleItems.isEmpty())
        assertTrue(none.allFilteredItemsHiddenByAccounts)

        settings.setMovementsVisibleAccounts(false, setOf("missing"))
        val recovered = viewModel.uiState.first { it.visibleAllAccounts }
        assertEquals(3, recovered.visibleItems.size)

        ledger.saveAccount(Account("d", "D", AccountType.CORRIENTE, "EUR", 0, false, 4))
        ledger.saveTransaction(tx("d1", TransactionType.INGRESO, 40, today, TransactionSource.MANUAL, "d"))
        assertEquals(4, viewModel.uiState.first { it.visibleItems.size == 4 }.visibleItems.size)
    }

    @Test fun `transferencia y grupo son visibles desde cualquiera de sus cuentas`() = runTest {
        val today = LocalDate.now()
        ledger.saveAccount(Account("a", "A", AccountType.CORRIENTE, "EUR", 0, false, 1))
        ledger.saveAccount(Account("b", "B", AccountType.CORRIENTE, "EUR", 0, false, 2))
        ledger.saveTransaction(tx("parent", TransactionType.GASTO, 50, today, TransactionSource.MANUAL, "a"))
        ledger.saveTransaction(
            tx("child", TransactionType.INGRESO, 10, today, TransactionSource.MANUAL, "b")
                .copy(groupParentId = "parent"),
        )
        ledger.saveTransfer(Transfer("move", "a", "b", 5, 5, today, "", 1))
        settings.setMovementsVisibleAccounts(false, setOf("b"))

        val state = MovementsViewModel(ledger, settings).uiState.first { it.visibleItems.size == 2 }
        assertTrue(state.visibleItems.any { it is MovementItem.Move })
        assertEquals(1, state.visibleItems.filterIsInstance<MovementItem.Tx>().single().groupChildren.size)
        assertEquals(-40L, state.dayGroups.single().balanceMinor)

        settings.setMovementsVisibleAccounts(false, setOf("a"))
        val fromOrigin = MovementsViewModel(ledger, settings).uiState.first { it.visibleItems.size == 2 }
        assertTrue(fromOrigin.visibleItems.any { it is MovementItem.Move })
    }

    @Test fun `dialogo incluye inactivas solo cuando tienen movimientos`() = runTest {
        val today = LocalDate.now()
        ledger.saveAccount(Account("active", "Activa", AccountType.CORRIENTE, "EUR", 0, false, 1))
        ledger.saveAccount(Account("archived", "Archivada", AccountType.CORRIENTE, "EUR", 0, false, 2))
        ledger.saveAccount(Account("unused", "Sin uso", AccountType.CORRIENTE, "EUR", 0, false, 3, useInApp = false))
        ledger.saveTransaction(tx("old", TransactionType.GASTO, 10, today, TransactionSource.MANUAL, "archived"))
        ledger.setAccountArchived("archived", true)

        val state = MovementsViewModel(ledger, settings).uiState.first { !it.isLoading }
        assertEquals(setOf("active", "archived"), state.visibleAccounts.map(Account::id).toSet())
        assertFalse(state.visibleAccounts.any { it.id == "unused" })
    }

    @Test fun `seleccion guardada excluye saldo archivado pero conserva sus apuntes`() = runTest {
        val date = LocalDate.now()
        ledger.saveAccount(Account("active", "Activa", AccountType.CORRIENTE, "EUR", 1_000, false, 1))
        ledger.saveAccount(Account("archived", "Archivada", AccountType.CORRIENTE, "EUR", 700, false, 2))
        ledger.saveTransaction(tx("old", TransactionType.GASTO, 100, date, TransactionSource.MANUAL, "archived"))
        ledger.setAccountArchived("archived", true)
        settings.setMovementsAllAccounts(false)
        settings.setMovementsIncludedAccountIds(setOf("active", "archived"))

        val state = MovementsViewModel(ledger, settings).uiState.first { !it.isLoading }
        assertEquals(1_000L, state.balanceMinor)
        assertEquals(setOf("active"), state.includedAccountIds)
        assertTrue(state.visibleItems.any { it is MovementItem.Tx && it.transaction.accountId == "archived" })
    }

    @Test fun `grupo oculta hijos muestra neto y seleccion permite agrupar y desagrupar`() = runTest {
        val today = LocalDate.now()
        ledger.saveAccount(Account("a", "Cuenta", AccountType.CORRIENTE, "EUR", 0, false, 1))
        ledger.saveTransaction(tx("p", TransactionType.GASTO, 6_000, today, TransactionSource.MANUAL))
        ledger.saveTransaction(tx("c", TransactionType.INGRESO, 2_000, today, TransactionSource.MANUAL))
        val viewModel = MovementsViewModel(ledger, settings)

        viewModel.startSelection("p")
        assertEquals(setOf("p"), viewModel.uiState.first { it.selectedIds.isNotEmpty() }.selectedIds)
        viewModel.toggleSelection("c")
        assertEquals(setOf("p", "c"), viewModel.uiState.first { it.selectedIds.size == 2 }.selectedIds)
        viewModel.groupSelected("p")
        val grouped = viewModel.uiState.first {
            it.selectedIds.isEmpty() && (it.visibleItems.singleOrNull() as? MovementItem.Tx)?.groupChildren?.size == 1
        }
        val row = grouped.visibleItems.single() as MovementItem.Tx
        assertEquals(4_000L, row.amountMinor)
        assertEquals("c", row.groupChildren.single().id)

        viewModel.duplicate(row.groupChildren.single())
        val duplicate = ledger.transactions.first { it.size == 3 }.first { it.id !in setOf("p", "c") }
        assertNull(duplicate.groupParentId)
        viewModel.ungroup("p")
        assertTrue(viewModel.uiState.first { it.visibleItems.size == 3 }.visibleItems.all { it is MovementItem.Tx })
    }

    @Test fun `seleccion sale al vaciar y conserva error al agrupar mal`() = runTest {
        val today = LocalDate.now()
        ledger.saveAccount(Account("a", "Cuenta", AccountType.CORRIENTE, "EUR", 0, false, 1))
        ledger.saveTransaction(tx("i1", TransactionType.INGRESO, 100, today, TransactionSource.MANUAL))
        // T-106: agrupar ingresos ya es válido; el grupo inválido es el de divisas distintas.
        ledger.saveAccount(Account("u", "Cuenta USD", AccountType.CORRIENTE, "USD", 0, false, 2))
        ledger.saveTransaction(
            Transaction("i2", TransactionType.INGRESO, 100, "USD", today, "u", null, "", "", "", TransactionSource.MANUAL, 1, 1),
        )
        val viewModel = MovementsViewModel(ledger, settings)
        viewModel.startSelection("i1")
        viewModel.toggleSelection("i1")
        assertTrue(viewModel.uiState.first { !it.isLoading && it.selectedIds.isEmpty() }.selectedIds.isEmpty())
        viewModel.startSelection("i1")
        viewModel.toggleSelection("i2")
        viewModel.groupSelected("i1")
        val failed = viewModel.uiState.first { it.error != null }
        assertEquals(2, failed.selectedIds.size)
        assertEquals(2, failed.visibleItems.size)
    }

    private fun tx(
        id: String,
        type: TransactionType,
        amount: Long,
        date: LocalDate,
        source: TransactionSource,
        accountId: String = "a",
    ) = Transaction(id, type, amount, "EUR", date, accountId, null, "", "", "", source, 1, 1)
}
