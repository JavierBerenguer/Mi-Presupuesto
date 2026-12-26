package com.mipatrimonio.app.ui.settings

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.data.repository.NotificationRepository
import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.AccountType
import com.mipatrimonio.app.domain.notifications.AutoConfirmMode
import com.mipatrimonio.app.domain.notifications.GenericSpanishParser
import com.mipatrimonio.app.domain.notifications.NotificationEngine
import com.mipatrimonio.app.domain.notifications.BankNotification
import com.mipatrimonio.app.domain.notifications.NotificationDirection
import com.mipatrimonio.app.domain.notifications.NotificationOutcome
import com.mipatrimonio.app.domain.notifications.NotificationRecordStatus
import com.mipatrimonio.app.testutil.awaitValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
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
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NotificationSettingsViewModelTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private lateinit var db: AppDatabase
    private lateinit var ledger: LedgerRepository
    private lateinit var notifications: NotificationRepository

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        ledger = LedgerRepository(db)
        notifications = NotificationRepository(db, NotificationEngine(listOf(GenericSpanishParser())))
    }

    @After
    fun tearDown() {
        db.close()
        Dispatchers.resetMain()
    }

    @Test
    fun `el aviso de privacidad sigue a la sesion`() = runTest {
        val session = MutableStateFlow(false)
        val viewModel = NotificationSettingsViewModel(notifications, ledger, session)

        assertFalse(viewModel.uiState.first { !it.isLoading }.signedIn)
        session.value = true
        viewModel.uiState.awaitValue { it.signedIn }
    }

    @Test
    fun `autoriza y desautoriza con y sin cuenta asociada`() = runTest {
        ledger.saveAccount(account("account-1"))
        notifications.ensureKnown(PACKAGE)
        val viewModel = NotificationSettingsViewModel(notifications, ledger)
        viewModel.uiState.first { !it.isLoading && it.rules.size == 1 && it.activeAccounts.size == 1 }

        viewModel.setAuthorized(PACKAGE, true)
        var rule = notifications.authorizationRules.awaitValue { rules ->
            rules.singleOrNull()?.let { it.authorized && it.accountId == null } == true
        }.single()
        assertTrue(rule.authorized)
        assertNull(rule.accountId)
        assertEquals(AutoConfirmMode.TODAS, rule.autoConfirmMode)

        viewModel.setAccount(PACKAGE, "account-1")
        rule = notifications.authorizationRules.awaitValue { rules ->
            rules.singleOrNull()?.accountId == "account-1"
        }.single()
        assertTrue(rule.authorized)
        assertEquals("account-1", rule.accountId)

        viewModel.setAuthorized(PACKAGE, false)
        rule = notifications.authorizationRules.awaitValue { rules ->
            rules.singleOrNull()?.let { !it.authorized && it.accountId == "account-1" } == true
        }.single()
        assertFalse(rule.authorized)
        assertEquals("account-1", rule.accountId)
        assertEquals(AutoConfirmMode.TODAS, rule.autoConfirmMode)

        viewModel.setAccount(PACKAGE, null)
        rule = notifications.authorizationRules.awaitValue { rules ->
            rules.singleOrNull()?.let { !it.authorized && it.accountId == null } == true
        }.single()
        assertFalse(rule.authorized)
        assertNull(rule.accountId)
    }

    @Test
    fun `solo expone cuentas activas para asociar`() = runTest {
        ledger.saveAccount(account("active"))
        ledger.saveAccount(account("archived", archived = true))
        val viewModel = NotificationSettingsViewModel(notifications, ledger)

        val state = viewModel.uiState.first { !it.isLoading && it.activeAccounts.isNotEmpty() }

        assertEquals(listOf("active"), state.activeAccounts.map { it.id })
    }

    @Test
    fun `actualiza el modo de registro automatico por aplicacion`() = runTest {
        notifications.ensureKnown(PACKAGE)
        val viewModel = NotificationSettingsViewModel(notifications, ledger)
        viewModel.uiState.first { !it.isLoading && it.rules.size == 1 }

        viewModel.setAutoConfirmMode(PACKAGE, AutoConfirmMode.TODAS)
        val rule = notifications.authorizationRules.awaitValue { rules ->
            rules.singleOrNull()?.autoConfirmMode == AutoConfirmMode.TODAS
        }.single()

        assertEquals(AutoConfirmMode.TODAS, rule.autoConfirmMode)
    }

    @Test
    fun `alta baja y check multicuenta reprocesan pendientes`() = runTest {
        ledger.saveAccount(account("main"))
        ledger.saveAccount(account("usd", currency = "USD"))
        notifications.setAuthorized(PACKAGE, true, "main")
        val seed = (notifications.ingest(BankNotification(PACKAGE, "", "Pago 1 EUR en Uno", 1)) as NotificationOutcome.Registrada).recordId
        notifications.createStructureFromRecord(seed, "Pago", 0..3, 14..16, NotificationDirection.GASTO)
        val viewModel = NotificationSettingsViewModel(notifications, ledger)
        viewModel.uiState.first { !it.isLoading && it.activeAccounts.size == 2 }

        viewModel.setMultiAccount(PACKAGE, true)
        notifications.authorizationRules.awaitValue { it.singleOrNull()?.multiAccount == true }
        viewModel.addAccountMapping(PACKAGE, "USD", "usd")
        val invalid = (notifications.ingest(BankNotification(PACKAGE, "", "USD Pago 2 EUR en Dos", 500_000)) as NotificationOutcome.Registrada).recordId
        assertEquals(NotificationRecordStatus.PENDIENTE_CUENTA.name, db.notificationDao().getRecord(invalid)?.status)
        viewModel.setMultiAccount(PACKAGE, false)
        notifications.authorizationRules.awaitValue { it.singleOrNull()?.multiAccount == false }
        assertEquals(NotificationRecordStatus.AUTOMATIZADA.name, db.notificationDao().getRecord(invalid)?.status)

        viewModel.setAccount(PACKAGE, "usd")
        notifications.authorizationRules.awaitValue { it.singleOrNull()?.accountId == "usd" }
        viewModel.setMultiAccount(PACKAGE, true)
        notifications.authorizationRules.awaitValue { it.singleOrNull()?.multiAccount == true }
        val addPending = (notifications.ingest(BankNotification(PACKAGE, "", "Joint Pago 3 EUR en Tres", 900_000)) as NotificationOutcome.Registrada).recordId
        assertEquals(NotificationRecordStatus.PENDIENTE_CUENTA.name, db.notificationDao().getRecord(addPending)?.status)
        viewModel.addAccountMapping(PACKAGE, "Joint", "main")
        notifications.accountMappings.awaitValue { rows -> rows.any { it.keyNormalized == "joint" } }
        assertEquals(NotificationRecordStatus.AUTOMATIZADA.name, db.notificationDao().getRecord(addPending)?.status)

        viewModel.setAccount(PACKAGE, "main")
        notifications.authorizationRules.awaitValue { it.singleOrNull()?.accountId == "main" }
        val removePending = (notifications.ingest(BankNotification(PACKAGE, "", "USD Pago 4 EUR en Cuatro", 1_300_000)) as NotificationOutcome.Registrada).recordId
        assertEquals(NotificationRecordStatus.PENDIENTE_CUENTA.name, db.notificationDao().getRecord(removePending)?.status)
        val usdMapping = notifications.accountMappings.awaitValue { rows -> rows.any { it.keyNormalized == "usd" } }
            .single { it.keyNormalized == "usd" }
        viewModel.removeAccountMapping(PACKAGE, usdMapping.id)
        notifications.accountMappings.awaitValue { rows -> rows.none { it.id == usdMapping.id } }
        assertEquals(NotificationRecordStatus.AUTOMATIZADA.name, db.notificationDao().getRecord(removePending)?.status)
    }

    private fun account(id: String, archived: Boolean = false, currency: String = "EUR") = Account(
        id = id,
        name = "Cuenta $id",
        type = AccountType.CORRIENTE,
        currency = currency,
        initialBalanceMinor = 0,
        archived = archived,
        createdAt = 1L,
    )

    private companion object {
        const val PACKAGE = "app.bank"
    }
}
