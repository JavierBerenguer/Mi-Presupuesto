package com.mipatrimonio.app.ui.accounts

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.db.NotificationAccountMappingEntity
import com.mipatrimonio.app.data.db.NotificationAuthorizationEntity
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.data.repository.SettingsRepository
import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.AccountType
import com.mipatrimonio.app.domain.model.Transaction
import com.mipatrimonio.app.domain.model.TransactionSource
import com.mipatrimonio.app.domain.model.TransactionType
import com.mipatrimonio.app.domain.model.Transfer
import com.mipatrimonio.app.testutil.SettingsStoreRule
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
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
class AccountsViewModelTest {
    @get:Rule
    val settingsRule = SettingsStoreRule()

    private val dispatcher = UnconfinedTestDispatcher()
    private lateinit var db: AppDatabase
    private lateinit var ledger: LedgerRepository
    private lateinit var settings: SettingsRepository

    @Test fun `valida porcentaje español con dos decimales`() {
        assertEquals(5_000, parseShareBasisPoints("50"))
        assertEquals(3_333, parseShareBasisPoints("33,33"))
        assertEquals(null, parseShareBasisPoints("100,5"))
        assertEquals(null, parseShareBasisPoints("-1"))
        assertEquals(null, parseShareBasisPoints("12,345"))
    }

    @Test fun `guarda porcentaje valido y expone error para invalido`() = runTest {
        val viewModel = AccountsViewModel(ledger, settings)
        viewModel.save(
            null, "Conjunta", AccountType.CORRIENTE, "EUR", "0", "", "", null,
            true, true, 0, "33,33",
        ) {}
        val saved = ledger.accounts.first { it.isNotEmpty() }.single()
        assertEquals(3_333, saved.shareBasisPoints)

        viewModel.save(
            saved, "Conjunta", AccountType.CORRIENTE, "EUR", "0", "", "", null,
            true, true, 0, "100,5",
        ) {}
        assertEquals(
            com.mipatrimonio.app.R.string.accounts_share_error,
            viewModel.uiState.first { it.errorResource != null }.errorResource,
        )
        assertEquals(3_333, ledger.accounts.first().single().shareBasisPoints)
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        ledger = LedgerRepository(db) { 10L }
        settings = settingsRule.repository
    }

    @After
    fun tearDown() {
        db.close()
        Dispatchers.resetMain()
    }

    @Test
    fun `elimina una cuenta sin referencias`() = runTest {
        ledger.saveAccount(account("a1"))
        val viewModel = AccountsViewModel(ledger, settings)
        val managed = viewModel.uiState.first { !it.isLoading }.accounts.single().account

        viewModel.delete(managed) {}

        assertTrue(viewModel.uiState.first { !it.isLoading && it.accounts.isEmpty() }.accounts.isEmpty())
    }

    @Test
    fun `eliminar cuenta borra sus asignaciones de notificaciones`() = runTest {
        ledger.saveAccount(account("main"))
        ledger.saveAccount(account("joint"))
        db.notificationDao().upsertAuthorizationRule(NotificationAuthorizationEntity("bank.app", true, "main", 1))
        db.notificationDao().insertAccountMapping(
            NotificationAccountMappingEntity("mapping", "bank.app", "Javier & Juan", "javier & juan", "joint", 2),
        )

        ledger.deleteAccount("joint")

        assertTrue(db.notificationDao().getAccountMappings("bank.app").isEmpty())
        assertTrue(ledger.accounts.first().none { it.id == "joint" })
    }

