package com.mipatrimonio.app.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.data.db.*
import com.mipatrimonio.app.data.repository.NotificationRepository
import com.mipatrimonio.app.domain.calc.BalanceCalculator
import com.mipatrimonio.app.domain.calc.BudgetCalculator
import com.mipatrimonio.app.domain.calc.StatsCalculator
import com.mipatrimonio.app.domain.model.Budget
import com.mipatrimonio.app.domain.model.BudgetPeriod
import com.mipatrimonio.app.domain.notifications.*
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NotificationTransferRepositoryTest {
    private lateinit var db: AppDatabase
    private lateinit var repository: NotificationRepository
    private var now = 10 * DAY + 10_000
    private var nextId = 0

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        repository = NotificationRepository(
            db, NotificationEngine(listOf(GenericSpanishParser())), { now++ }, { "id-${++nextId}" },
            zoneId = ZoneOffset.UTC,
        )
    }

    @After fun tearDown() = db.close()

    private fun message(name: String = OWNER, amount: String = "15,00", at: Long = now, joint: Boolean = true) =
        BankNotification(BANK, "Transferencia recibida",
            (if (joint) "Javier & Juan · " else "") + "Has recibido $amount€ de $name", at)

    private suspend fun ingest(message: BankNotification): String =
        (repository.ingest(message) as NotificationOutcome.Registrada).recordId

    private suspend fun record(id: String) = requireNotNull(db.notificationDao().getRecord(id))

    private suspend fun transfer(id: String): TransferEntity {
        val row = record(id)
        assertEquals(NotificationRecordStatus.AUTOMATIZADA.name, row.status)
        assertNull(row.transactionId)
        assertNull(row.syncMovementId)
        return requireNotNull(db.transferDao().getById(requireNotNull(row.transferId)))
    }

    private suspend fun transaction(id: String) =
        requireNotNull(db.transactionDao().getById(requireNotNull(record(id).transactionId)))

    private suspend fun setupStructure(
        direction: NotificationDirection = NotificationDirection.INGRESO,
        account: String? = "personal",
        target: NotificationTarget = NotificationTarget.TRANSFERENCIA,
    ): Pair<String, NotificationStructure> {
        for (id in listOf("principal", "conjunta", "personal", "ahorro")) {
            db.accountDao().upsert(AccountEntity(id, id, "CORRIENTE", "EUR", 0, false, now, now))
        }
        db.categoryDao().upsert(CategoryEntity("general", "General", "INGRESO", null, 0, false, 0))
        repository.setAuthorized(BANK, true, "principal")
        repository.updateMultiAccount(BANK, true)
        repository.addAccountMapping(BANK, "Javier & Juan", "conjunta")
        val seed = ingest(message())
        val text = record(seed).text
        val key = text.indexOf("Has recibido") until text.indexOf("Has recibido") + "Has recibido".length
        val name = text.indexOf(OWNER)..text.lastIndex
        val defaults = NotificationDefaults("General", "Detalle", "general")
        val values = NotificationRuleValues(transferAccountId = account)
        return seed to repository.createStructureFromRecord(
            seed, "Transferencia", key, name, direction, defaults, values, target, generatesRoundUp = true,
        )
    }

    @Test fun `crea una sola transferencia desde la cuenta del nombre a la de la multicuenta`() = runTest {
        val (seed, structure) = setupStructure()
        assertFalse(structure.target.isInvestment)
        assertFalse(structure.target.acceptsProductType("accion"))
        assertFalse(structure.generatesRoundUp)
        val saved = transfer(seed)
        assertEquals("personal", saved.fromAccountId)
        assertEquals("conjunta", saved.toAccountId)
        assertEquals(1500L, saved.fromAmountMinor)
        assertEquals(1500L, saved.toAmountMinor)
        assertEquals(10L, saved.epochDay)
        assertEquals("General", saved.description)
        assertNull(saved.categoryId)
        assertEquals(seed, repository.recordForTransfer(saved.id)?.id)
        assertTrue(repository.ingest(message(at = 10 * DAY + 250_000)) is NotificationOutcome.Duplicada)
        assertEquals(1, db.transferDao().getAllLive().size)
        val other = transfer(ingest(message("$OWNER.", "16", joint = false)))
        assertEquals("personal", other.fromAccountId)
        assertEquals("principal", other.toAccountId)
    }

    @Test fun `la transferencia mueve saldos y no cuenta como ingreso ni en presupuestos`() = runTest {
        val saved = transfer(setupStructure().first)
        val transactions = db.transactionDao().getAllLive().map { it.toDomain() }
        val day = LocalDate.ofEpochDay(10)
        val budget = Budget("b", "Mensual", 10000, "EUR", BudgetPeriod.MENSUAL, day, null, 80, emptyList(), false)
        assertTrue(transactions.isEmpty())
        assertEquals(0L, StatsCalculator.totals(transactions, "EUR", day..day, day).incomeMinor)
        assertEquals(0L, BudgetCalculator.status(budget, transactions, emptyList(), day, day).spentMinor)
        val balances = db.accountDao().getAllForBackup().associate { account ->
            account.id to BalanceCalculator.balance(account.toDomain(), transactions, listOf(saved.toDomain()), day)
        }
        assertEquals(-1500L, balances["personal"])
        assertEquals(1500L, balances["conjunta"])
        assertEquals(0L, balances.values.sum())
    }

    @Test fun `un nombre sin cuenta crea un apunte y avisa y al ponerle cuenta se convierte solo el suyo`() = runTest {
        val seed = setupStructure().first
        val ana = ingest(message("Ana López"))
        assertEquals("Ana López", repository.pendingAlertFor(ana)?.newMerchant?.merchant)
        val tx = transaction(ana)
        assertEquals("INGRESO", tx.type)
        assertEquals("conjunta", tx.accountId)
        assertEquals("general", tx.categoryId)
        assertEquals("Detalle", tx.notes)
        repository.createRuleForRecord(ana, NotificationRuleValues(transferAccountId = "ahorro"))
        assertEquals("ahorro", transfer(ana).fromAccountId)
        assertEquals("personal", transfer(seed).fromAccountId)
    }

    @Test fun `descartar no suelta la transferencia y con la regla desactivada vuelve a crear apuntes`() = runTest {
        val seed = setupStructure().first
        val saved = transfer(seed)
        repository.discardRecord(seed)
        assertTrue(runCatching { repository.markRecordCreatedManually(seed, "tx") }.isFailure)
        assertEquals(saved, transfer(seed))
        repository.setRuleEnabled(requireNotNull(record(seed).ruleId), false)
        val fallback = ingest(message(amount = "17"))
        assertNull(record(fallback).ruleId)
        assertEquals("INGRESO", transaction(fallback).type)
    }

    @Test fun `marcar la transferencia desvincula y purgar la cuenta elimina la referencia de la regla`() = runTest {
        val (seed, structure) = setupStructure()
        val saved = transfer(seed)
        db.transferDao().markDeleted(saved.id, now++)
        assertNull(record(seed).transferId)
        assertNotNull(db.transferDao().getByIdIncludingDeleted(saved.id)?.deletedAt)
        db.accountDao().deleteById("personal")
        assertNull(db.transferDao().getByIdIncludingDeleted(saved.id))
        assertNull(repository.rules(structure.id).first().single().transferAccountId)
        repository.reprocessPending()
        assertTrue(db.transactionDao().getAllLive().isEmpty())
    }

    @Test fun `segun signo solo recibe con mas y enviada ignora el signo`() = runTest {
        val (seed, structure) = setupStructure(NotificationDirection.SEGUN_SIGNO)
        assertEquals("conjunta", transfer(seed).fromAccountId)
        assertEquals("personal", transfer(seed).toAccountId)
        assertEquals("personal", transfer(ingest(message(amount = "+12,00"))).fromAccountId)
        repository.saveStructure(structure.copy(direction = NotificationDirection.GASTO))
        assertEquals("personal", transfer(ingest(message(amount = "+18,00"))).toAccountId)
    }

    @Test fun `cuenta invalida deja pendiente hasta corregir y reprocesar una sola vez`() = runTest {
        val (seed, structure) = setupStructure(account = "conjunta")
        val rule = repository.rules(structure.id).first().single()
        val account = requireNotNull(db.accountDao().getById("personal"))
        suspend fun checkPending() {
            repository.reprocessPending()
            val row = record(seed)
            assertEquals(NotificationRecordStatus.PENDIENTE_CUENTA.name, row.status)
            assertEquals(rule.id, row.ruleId)
            assertTrue(db.transactionDao().getAllLive().isEmpty())
            assertTrue(db.transferDao().getAllLive().isEmpty())
        }
        assertEquals(TransferAccountProblem.SAME, transferAccountProblem(account.toDomain(), "personal", "EUR"))
        checkPending()
        for ((invalid, reason) in listOf(
            account.copy(archived = true) to TransferAccountProblem.ARCHIVED,
            account.copy(useInApp = false) to TransferAccountProblem.DISABLED,
            account.copy(currency = "USD") to TransferAccountProblem.CURRENCY,
            account.copy(deletedAt = now) to TransferAccountProblem.MISSING,
        )) {
            db.accountDao().upsert(invalid)
            assertEquals(reason, transferAccountProblem(db.accountDao().getById("personal")?.toDomain(), "conjunta", "EUR"))
            repository.saveRule(rule.copy(transferAccountId = "personal"))
            checkPending()
        }
        db.accountDao().upsert(account)
        repeat(2) { repository.reprocessPending() }
        assertEquals(transfer(seed), db.transferDao().getAllLive().single())
    }

    @Test fun `convierte el registro de partida antiguo y los de hoy y conserva la marca de borrado`() = runTest {
        setupStructure()
        val old = ingest(message("Ana", "20", 5 * DAY))
        val yesterday = ingest(message("Ana", "21", 9 * DAY))
        val today = ingest(message("Ana.", "22"))
        val original = transaction(old)
        val rule = repository.createRuleForRecord(old, NotificationRuleValues("Ahorro", transferAccountId = "ahorro"))
        repository.saveRule(rule)
        assertEquals(5L, transfer(old).epochDay)
        assertEquals("Ahorro", transfer(today).description)
        assertNotNull(db.transactionDao().getByIdIncludingDeleted(original.id)?.deletedAt)
        assertNull(repository.recordForTransaction(original.id))
        assertEquals(transaction(yesterday), db.transactionDao().getAllLive().single())
        assertEquals(3, db.transferDao().getAllLive().size)
    }

    @Test fun `si falla el cambio de vinculo se revierte la conversion completa`() = runTest {
        val (seed, structure) = setupStructure(account = null)
        val original = transaction(seed)
        val rule = repository.rules(structure.id).first().single()
        db.openHelper.writableDatabase.execSQL(
            """CREATE TRIGGER reject_conversion BEFORE UPDATE ON notification_record
               WHEN NEW.transferId IS NOT NULL
               BEGIN SELECT RAISE(ABORT, 'conversion'); END""",
        )
        val result = runCatching { repository.saveRule(rule.copy(transferAccountId = "personal")) }
        assertTrue(result.isFailure)
        assertEquals(original, transaction(seed))
        assertNull(record(seed).transferId)
        assertEquals(rule, repository.rules(structure.id).first().single())
        assertTrue(db.transferDao().getAllIncludingDeleted().isEmpty())
    }

    @Test fun `cambiar tipo conserva la regla y convertir respeta apuntes editados agrupados o borrados`() = runTest {
        val (seed, structure) = setupStructure(account = null, target = NotificationTarget.APUNTE)
        val rule = repository.rules(structure.id).first().single()
        repository.saveStructure(structure.copy(target = NotificationTarget.TRANSFERENCIA))
        assertEquals(rule.id, repository.rules(structure.id).first().single().id)
        val edited = listOf<(TransactionEntity) -> TransactionEntity>(
            { it.copy(amountMinor = 1) }, { it.copy(accountId = "principal") },
            { it.copy(epochDay = 9) }, { it.copy(type = "GASTO") },
        ).mapIndexed { index, edit ->
            val row = edit(transaction(ingest(message(amount = (30 + index).toString()))))
            db.transactionDao().upsert(row)
            row
        }
        val parent = transaction(ingest(message(amount = "40")))
        val child = transaction(ingest(message(amount = "41"))).copy(groupParentId = parent.id)
        db.transactionDao().upsert(child)
        val deleted = ingest(message(amount = "42"))
        db.transactionDao().markDeleted(transaction(deleted).id, now++)
        repository.saveRule(rule.copy(transferAccountId = "conjunta"))
        assertTrue(db.transferDao().getAllLive().isEmpty())
        repository.saveRule(rule.copy(transferAccountId = "personal"))
        assertEquals(transfer(seed), db.transferDao().getAllLive().single())
        assertNull(record(deleted).transferId)
        for (row in edited + parent + child) assertEquals(row, db.transactionDao().getById(row.id))
    }

    @Test fun `actualiza campo a campo solo hoy y quitar la cuenta mantiene las transferencias`() = runTest {
        val (seed, structure) = setupStructure()
        val rule = repository.rules(structure.id).first().single()
        val old = transfer(ingest(message(amount = "24", at = 9 * DAY)))
        val edited = transfer(ingest(message(amount = "25"))).copy(description = "Manual", fromAccountId = "principal")
        db.transferDao().upsert(edited)
        val changed = rule.copy(title = "Nuevo", categoryId = "general", transferAccountId = "ahorro")
        repository.saveRule(changed)
        assertEquals("Nuevo", transfer(seed).description)
        assertEquals("ahorro", transfer(seed).fromAccountId)
        assertEquals("general", transfer(seed).categoryId)
        val manual = requireNotNull(db.transferDao().getById(edited.id))
        assertEquals("Manual", manual.description)
        assertEquals("principal", manual.fromAccountId)
        assertEquals("general", manual.categoryId)
        assertEquals(old, db.transferDao().getById(old.id))
        val before = db.transferDao().getAllLive()
        repository.saveRule(changed.copy(transferAccountId = null, title = "Apunte"))
        assertEquals(before, db.transferDao().getAllLive())
        assertEquals("Apunte", transaction(ingest(message(amount = "26"))).description)
    }

    private companion object {
        const val BANK = "app.bank"
        const val OWNER = "Javier Sabater"
        const val DAY = 86_400_000L
    }
}
