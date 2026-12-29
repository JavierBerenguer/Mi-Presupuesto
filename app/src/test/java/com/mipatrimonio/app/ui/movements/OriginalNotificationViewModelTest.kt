package com.mipatrimonio.app.ui.movements

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.data.repository.NotificationRepository
import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.AccountType
import com.mipatrimonio.app.domain.notifications.BankNotification
import com.mipatrimonio.app.domain.notifications.GenericSpanishParser
import com.mipatrimonio.app.domain.notifications.NotificationDirection
import com.mipatrimonio.app.domain.notifications.NotificationEngine
import com.mipatrimonio.app.domain.notifications.NotificationOutcome
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
class OriginalNotificationViewModelTest {
    private lateinit var db: AppDatabase
    private lateinit var ledger: LedgerRepository
    private lateinit var notifications: NotificationRepository
    private var id = 0

    @Before fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        ledger = LedgerRepository(db) { 5_000L }
        notifications = NotificationRepository(
            db, NotificationEngine(listOf(GenericSpanishParser())), clock = { 10_000L },
            idFactory = { "id-${++id}" }, zoneId = ZoneId.of("UTC"),
        )
    }

    @After fun tearDown() { db.close(); Dispatchers.resetMain() }

    @Test fun `movimiento automatico expone notificacion estructura y regla originales`() = runTest {
        ledger.saveAccount(Account("account", "Cuenta", AccountType.CORRIENTE, "EUR", 0, false, 1))
        notifications.setAuthorized("app.bank", true, "account")
        val recordId = (notifications.ingest(BankNotification("app.bank", "", "Pago 10 EUR en Uno", 1_000)) as NotificationOutcome.Registrada).recordId
        notifications.createStructureFromRecord(recordId, "Pago con tarjeta", 0..3, 15..17, NotificationDirection.GASTO)
        val transaction = ledger.transactions.first { it.size == 1 }.single()

        val viewModel = EntryFormViewModel(
            ledger = ledger,
            entryId = transaction.id,
            today = { LocalDate.of(2026, 9, 29) },
            notifications = notifications,
        )
        val original = viewModel.uiState.first { !it.isLoading && it.originalNotification != null }.originalNotification

        assertNotNull(original)
        assertEquals("Pago 10 EUR en Uno", original?.text)
        assertEquals("Pago con tarjeta", original?.structureName)
        assertEquals("Uno", original?.ruleName)
        assertNull(original?.configurableRecordId)
    }

    @Test fun `movimiento con general permite configurar hasta que existe regla habilitada`() = runTest {
        ledger.saveAccount(Account("account", "Cuenta", AccountType.CORRIENTE, "EUR", 0, false, 1))
        notifications.setAuthorized("app.bank", true, "account")
        val seed = (notifications.ingest(BankNotification("app.bank", "", "Pago 10 EUR en Uno", 1_000)) as NotificationOutcome.Registrada).recordId
        notifications.createStructureFromRecord(seed, "Pago con tarjeta", 0..3, 15..17, NotificationDirection.GASTO)
        val generalId = (notifications.ingest(BankNotification("app.bank", "", "Pago 20 EUR en Dos", 500_000)) as NotificationOutcome.Registrada).recordId
        val transactionId = requireNotNull(db.notificationDao().getRecord(generalId)?.transactionId)

        val beforeRule = EntryFormViewModel(
            ledger = ledger,
            entryId = transactionId,
            notifications = notifications,
        ).uiState.first { !it.isLoading && it.originalNotification != null }.originalNotification
        assertTrue(beforeRule?.usesStructureDefaults == true)
        assertEquals(generalId, beforeRule?.configurableRecordId)

        notifications.createRuleForRecord(generalId, com.mipatrimonio.app.domain.notifications.NotificationRuleValues())
        val afterRule = EntryFormViewModel(
            ledger = ledger,
            entryId = transactionId,
            notifications = notifications,
        ).uiState.first { !it.isLoading && it.originalNotification != null }.originalNotification
        // El apunte es del mismo día: pasa a seguir la regla nueva del comercio.
        assertTrue(afterRule?.usesStructureDefaults == false)
        assertNull(afterRule?.configurableRecordId)
    }

    @Test fun `transferencia automatica expone su notificacion original`() = runTest {
        for (id in listOf("account", "ahorro")) {
            ledger.saveAccount(Account(id, id, AccountType.CORRIENTE, "EUR", 0, false, 1))
        }
        notifications.setAuthorized("app.bank", true, "account")
        val recordId = (notifications.ingest(BankNotification("app.bank", "", "Bizum 10 EUR de Ana", 1_000)) as NotificationOutcome.Registrada).recordId
        notifications.createStructureFromRecord(
            recordId, "Bizum", 0..4, 16..18, NotificationDirection.INGRESO,
            ruleValues = com.mipatrimonio.app.domain.notifications.NotificationRuleValues(transferAccountId = "ahorro"),
            target = com.mipatrimonio.app.domain.notifications.NotificationTarget.TRANSFERENCIA,
        )
        val transfer = ledger.transfers.first { it.size == 1 }.single()

        val original = EntryFormViewModel(ledger = ledger, entryId = transfer.id, notifications = notifications)
            .uiState.first { !it.isLoading && it.originalNotification != null }.originalNotification
        assertEquals("Bizum 10 EUR de Ana", original?.text)
        assertEquals("Ana", original?.ruleName)
        assertNull(original?.configurableRecordId)
    }

    @Test fun `poner cuenta a la regla con el apunte abierto cierra el formulario y no deja recuperarlo`() = runTest {
        for (id in listOf("account", "ahorro")) {
            ledger.saveAccount(Account(id, id, AccountType.CORRIENTE, "EUR", 0, false, 1))
        }
        notifications.setAuthorized("app.bank", true, "account")
        val seed = (notifications.ingest(BankNotification("app.bank", "", "Bizum 10 EUR de Ana", 1_000)) as NotificationOutcome.Registrada).recordId
        notifications.createStructureFromRecord(
            seed, "Bizum", 0..4, 16..18, NotificationDirection.INGRESO,
            target = com.mipatrimonio.app.domain.notifications.NotificationTarget.TRANSFERENCIA,
        )
        val general = (notifications.ingest(BankNotification("app.bank", "", "Bizum 20 EUR de Luis", 500_000)) as NotificationOutcome.Registrada).recordId
        val entry = ledger.transactions.first { it.size == 2 }.single { it.amountMinor == 2_000L }
        val form = EntryFormViewModel(ledger = ledger, entryId = entry.id, notifications = notifications)
        form.uiState.first { !it.isLoading && it.originalNotification?.configurableRecordId == general }

        notifications.createRuleForRecord(
            general, com.mipatrimonio.app.domain.notifications.NotificationRuleValues(transferAccountId = "ahorro"),
        )
        assertEquals(EntrySavedEvent.CLOSE, form.saved.first())
        assertTrue(form.uiState.first { !it.isLoading && it.notFound }.notFound)
        val failure = runCatching { ledger.saveTransaction(entry) }.exceptionOrNull()
        assertTrue(failure is IllegalArgumentException)
        assertTrue(ledger.transactions.first().none { it.id == entry.id })
        assertEquals(2_000L, ledger.transfers.first().single().fromAmountMinor)
    }
}