    @Test
    fun `informa las referencias que bloquean eliminar`() = runTest {
        ledger.saveAccount(account("a1"))
        ledger.saveAccount(account("a2"))
        ledger.saveTransaction(transaction("t1", "a1"))
        ledger.saveTransfer(Transfer("tr1", "a1", "a2", 100, 100, LocalDate.of(2026, 1, 1), "", 1))
        db.notificationDao().upsertAuthorizationRule(NotificationAuthorizationEntity("bank.app", true, "a1", 1))
        val viewModel = AccountsViewModel(ledger, settings)

        viewModel.inspect("a1")

        val deps = viewModel.uiState.first { it.dependencies["a1"] != null }.dependencies.getValue("a1")
        assertEquals(1, deps.transactions)
        assertEquals(1, deps.transfers)
        assertEquals(1, deps.notificationApps)
        assertFalse(deps.canDelete)
        ledger.deleteAccount("a1")
        assertTrue(ledger.accounts.first().first { it.id == "a1" }.archived)
    }

    @Test
    fun `archivar conserva el saldo`() = runTest {
        ledger.saveAccount(account("a1", initial = 12_345))
        val viewModel = AccountsViewModel(ledger, settings)
        val before = viewModel.uiState.first { !it.isLoading && it.accounts.isNotEmpty() }.accounts.single()

        viewModel.setArchived(before.account, true) {}

        val after = viewModel.uiState.first { it.accounts.singleOrNull()?.account?.archived == true }.accounts.single()
        assertEquals(12_345L, after.balanceMinor)
    }

    @Test
    fun `divisa cambia sin historial y se bloquea con movimientos`() = runTest {
        ledger.saveAccount(account("a1"))
        ledger.saveAccount(account("a1", currency = "USD"))
        assertEquals("USD", ledger.accounts.first().single().currency)
        ledger.saveTransaction(transaction("t1", "a1", "USD"))

        val failure = runCatching { ledger.saveAccount(account("a1", currency = "GBP")) }.exceptionOrNull()

        assertTrue(failure is IllegalArgumentException)
    }

    @Test
    fun `filtros separan activas archivadas y todas`() {
        val active = ManagedAccount(account("a1"), 0)
        val archived = ManagedAccount(account("a2").copy(archived = true), 0)
        assertEquals(listOf(active), filterAccounts(listOf(active, archived), AccountFilter.ACTIVAS))
        assertEquals(listOf(archived), filterAccounts(listOf(active, archived), AccountFilter.ARCHIVADAS))
        assertEquals(2, filterAccounts(listOf(active, archived), AccountFilter.TODAS).size)
    }

    @Test
    fun `publica saldos derivados y total de cuentas activas por divisa`() = runTest {
        ledger.saveAccount(account("b", initial = 20_00))
        ledger.saveAccount(account("a", initial = 100_00))
        ledger.saveAccount(account("usd", initial = 50_00, currency = "USD"))
        ledger.saveAccount(account("old", initial = 999_00).copy(archived = true))
        ledger.saveTransaction(transaction("income", "a", type = TransactionType.INGRESO, amount = 30_00))
        ledger.saveTransaction(transaction("expense", "b", type = TransactionType.GASTO, amount = 5_00))
        settings.setHideAmounts(true)

        val state = AccountsViewModel(ledger, settings) { LocalDate.of(2026, 9, 29) }.uiState.first {
            !it.isLoading && it.accounts.size == 4
        }

        assertEquals(130_00L, state.accounts.first { it.account.id == "a" }.balanceMinor)
        assertEquals(15_00L, state.accounts.first { it.account.id == "b" }.balanceMinor)
        assertTrue(state.hideAmounts)
        assertEquals(
            listOf(CurrencyTotal("EUR", 145_00), CurrencyTotal("USD", 50_00)),
            state.totals,
        )
    }

    private fun account(id: String, initial: Long = 0, currency: String = "EUR") =
        Account(id, "Cuenta", AccountType.CORRIENTE, currency, initial, false, 1)

    private fun transaction(
        id: String,
        accountId: String,
        currency: String = "EUR",
        type: TransactionType = TransactionType.GASTO,
        amount: Long = 100,
    ) = Transaction(
        id, type, amount, currency, LocalDate.of(2026, 1, 1), accountId, null,
        "", "", "", TransactionSource.MANUAL, 1, 1,
    )
}
