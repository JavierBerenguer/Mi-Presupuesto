package com.mipatrimonio.app.data

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.data.db.migrations.MIGRATION_24_25
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Migration24to25Test {
    @Test fun `conserva autorizaciones y crea asignaciones con borrado en cascada`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "migration-24-25-${System.nanoTime()}.db"
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(name).callback(
                object : SupportSQLiteOpenHelper.Callback(24) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL("CREATE TABLE account (id TEXT NOT NULL PRIMARY KEY)")
                        db.execSQL("CREATE TABLE notification_authorization (packageName TEXT NOT NULL PRIMARY KEY, authorized INTEGER NOT NULL, accountId TEXT, createdAt INTEGER NOT NULL, autoConfirmMode TEXT NOT NULL DEFAULT 'OFF')")
                        db.execSQL("INSERT INTO account VALUES ('main'), ('joint')")
                        db.execSQL("INSERT INTO notification_authorization VALUES ('app.bank', 1, 'main', 7, 'TODAS')")
                    }
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                },
            ).build(),
        )
        val db = helper.writableDatabase
        db.execSQL("PRAGMA foreign_keys=ON")

        MIGRATION_24_25.migrate(db)

        db.query("SELECT authorized, accountId, createdAt, autoConfirmMode, multiAccount FROM notification_authorization").use {
            assertTrue(it.moveToFirst())
            assertEquals(1, it.getInt(0))
            assertEquals("main", it.getString(1))
            assertEquals(7, it.getLong(2))
            assertEquals("TODAS", it.getString(3))
            assertEquals(0, it.getInt(4))
        }
        db.execSQL("INSERT INTO notification_account_mapping VALUES ('m', 'app.bank', 'Javier & Juan', 'javier & juan', 'joint', 8)")
        db.execSQL("DELETE FROM notification_authorization WHERE packageName='app.bank'")
        db.query("SELECT COUNT(*) FROM notification_account_mapping").use {
            assertTrue(it.moveToFirst())
            assertEquals(0, it.getInt(0))
        }
        helper.close()
        context.deleteDatabase(name)
    }
}
