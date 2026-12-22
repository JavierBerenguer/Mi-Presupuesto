package com.mipatrimonio.app.data.backup

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.AccountType
import com.mipatrimonio.app.data.repository.RecurringRepository
import com.mipatrimonio.app.domain.model.RecurringKind
import com.mipatrimonio.app.domain.model.RecurringPeriodUnit
import com.mipatrimonio.app.domain.model.RecurringRule
import com.mipatrimonio.app.domain.model.ReminderOption
import com.mipatrimonio.app.domain.model.Transaction
import com.mipatrimonio.app.domain.model.TransactionSource
import com.mipatrimonio.app.domain.model.TransactionType
import com.mipatrimonio.app.testutil.SettingsStoreRule
import java.time.LocalDate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupGruposMarcadosTest {
    @get:Rule val settingsRule = SettingsStoreRule()
    private lateinit var db: AppDatabase
    private lateinit var ledger: LedgerRepository
    private var now = 100L

    @Before fun setUp() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        ledger = LedgerRepository(db) { now++ }
        ledger.saveAccount(Account("eur", "EUR", AccountType.CORRIENTE, "EUR", 0, false, 1))
        ledger.saveAccount(Account("usd", "USD", AccountType.CORRIENTE, "USD", 0, false, 1))
        listOf("P", "C", "Q").forEach { ledger.saveTransaction(tx(it)) }
        ledger.groupTransactions("P", listOf("C"))
        ledger.deleteTransaction("C")
    }

    @After fun tearDown() = db.close()

    @Test fun `un hijo borrado sale del grupo y el principal puede agruparse bajo otro con copia valida`() = runBlocking {
        assertNull(db.transactionDao().getAllIncludingDeleted().single { it.id == "C" }.groupParentId)
        ledger.groupTransactions("Q", listOf("P"))
        exportValidateRestore()
        assertEquals("Q", db.transactionDao().getById("P")?.groupParentId)
    }

    @Test fun `un hijo borrado no impide cambiar la divisa del principal ni la copia`() = runBlocking {
        val parent = ledger.transactions.first().single { it.id == "P" }
        ledger.saveTransaction(parent.copy(accountId = "usd", currency = "USD"))
        exportValidateRestore()
        assertEquals("USD", db.transactionDao().getById("P")?.currency)
    }

    @Test fun `editar una orden con un hijo colgando de su repeticion suelta al hijo y la copia es valida`() = runBlocking {
        val recurring = RecurringRepository(db, clock = { now++ }, today = { LocalDate.of(2026, 10, 1) })
        recurring.saveRule(
            RecurringRule(
                "r", RecurringKind.GASTO, 100, "EUR", "eur", null, null, "Alquiler", "", LocalDate.of(2026, 10, 1),
                1, RecurringPeriodUnit.MES, null, ReminderOption.NO, null, null, false, 1, 1,
            ),
        )
        recurring.generatePending(LocalDate.of(2026, 10, 1))
        val repetition = "recurrente:r:${LocalDate.of(2026, 10, 1).toEpochDay()}"
        ledger.groupTransactions(repetition, listOf("Q"))

        recurring.saveRule(
            recurring.rules.first().single().copy(accountId = "usd", currency = "USD"),
        )
        exportValidateRestore()

        val child = db.transactionDao().getById("Q")
        assertNull(child?.groupParentId)
        assertEquals(null, child?.deletedAt)
    }

    private suspend fun exportValidateRestore() {
        val repository = BackupRepository(db, settingsRule.repository, "test")
        val data = BackupJson().decode(BackupJson().encode(repository.export()))
        BackupValidator.validate(data)
        repository.restore(data)
    }

    private fun tx(id: String) = Transaction(
        id, TransactionType.GASTO, 100, "EUR", LocalDate.of(2026, 10, 1), "eur", null, id, "", "",
        TransactionSource.MANUAL, 1, 1,
    )
}
