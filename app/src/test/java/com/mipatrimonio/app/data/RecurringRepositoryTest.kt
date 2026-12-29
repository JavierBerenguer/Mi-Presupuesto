package com.mipatrimonio.app.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.data.repository.RecurringRepository
import com.mipatrimonio.app.data.sync.LedgerIds
import com.mipatrimonio.app.data.sync.LedgerTable
import com.mipatrimonio.app.domain.calc.BalanceCalculator
import com.mipatrimonio.app.domain.calc.BudgetCalculator
import com.mipatrimonio.app.domain.calc.AccountBalance
import com.mipatrimonio.app.domain.calc.NetWorthCalculator
import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.AccountType
import com.mipatrimonio.app.domain.model.Budget
import com.mipatrimonio.app.domain.model.BudgetPeriod
import com.mipatrimonio.app.domain.model.RecurringKind
import com.mipatrimonio.app.domain.model.RecurringPeriodUnit
import com.mipatrimonio.app.domain.model.RecurringRule
import com.mipatrimonio.app.domain.model.ReminderOption
import com.mipatrimonio.app.domain.model.TransactionSource
import java.time.LocalDate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RecurringRepositoryTest {
    private lateinit var db: AppDatabase
    private lateinit var ledger: LedgerRepository
    private lateinit var recurring: RecurringRepository
    private var now = 100L

    @Before
    fun setUp() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        ledger = LedgerRepository(db) { now++ }
        recurring = RecurringRepository(db, clock = { now++ }, today = { LocalDate.of(2026, 1, 2) })
        ledger.saveAccount(Account("a", "Origen", AccountType.CORRIENTE, "EUR", 1_000, false, 1))
        ledger.saveAccount(Account("b", "Destino", AccountType.CORRIENTE, "EUR", 0, false, 2))
    }

    @After
    fun tearDown() = db.close()

    private fun rule(id: String = "r", kind: RecurringKind = RecurringKind.GASTO) = RecurringRule(
        id, kind, 100, "EUR", "a", "b".takeIf { kind == RecurringKind.TRANSFERENCIA }, null,
        "Alquiler", "", LocalDate.of(2026, 1, 1), 1, RecurringPeriodUnit.MES,
        null, ReminderOption.NO, null, null, false, 1, 1,
    )

    @Test
    fun `crud lista y archiva sin borrar historial`() = runBlocking<Unit> {
        recurring.saveRule(rule())
        assertEquals("Alquiler", recurring.rules.first().single().description)
        recurring.generatePending(LocalDate.of(2026, 3, 1))
        recurring.setArchived("r", true)
        recurring.generatePending(LocalDate.of(2026, 3, 1))
        assertTrue(recurring.rules.first().single().archived)
        assertEquals(1, ledger.transactions.first().size)
        recurring.deleteRule("r")
        assertTrue(recurring.rules.first().isEmpty())
        assertEquals(1, ledger.transactions.first().size)
    }

    @Test
    fun `dos generaciones consecutivas son idempotentes y actualizan la marca`() = runBlocking<Unit> {
        recurring.saveRule(rule())
        val first = recurring.generatePending(LocalDate.of(2026, 3, 1))
        val second = recurring.generatePending(LocalDate.of(2026, 3, 1))
        assertEquals(3, first.movementsCreated)
        assertEquals(0, second.movementsCreated)
        assertEquals(3, ledger.transactions.first().size)
        assertTrue(ledger.transactions.first().all { it.source == TransactionSource.RECURRENTE })
        assertEquals(LocalDate.of(2026, 3, 1), recurring.rules.first().single().lastGeneratedDate)
    }

    @Test
    fun `transferencia recurrente crea transfer y no transaccion`() = runBlocking<Unit> {
        recurring.saveRule(rule(kind = RecurringKind.TRANSFERENCIA))
        recurring.generatePending(LocalDate.of(2026, 1, 1))
        assertTrue(ledger.transactions.first().isEmpty())
        assertEquals(1, ledger.transfers.first().size)
        assertEquals(
            900L,
            BalanceCalculator.balance(
                ledger.accounts.first().first { it.id == "a" }, emptyList(), ledger.transfers.first(),
                today = LocalDate.of(2026, 1, 1),
            ),
        )
    }

    @Test
    fun `editar importe solo afecta movimientos futuros`() = runBlocking<Unit> {
        recurring.saveRule(rule())
        recurring.generatePending(LocalDate.of(2026, 1, 1))
        recurring.saveRule(recurring.rules.first().single().copy(amountMinor = 250))
        recurring.generatePending(LocalDate.of(2026, 2, 1))
        assertEquals(listOf(100L, 250L), ledger.transactions.first().sortedBy { it.date }.map { it.amountMinor })
    }

    @Test
    fun `movimiento generado fluye por saldo presupuesto y patrimonio`() = runBlocking<Unit> {
        recurring.saveRule(rule())
        recurring.generatePending(LocalDate.of(2026, 1, 1))
        val account = ledger.accounts.first().first { it.id == "a" }
        val balance = BalanceCalculator.balance(
            account, ledger.transactions.first(), ledger.transfers.first(), today = LocalDate.of(2026, 1, 15),
        )
        val budget = Budget("budget", null, BudgetPeriod.MENSUAL, 500, "EUR", false)
        val spent = BudgetCalculator.status(
            budget, ledger.transactions.first(), emptyList(), LocalDate.of(2026, 1, 15),
            LocalDate.of(2026, 1, 15),
        ).spentMinor
        val netWorth = NetWorthCalculator.compute("EUR", listOf(AccountBalance(account, balance)))
        assertEquals(900L, balance)
        assertEquals(100L, spent)
        assertEquals(900L, netWorth.totalMinor)
    }

    @Test
    fun `horizonte de 31 dias genera dos movimientos y solo el de hoy afecta importes`() = runBlocking<Unit> {
        val today = LocalDate.of(2026, 1, 2)
        recurring.saveRule(rule().copy(startDate = today))

        val result = recurring.generatePending(RecurringRepository.generationLimit(today))
        val repeated = recurring.generatePending(RecurringRepository.generationLimit(today))
        val transactions = ledger.transactions.first()
        val account = ledger.accounts.first().first { it.id == "a" }

        assertEquals(2, result.movementsCreated)
        assertEquals(0, repeated.movementsCreated)
        assertEquals(listOf(today, today.plusMonths(1)), transactions.sortedBy { it.date }.map { it.date })
        assertEquals(
            900L,
            BalanceCalculator.balance(account, transactions, ledger.transfers.first(), today = today),
        )
    }

    @Test
    fun `gasto ingreso y transferencia mantienen horizonte de 31 dias`() = runBlocking<Unit> {
        val today = LocalDate.of(2026, 1, 2)
        recurring.saveRule(rule("expense", RecurringKind.GASTO).copy(startDate = today))
        recurring.saveRule(rule("income", RecurringKind.INGRESO).copy(startDate = today))
        recurring.saveRule(rule("transfer", RecurringKind.TRANSFERENCIA).copy(startDate = today))

        recurring.generatePending(RecurringRepository.generationLimit(today))

        assertEquals(4, ledger.transactions.first().size)
        assertEquals(2, ledger.transfers.first().size)
        assertTrue((ledger.transactions.first().map { it.date } + ledger.transfers.first().map { it.date })
            .contains(today.plusMonths(1)))
    }

    @Test
    fun `editar una orden de gasto conserva sus repeticiones futuras con los valores nuevos`() = runBlocking<Unit> {
        recurring.saveRule(rule())
        recurring.generatePending(LocalDate.of(2026, 4, 1))
        recurring.saveRule(recurring.rules.first().single().copy(amountMinor = 250))
        recurring.generatePending(LocalDate.of(2026, 4, 1))

        val shown = ledger.transactions.first().sortedBy { it.date }
        assertEquals(4, shown.size)
        assertEquals(listOf(100L, 250L, 250L, 250L), shown.map { it.amountMinor })
        assertTrue(db.transactionDao().getAllIncludingDeleted().all { it.deletedAt == null })
    }

    @Test
    fun `editar una transferencia recurrente conserva sus repeticiones futuras con los valores nuevos`() = runBlocking<Unit> {
        recurring.saveRule(rule(kind = RecurringKind.TRANSFERENCIA))
        recurring.generatePending(LocalDate.of(2026, 4, 1))
        recurring.saveRule(recurring.rules.first().single().copy(amountMinor = 250))
        recurring.generatePending(LocalDate.of(2026, 4, 1))

        val shown = ledger.transfers.first().sortedBy { it.date }
        assertEquals(4, shown.size)
        assertEquals(listOf(100L, 250L, 250L, 250L), shown.map { it.fromAmountMinor })
        assertTrue(db.transferDao().getAllIncludingDeleted().all { it.deletedAt == null })
    }

    @Test
    fun `borrar la orden deja sus repeticiones futuras marcadas e invisibles`() = runBlocking<Unit> {
        recurring.saveRule(rule())
        recurring.generatePending(LocalDate.of(2026, 4, 1))
        recurring.deleteRule("r")

        assertEquals(listOf(LocalDate.of(2026, 1, 1)), ledger.transactions.first().map { it.date })
        val all = db.transactionDao().getAllIncludingDeleted()
        assertEquals(4, all.size)
        assertEquals(3, all.count { it.deletedAt != null })
    }

    @Test
    fun `los uuid de otro movil se respetan se marcan y se reviven sin duplicar`() = runBlocking<Unit> {
        val today = LocalDate.of(2026, 1, 2)
        val expense = rule().copy(startDate = today, endDate = today)
        val transfer = rule("t", RecurringKind.TRANSFERENCIA).copy(startDate = today, endDate = today)
        recurring.saveRule(expense)
        recurring.saveRule(transfer)
        val dao = db.recurringRuleDao()
        val initial = dao.getActive()
        recurring.generatePending(today)

        val txns = db.transactionDao()
        val transfers = db.transferDao()
        val txn = txns.getAllIncludingDeleted().single()
        val tr = transfers.getAllIncludingDeleted().single()
        val txnId = LedgerIds.remote(LedgerTable.APUNTES, txn.id)
        val trId = LedgerIds.remote(LedgerTable.TRANSFERENCIAS, tr.id)
        txns.deleteAllForRestore()
        transfers.deleteAllForRestore()
        txns.upsert(txn.copy(id = txnId))
        transfers.upsert(tr.copy(id = trId))
        initial.forEach { dao.upsert(it) }

        assertEquals(0, recurring.resumePending().movementsCreated)
        initial.forEach { assertEquals(it.updatedAt, dao.getById(it.id)?.updatedAt) }
        recurring.setArchived("r", true)
        recurring.saveRule(transfer.copy(amountMinor = 250))
        assertTrue(txns.getAllIncludingDeleted().single().deletedAt != null)
        assertTrue(transfers.getAllIncludingDeleted().single().deletedAt != null)
        recurring.setArchived("r", false)
        assertEquals(today.minusDays(1), recurring.getRule("r")?.lastGeneratedDate)
        assertEquals(2, recurring.resumePending().movementsCreated)
        assertEquals(0, recurring.resumePending().movementsCreated)
        assertEquals(txnId, txns.getAllIncludingDeleted().single().id)
        assertEquals(trId, transfers.getAllIncludingDeleted().single().id)
        assertEquals(250L, ledger.transfers.first().single().fromAmountMinor)
    }

    @Test
    fun `una orden sin marca conserva el inicio al editar archivar y reactivar`() = runBlocking<Unit> {
        recurring.saveRule(rule())
        recurring.saveRule(rule().copy(amountMinor = 150))
        recurring.setArchived("r", true)
        recurring.setArchived("r", false)
        assertEquals(null, recurring.getRule("r")?.lastGeneratedDate)
        assertEquals(2, recurring.resumePending().movementsCreated)
        recurring.deleteRule("r")
        assertEquals(listOf("r"), recurring.deletedRuleIds())
        val deleted = requireNotNull(db.recurringRuleDao().getByIdIncludingDeleted("r"))
        assertEquals(deleted.updatedAt, deleted.deletedAt)
        recurring.saveRule(rule())
        assertTrue(recurring.deletedRuleIds().isEmpty())
        assertTrue(requireNotNull(recurring.getRule("r")).updatedAt > deleted.updatedAt)
    }

    @Test
    fun `destino archivado aplaza la transferencia sin avanzar la marca`() = runBlocking<Unit> {
        recurring.saveRule(rule(kind = RecurringKind.TRANSFERENCIA))
        val destination = ledger.accounts.first().single { it.id == "b" }
        ledger.saveAccount(destination.copy(archived = true))
        assertEquals(0, recurring.resumePending().movementsCreated)
        assertEquals(null, recurring.getRule("r")?.lastGeneratedDate)
        ledger.saveAccount(destination)
        assertEquals(2, recurring.resumePending().movementsCreated)
    }

    @Test
    fun `relee gasto y transferencia aunque se archiven despues de listar`() = runBlocking<Unit> {
        val today = LocalDate.of(2026, 1, 2)
        recurring.saveRule(rule("primera"))
        recurring.saveRule(rule("gasto").copy(createdAt = 2))
        recurring.saveRule(rule("traspaso", RecurringKind.TRANSFERENCIA).copy(createdAt = 3))
        db.openHelper.writableDatabase.execSQL(
            """CREATE TRIGGER archivar_pendientes AFTER INSERT ON txn BEGIN
                UPDATE recurring_rule SET archived = 1 WHERE id IN ('gasto', 'traspaso');
            END""",
        )
        val result = recurring.generatePending(today)
        assertEquals(1, result.rulesProcessed)
        assertEquals(1, db.transactionDao().getAllLive().size)
        assertTrue(db.transferDao().getAllLive().isEmpty())
        for (id in listOf("gasto", "traspaso")) {
            val archived = requireNotNull(recurring.getRule(id))
            assertTrue(archived.archived)
            assertEquals(null, archived.lastGeneratedDate)
        }
    }

    @Test
    fun `un periodo imposible no impide generar la siguiente orden`() = runBlocking<Unit> {
        // Puede quedar de una versión anterior: al guardar ya no se admite.
        recurring.saveRule(rule())
        db.recurringRuleDao().upsert(requireNotNull(db.recurringRuleDao().getById("r"))
            .copy(periodUnit = "ANIO", periodQuantity = Int.MAX_VALUE))
        recurring.saveRule(rule("otra").copy(createdAt = 2))
        val result = recurring.generatePending(LocalDate.of(2026, 1, 2))
        assertEquals(1, result.movementsCreated)
        assertEquals(1, result.rulesProcessed)
        assertEquals(null, recurring.getRule("r")?.lastGeneratedDate)
        assertEquals(LocalDate.of(2026, 1, 1), recurring.getRule("otra")?.lastGeneratedDate)
    }

    @Test
    fun `el periodo y los dias de aviso tienen los topes de la web`() = runBlocking<Unit> {
        val custom = rule().copy(reminder = ReminderOption.PERSONALIZADO)
        recurring.saveRule(custom.copy(periodQuantity = 999, reminderCustomDays = 365))
        listOf(rule().copy(periodQuantity = 0), rule().copy(periodQuantity = 1000),
            custom.copy(reminderCustomDays = -1), custom.copy(reminderCustomDays = 366)).forEach {
            assertTrue(runCatching { recurring.saveRule(it) }.exceptionOrNull() is IllegalArgumentException)
        }
        assertEquals(999, recurring.getRule("r")?.periodQuantity)
    }

    @Test
    fun `los avisos no se reprograman por la marca ni por la hora de la nube`() = runBlocking<Unit> {
        recurring.saveRule(rule())
        val before = recurring.reminderRules.first()
        val dao = db.recurringRuleDao()
        dao.upsert(requireNotNull(dao.getById("r")).copy(updatedAt = 9_999, lastGeneratedEpochDay = 9_999))
        assertEquals(before, recurring.reminderRules.first())
        recurring.saveRule(rule().copy(reminder = ReminderOption.EXACTO))
        assertTrue(before != recurring.reminderRules.first())
    }

    @Test
    fun `las ediciones avanzan aunque el reloj vaya por detras`() = runBlocking<Unit> {
        recurring.saveRule(rule())
        val initial = requireNotNull(recurring.getRule("r")).updatedAt
        now = 1L
        recurring.saveRule(rule().copy(amountMinor = 200))
        assertEquals(initial + 1, recurring.getRule("r")?.updatedAt)
        recurring.setArchived("r", true)
        assertEquals(initial + 2, recurring.getRule("r")?.updatedAt)
        recurring.deleteRule("r")
        val deleted = requireNotNull(db.recurringRuleDao().getByIdIncludingDeleted("r"))
        assertEquals(initial + 3, deleted.updatedAt)
        assertEquals(deleted.updatedAt, deleted.deletedAt)
    }
}
