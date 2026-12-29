package com.mipatrimonio.app.data.backup

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.data.db.AccountEntity
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.db.BudgetCategoryEntity
import com.mipatrimonio.app.data.db.BudgetEntity
import com.mipatrimonio.app.data.db.CategoryEntity
import com.mipatrimonio.app.data.db.RecurringRuleEntity
import com.mipatrimonio.app.data.db.TransactionEntity
import com.mipatrimonio.app.data.db.TransferEntity
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.testutil.SettingsStoreRule
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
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
class BackupBorradosTest {
    @get:Rule val settingsRule = SettingsStoreRule()
    private lateinit var db: AppDatabase

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
    }

    @After fun tearDown() = db.close()

    @Test fun ordenMarcadaEnCopiaNuevaYOrdenVivaEnCopiaAntigua() = runTest {
        db.accountDao().upsert(AccountEntity("a", "Cuenta", "CORRIENTE", "EUR", 0, false, 1, 1))
        db.categoryDao().upsertAll(listOf(CategoryEntity("c", "Casa", "GASTO", null, 1, false, 0, deletedAt = 3)))
        val order = RecurringRuleEntity(
            "r", "GASTO", 123, "EUR", "a", null, "c", "", "", 1, 1, "MES",
            null, "NO", null, 32, false, 1, 2, deletedAt = 2,
        )
        val dao = db.recurringRuleDao()
        dao.upsert(order)
        assertEquals(0, dao.countForCategories(listOf("c")))
        dao.moveCategories(listOf("c"), null, 4)
        val repository = BackupRepository(db, settingsRule.repository, "test")
        val data = repository.export()
        assertEquals(1, data.counts()["recurring_rule"])
        assertEquals(0, data.visibleCounts()["recurring_rule"])
        val json = BackupJson()
        val bytes = json.encode(data)
        dao.deleteAllForRestore()
        repository.restore(json.decode(bytes))
        assertEquals(order, dao.getAllForBackup().single())
        assertNull(dao.getById("r"))

        assertEquals(34, JSONObject(bytes.toString(Charsets.UTF_8)).getInt("dbVersion"))
        val live = data.copy(recurringRules = listOf(order.copy(deletedAt = null)))
        val old = JSONObject(json.encode(live).toString(Charsets.UTF_8))
        assertEquals(27, old.getInt("dbVersion"))
        val tables = old.getJSONObject("tables")
        tables.getJSONArray("recurring_rule").getJSONObject(0).remove("deletedAt")
        tables.getJSONArray("category").getJSONObject(0).remove("deletedAt")
        repository.restore(json.decode(old.toString().toByteArray()))
        assertEquals(order.copy(deletedAt = null), dao.getActive().single())
    }

    @Test fun `una copia exportada y restaurada conserva el orden guardado`() = runTest {
        db.categoryDao().upsertAll(listOf(
            CategoryEntity("a", "Comida", "GASTO", null, 1, false, 0),
            CategoryEntity("b", "Ocio", "GASTO", null, 1, false, 0),
        ))
        val ledger = LedgerRepository(db) { 55L }
        val repository = BackupRepository(db, settingsRule.repository, "test", clock = { 60L })
        val json = BackupJson()

        ledger.saveCategoryOrder(null, listOf("b", "a"))
        val saved = json.encode(repository.export())
        ledger.saveCategoryOrder(null, listOf("a", "b"))
        repository.restore(json.decode(saved))

        assertEquals(mapOf("a" to 2, "b" to 1), db.categoryDao().getAllLive().associate { it.id to it.sortOrder })
    }

    @Test fun `ida y vuelta conserva las marcas y las horas de edicion`() = runBlocking {
        db.accountDao().insertAllForRestore(
            listOf(
                AccountEntity("a", "Cuenta", "CORRIENTE", "EUR", 0, false, 1, 1),
                AccountEntity("b", "Otra", "CORRIENTE", "EUR", 0, false, 1, 1),
            ),
        )
        db.categoryDao().insertAllForRestore(
            listOf(
                CategoryEntity("c", "Comida", "GASTO", null, 1, false, 0, deletedAt = 700, updatedAt = 700),
                CategoryEntity("d", "Ocio", "GASTO", null, 1, false, 0, updatedAt = 55),
            ),
        )
        db.transactionDao().insertAllForRestore(
            listOf(TransactionEntity("t", "GASTO", 10, "EUR", 1, "a", "c", "", "", "", "MANUAL", 1, 800, null, 800)),
        )
        db.transferDao().insertAllForRestore(
            listOf(TransferEntity("x", "a", "b", 5, 5, 1, "", 1, 900, null, 900)),
        )
        db.budgetDao().insertAllForRestore(
            listOf(BudgetEntity("g", null, "MENSUAL", 100, "EUR", false, 1, "Casa", 0, null, 90, 1000, 1000)),
        )
        db.budgetDao().insertAllRulesForRestore(listOf(BudgetCategoryEntity("g", "c", true, 1000, 1000)))
        val repository = BackupRepository(db, settingsRule.repository, "test")

        val bytes = BackupJson().encode(repository.export())
        assertEquals(27, JSONObject(bytes.toString(Charsets.UTF_8)).getInt("dbVersion"))
        repository.restore(BackupJson().decode(bytes))

        assertEquals(700L, db.categoryDao().getAllIncludingDeleted().single { it.id == "c" }.deletedAt)
        assertEquals(55L, db.categoryDao().getAllIncludingDeleted().single { it.id == "d" }.updatedAt)
        assertEquals(800L, db.transactionDao().getAllIncludingDeleted().single().deletedAt)
        assertEquals(900L, db.transferDao().getAllIncludingDeleted().single().deletedAt)
        assertEquals(1000L, db.budgetDao().getAllIncludingDeleted().single().deletedAt)
        db.budgetDao().getAllRulesIncludingDeleted().single().let {
            assertEquals(1000L, it.deletedAt)
            assertEquals(1000L, it.updatedAt)
        }
        assertEquals(emptyList<TransactionEntity>(), db.transactionDao().getAllLive())
    }

    @Test fun `copia anterior sin campos nuevos restaura sin marcas y con las horas iniciales`() = runBlocking {
        val json = """{
          "format":"mipatrimonio-backup","formatVersion":1,"dbVersion":26,"createdAt":1,"appVersion":"old",
          "counts":{"account":1,"category":1,"txn":1,"transfer":0,"budget":1,"budget_category":1},
          "settings":{},
          "tables":{
            "account":[{"id":"a","name":"Cuenta","type":"CORRIENTE","currency":"EUR","initialBalanceMinor":0,"archived":false,"createdAt":1,"updatedAt":1}],
            "category":[{"id":"c","name":"Comida","kind":"GASTO","parentId":null,"colorArgb":1,"archived":false,"sortOrder":0,"icon":null,"investmentKind":null}],
            "txn":[{"id":"t","type":"GASTO","amountMinor":10,"currency":"EUR","epochDay":1,"accountId":"a","categoryId":"c","description":"","merchant":"","notes":"","source":"MANUAL","createdAt":1,"updatedAt":2,"groupParentId":null}],
            "transfer":[],
            "budget":[{"id":"g","categoryId":null,"period":"MENSUAL","limitMinor":100,"currency":"EUR","archived":false,"createdAt":321,"name":"Casa","startEpochDay":0,"endEpochDay":null,"alertThresholdPct":90}],
            "budget_category":[{"budgetId":"g","categoryId":"c","includeSubcategories":true}]
          }
        }"""
        BackupRepository(db, settingsRule.repository, "test").restore(BackupJson().decode(json.toByteArray()))

        db.categoryDao().getAllIncludingDeleted().single().let { assertNull(it.deletedAt); assertEquals(0L, it.updatedAt) }
        db.transactionDao().getAllIncludingDeleted().single().let { assertNull(it.deletedAt); assertEquals(2L, it.updatedAt) }
        db.budgetDao().getAllIncludingDeleted().single().let { assertNull(it.deletedAt); assertEquals(321L, it.updatedAt) }
        db.budgetDao().getAllRulesIncludingDeleted().single().let { assertNull(it.deletedAt); assertEquals(0L, it.updatedAt) }
    }

    @Test fun `el archivo cuenta todas las filas y la pantalla solo las vivas`() = runBlocking {
        db.accountDao().insertAllForRestore(listOf(AccountEntity("a", "Cuenta", "CORRIENTE", "EUR", 0, false, 1, 1)))
        db.categoryDao().insertAllForRestore(
            listOf(
                CategoryEntity("c", "Comida", "GASTO", null, 1, false, 0, deletedAt = 5, updatedAt = 5),
                CategoryEntity("d", "Ocio", "GASTO", null, 1, false, 0, updatedAt = 1),
            ),
        )
        db.transactionDao().insertAllForRestore(
            listOf(
                TransactionEntity("t1", "GASTO", 10, "EUR", 1, "a", "d", "", "", "", "MANUAL", 1, 1),
                TransactionEntity("t2", "GASTO", 10, "EUR", 1, "a", "d", "", "", "", "MANUAL", 1, 8, null, 8),
            ),
        )
        val repository = BackupRepository(db, settingsRule.repository, "test")
        val data = repository.export()

        assertEquals(2, data.counts()["category"])
        assertEquals(2, data.counts()["txn"])
        assertEquals(1, data.visibleCounts()["category"])
        assertEquals(1, data.visibleCounts()["txn"])
        assertEquals(1, data.visibleCounts()["account"])

        val bytes = BackupJson().encode(data)
        assertEquals(2, JSONObject(bytes.toString(Charsets.UTF_8)).getJSONObject("counts").getInt("txn"))
        val decoded = BackupJson().decode(bytes)
        assertEquals(data.counts(), decoded.counts())
        repository.restore(decoded)
        assertEquals(2, db.transactionDao().getAllIncludingDeleted().size)
        assertEquals(1, db.transactionDao().getAllLive().size)
    }
}
