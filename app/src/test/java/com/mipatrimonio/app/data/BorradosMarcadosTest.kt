package com.mipatrimonio.app.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.db.TransactionEntity
import com.mipatrimonio.app.data.db.toEntity
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.data.repository.RecurringRepository
import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.AccountType
import com.mipatrimonio.app.domain.model.Budget
import com.mipatrimonio.app.domain.model.BudgetCategoryRule
import com.mipatrimonio.app.domain.model.BudgetPeriod
import com.mipatrimonio.app.domain.model.Category
import com.mipatrimonio.app.domain.model.InvestmentKind
import com.mipatrimonio.app.domain.model.Transaction
import com.mipatrimonio.app.domain.model.TransactionSource
import com.mipatrimonio.app.domain.model.TransactionType
import com.mipatrimonio.app.domain.model.Transfer
import java.time.LocalDate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BorradosMarcadosTest {
    private lateinit var db: AppDatabase
    private lateinit var ledger: LedgerRepository
    private var now = 1_000L

    @Before fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        ledger = LedgerRepository(db) { now }
    }

    @After fun tearDown() = db.close()

    @Test fun `borrar un apunte lo marca con la misma hora y desaparece de las lecturas`() = runTest {
        ledger.saveAccount(account("a"))
        ledger.saveTransaction(tx("t1"))
        now = 5_000
        ledger.deleteTransaction("t1")

        val row = db.transactionDao().getAllIncludingDeleted().single()
        assertEquals(5_000L, row.deletedAt)
        assertEquals(5_000L, row.updatedAt)
        assertNull(db.transactionDao().getById("t1"))
        assertTrue(ledger.transactions.first().isEmpty())
        assertEquals(0, db.transactionDao().countForAccount("a"))
        assertTrue(db.transactionDao().getAllLive().isEmpty())
        assertTrue(ledger.accountDependencies("a").let { !it.hasHistory && it.canDelete })
    }

    @Test fun `borrar el principal de un grupo libera los hijos vivos y marca solo al principal`() = runTest {
        ledger.saveAccount(account("a"))
        listOf("p", "c1", "c2").forEach { ledger.saveTransaction(tx(it)) }
        ledger.groupTransactions("p", listOf("c1", "c2"))
        now = 2_000
        ledger.deleteTransaction("p")

        assertNull(db.transactionDao().getById("p"))
        assertNull(db.transactionDao().getById("c1")?.groupParentId)
        assertNull(db.transactionDao().getById("c2")?.groupParentId)
        assertEquals(listOf("c1", "c2"), ledger.transactions.first().map { it.id }.sorted())
    }

    @Test fun `borrar un hijo no deja huerfanos visibles ni cuenta como hijo`() = runTest {
        ledger.saveAccount(account("a"))
        listOf("p", "c1").forEach { ledger.saveTransaction(tx(it)) }
        ledger.groupTransactions("p", listOf("c1"))
        ledger.deleteTransaction("c1")

        assertEquals(0, db.transactionDao().countChildren("p"))
        assertTrue(db.transactionDao().getChildren("p").isEmpty())
        assertEquals(listOf("p"), ledger.transactions.first().map { it.id })
    }

    @Test fun `borrar una transferencia la marca`() = runTest {
        ledger.saveAccount(account("a")); ledger.saveAccount(account("b"))
        ledger.saveTransfer(Transfer("x", "a", "b", 100, 100, DAY, "", 1, null))
        now = 3_000
        ledger.deleteTransfer("x")

        assertEquals(3_000L, db.transferDao().getAllIncludingDeleted().single().deletedAt)
        assertNull(db.transferDao().getById("x"))
        assertEquals(0, db.transferDao().countForAccount("a"))
        assertTrue(ledger.transfers.first().isEmpty())
    }

    @Test fun `borrar un presupuesto marca tambien sus reglas y desaparece`() = runTest {
        ledger.saveCategory(category("food"))
        ledger.saveBudget(budget(listOf(BudgetCategoryRule("food", true))))
        now = 4_000
        ledger.deleteBudget("b")

        assertEquals(4_000L, db.budgetDao().getAllIncludingDeleted().single().deletedAt)
        val rule = db.budgetDao().getAllRulesIncludingDeleted().single()
        assertEquals(4_000L, rule.deletedAt)
        assertEquals(4_000L, rule.updatedAt)
        assertTrue(db.budgetDao().getAllLive().isEmpty())
        assertTrue(db.budgetDao().getAllRulesLive().isEmpty())
        assertTrue(ledger.budgets.first().isEmpty())
    }

    @Test fun `editar un presupuesto marca las reglas quitadas y reactiva las que vuelven`() = runTest {
        ledger.saveCategory(category("food")); ledger.saveCategory(category("fun"))
        ledger.saveBudget(budget(listOf(BudgetCategoryRule("food", true))))
        now = 2_000
        ledger.saveBudget(budget(listOf(BudgetCategoryRule("fun", false))))
        assertEquals(setOf("fun"), db.budgetDao().getRulesForBudget("b").map { it.categoryId }.toSet())
        assertEquals(2_000L, db.budgetDao().getAllRulesIncludingDeleted().single { it.categoryId == "food" }.deletedAt)

        now = 3_000
        ledger.saveBudget(budget(listOf(BudgetCategoryRule("food", false))))
        val food = db.budgetDao().getAllRulesIncludingDeleted().single { it.categoryId == "food" }
        assertNull(food.deletedAt)
        assertEquals(3_000L, food.updatedAt)
        assertFalse(food.includeSubcategories)
        assertNotNull(db.budgetDao().getAllRulesIncludingDeleted().single { it.categoryId == "fun" }.deletedAt)
        assertEquals(3_000L, db.budgetDao().getAllIncludingDeleted().single().updatedAt)
    }

    @Test fun `borrar una categoria la marca y limpia el tipo de inversion sin bloquear otra viva`() = runTest {
        ledger.saveCategory(category("old"))
        db.categoryDao().upsert(
            Category("inv", "Compra", null, 1, false, investmentKind = InvestmentKind.COMPRA).toEntity(updatedAt = 1),
        )
        db.categoryDao().markDeleted(listOf("inv"), 7_000)
        db.categoryDao().upsert(
            Category("inv2", "Compra 2", null, 1, false, investmentKind = InvestmentKind.COMPRA).toEntity(updatedAt = 8),
        )
        ledger.deleteCategory("old", null)

        val all = db.categoryDao().getAllIncludingDeleted().associateBy { it.id }
        assertNull(all.getValue("inv").investmentKind)
        assertEquals(7_000L, all.getValue("inv").deletedAt)
        assertEquals(now, all.getValue("old").deletedAt)
        assertEquals(now, all.getValue("old").updatedAt)
        assertEquals(listOf("inv2"), db.categoryDao().getAllLive().map { it.id })
        assertEquals(1, db.categoryDao().count())
    }

    @Test fun `ensureInvestmentCategories recrea un tipo cuya categoria esta marcada`() = runTest {
        ledger.ensureInvestmentCategories()
        val purchase = db.categoryDao().getAllLive().single { it.investmentKind == "COMPRA" }
        db.categoryDao().markDeleted(listOf(purchase.id), 9_000)
        now = 10_000
        ledger.ensureInvestmentCategories()

        val live = db.categoryDao().getAllLive().filter { it.investmentKind == "COMPRA" }
        assertEquals(1, live.size)
        assertNull(live.single().deletedAt)
    }

    @Test fun `fusionar categorias mueve las filas vivas y las marcadas`() = runTest {
        ledger.saveAccount(account("a"))
        ledger.saveCategory(category("src")); ledger.saveCategory(category("dst"))
        ledger.saveTransaction(tx("live", "src")); ledger.saveTransaction(tx("gone", "src"))
        ledger.deleteTransaction("gone")
        now = 6_000
        ledger.deleteCategory("src", "dst")

        val rows = db.transactionDao().getAllIncludingDeleted().associateBy { it.id }
        assertEquals("dst", rows.getValue("live").categoryId)
        assertEquals("dst", rows.getValue("gone").categoryId)
        assertEquals(6_000L, rows.getValue("live").updatedAt)
        assertEquals(1_000L, rows.getValue("gone").updatedAt)
        assertNotNull(rows.getValue("gone").deletedAt)
        assertEquals(1, db.transactionDao().countForCategories(listOf("dst")))
    }

    @Test fun `una categoria con solo apuntes marcados se borra sin pedir destino ni fallar`() = runTest {
        ledger.saveAccount(account("a"))
        ledger.saveCategory(category("c"))
        ledger.saveTransaction(tx("t", "c"))
        ledger.deleteTransaction("t")

        assertFalse(ledger.categoryUsage("c").isUsed)
        ledger.deleteCategory("c", null)
        assertNotNull(db.categoryDao().getAllIncludingDeleted().single().deletedAt)
    }

    @Test fun `la fusion mueve las reglas de presupuesto con hora y marca las de origen`() = runTest {
        ledger.saveCategory(category("src")); ledger.saveCategory(category("dst"))
        ledger.saveBudget(budget(listOf(BudgetCategoryRule("src", true))))
        now = 6_000
        ledger.deleteCategory("src", "dst")

        val rules = db.budgetDao().getAllRulesIncludingDeleted().associateBy { it.categoryId }
        assertEquals(6_000L, rules.getValue("src").deletedAt)
        assertNull(rules.getValue("dst").deletedAt)
        assertEquals(6_000L, rules.getValue("dst").updatedAt)
        assertEquals(listOf("dst"), db.budgetDao().getRulesForBudget("b").map { it.categoryId })
    }

    @Test fun `borrar una cuenta con solo filas marcadas no falla por claves foraneas`() = runTest {
        ledger.saveAccount(account("a")); ledger.saveAccount(account("b"))
        ledger.saveTransaction(tx("t"))
        ledger.saveTransfer(Transfer("x", "a", "b", 10, 10, DAY, "", 1, null))
        ledger.deleteTransaction("t"); ledger.deleteTransfer("x")

        assertTrue(ledger.accountDependencies("a").canDelete)
        ledger.deleteAccount("a")
        assertNotNull(db.accountDao().getAllForBackup().single { it.id == "a" }.deletedAt)
        // El borrado físico (cuentas fantasma de la sincronización) purga antes lo marcado.
        db.accountDao().deleteById("a")
        assertTrue(db.transactionDao().getAllIncludingDeleted().isEmpty())
        assertTrue(db.transferDao().getAllIncludingDeleted().isEmpty())
        assertEquals(listOf("b"), db.accountDao().getAllForBackup().map { it.id })
    }

    @Test fun `las ordenes permanentes marcan sus apuntes futuros en vez de borrarlos`() = runTest {
        ledger.saveAccount(account("a"))
        listOf(5L, 20L, 40L).forEach { day ->
            db.transactionDao().upsert(
                TransactionEntity("recurrente:r1:$day", "GASTO", 10, "EUR", day, "a", null, "", "", "", "RECURRENTE", 1, 1),
            )
        }
        db.transactionDao().markRecurringFutureDeleted("recurrente:r1:%", 20, 9_000)

        val rows = db.transactionDao().getAllIncludingDeleted().associateBy { it.epochDay }
        assertNull(rows.getValue(5).deletedAt)
        assertEquals(9_000L, rows.getValue(20).deletedAt)
        assertEquals(9_000L, rows.getValue(40).deletedAt)
        assertEquals(listOf("recurrente:r1:5"), ledger.transactions.first().map { it.id })
        assertEquals(RecurringRepository.generatedId("r1", LocalDate.ofEpochDay(5)), "recurrente:r1:5")
    }

    private fun account(id: String) = Account(id, id, AccountType.CORRIENTE, "EUR", 0, false, 1)
    private fun category(id: String) = Category(id, id, null, 1, false)
    private fun tx(id: String, categoryId: String? = null) = Transaction(
        id, TransactionType.GASTO, 100, "EUR", DAY, "a", categoryId, "", "", "", TransactionSource.MANUAL, 1, 1,
    )
    private fun budget(rules: List<BudgetCategoryRule>) = Budget(
        "b", "Casa", 10_000, "EUR", BudgetPeriod.MENSUAL, DAY, null, 90, rules, false,
    )

    private companion object { val DAY: LocalDate = LocalDate.of(2026, 10, 1) }
}
