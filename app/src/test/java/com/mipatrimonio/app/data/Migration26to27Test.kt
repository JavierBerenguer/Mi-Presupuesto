package com.mipatrimonio.app.data

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.data.db.migrations.MIGRATION_26_27
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Base v26 con las columnas que la migración toca (el esquema completo lo valida Room en la compilación):
 * mismas filas, `deletedAt` nulo, `updatedAt` 0 (categorías y reglas) o `createdAt` (presupuestos).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Migration26to27Test {
    @Test fun `conserva las filas y asigna los valores iniciales`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "migration-26-27-${System.nanoTime()}.db"
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(name).callback(
                object : SupportSQLiteOpenHelper.Callback(26) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL("CREATE TABLE txn (id TEXT NOT NULL PRIMARY KEY, amountMinor INTEGER NOT NULL, updatedAt INTEGER NOT NULL)")
                        db.execSQL("CREATE TABLE transfer (id TEXT NOT NULL PRIMARY KEY, fromAmountMinor INTEGER NOT NULL, updatedAt INTEGER NOT NULL)")
                        db.execSQL("CREATE TABLE category (id TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, investmentKind TEXT)")
                        db.execSQL("CREATE TABLE budget (id TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, createdAt INTEGER NOT NULL)")
                        db.execSQL("CREATE TABLE budget_category (budgetId TEXT NOT NULL, categoryId TEXT NOT NULL, includeSubcategories INTEGER NOT NULL, PRIMARY KEY(budgetId, categoryId))")
                        db.execSQL("INSERT INTO txn VALUES ('t', 1250, 77)")
                        db.execSQL("INSERT INTO transfer VALUES ('x', 900, 88)")
                        db.execSQL("INSERT INTO category VALUES ('c', 'Comida', 'COMPRA')")
                        db.execSQL("INSERT INTO budget VALUES ('b', 'Casa', 555)")
                        db.execSQL("INSERT INTO budget_category VALUES ('b', 'c', 1)")
                    }
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                },
            ).build(),
        )
        val db = helper.writableDatabase
        MIGRATION_26_27.migrate(db)

        db.query("SELECT id, amountMinor, updatedAt, deletedAt FROM txn").use {
            assertTrue(it.moveToFirst())
            assertEquals(listOf("t", "1250", "77"), listOf(it.getString(0), it.getString(1), it.getString(2)))
            assertTrue(it.isNull(3))
        }
        db.query("SELECT id, fromAmountMinor, updatedAt, deletedAt FROM transfer").use {
            assertTrue(it.moveToFirst())
            assertEquals(listOf("x", "900", "88"), listOf(it.getString(0), it.getString(1), it.getString(2)))
            assertTrue(it.isNull(3))
        }
        db.query("SELECT id, name, investmentKind, updatedAt, deletedAt FROM category").use {
            assertTrue(it.moveToFirst())
            assertEquals(listOf("c", "Comida", "COMPRA", "0"), (0..3).map(it::getString))
            assertTrue(it.isNull(4))
        }
        db.query("SELECT id, name, createdAt, updatedAt, deletedAt FROM budget").use {
            assertTrue(it.moveToFirst())
            assertEquals(listOf("b", "Casa", "555", "555"), (0..3).map(it::getString))
            assertTrue(it.isNull(4))
        }
        db.query("SELECT budgetId, categoryId, includeSubcategories, updatedAt, deletedAt FROM budget_category").use {
            assertTrue(it.moveToFirst())
            assertEquals(listOf("b", "c", "1", "0"), (0..3).map(it::getString))
            assertTrue(it.isNull(4))
        }
        helper.close()
        context.deleteDatabase(name)
    }
}
