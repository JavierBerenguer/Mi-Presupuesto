package com.mipatrimonio.app.data

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.db.migrations.MIGRATION_27_28
import com.mipatrimonio.app.data.db.migrations.MIGRATION_28_29
import com.mipatrimonio.app.data.db.migrations.MIGRATION_29_30
import com.mipatrimonio.app.data.db.migrations.MIGRATION_30_31
import com.mipatrimonio.app.data.db.migrations.MIGRATION_31_32
import com.mipatrimonio.app.data.db.migrations.MIGRATION_32_33
import com.mipatrimonio.app.data.db.migrations.MIGRATION_33_34
import com.mipatrimonio.app.data.db.migrations.MIGRATION_34_35
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Migration27to28Test {
    @Test fun `Room valida base 27 migrada y conserva resumen y apunte`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "migration-27-28-${System.nanoTime()}.db"
        createSyncDatabase(context, name, 27) { db ->
            db.execSQL("INSERT INTO sync_resumen VALUES ('p', '{}', 'fecha', 'hora')")
            db.execSQL("INSERT INTO account (id,name,type,currency,initialBalanceMinor,archived,createdAt,updatedAt) VALUES ('a','Cuenta','corriente','EUR',0,0,1,1)")
            db.execSQL("INSERT INTO txn (id,type,amountMinor,currency,epochDay,accountId,description,merchant,notes,source,createdAt,updatedAt) VALUES ('t','gasto',123,'EUR',1,'a','Compra','','','manual',1,1)")
        }
        val migrated = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(MIGRATION_27_28, MIGRATION_28_29, MIGRATION_29_30, MIGRATION_30_31, MIGRATION_31_32, MIGRATION_32_33, MIGRATION_33_34, MIGRATION_34_35).allowMainThreadQueries().build()
        try {
            val database = migrated.openHelper.writableDatabase
            database.query("SELECT datosJson FROM sync_resumen WHERE perfilId = 'p'").use {
                assertTrue(it.moveToFirst())
                assertEquals("{}", it.getString(0))
            }
            database.query("SELECT amountMinor FROM txn WHERE id = 't'").use {
                assertTrue(it.moveToFirst())
                assertEquals(123L, it.getLong(0))
            }
            val columns = database.query("PRAGMA table_info(sync_precio)").use {
                val names = mutableListOf<String>()
                while (it.moveToNext()) names += it.getString(1)
                names
            }
            assertEquals(listOf("productoId", "fecha", "precioEur", "clase", "descargadoAt"), columns)
            val fresh = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
            try {
                fresh.openHelper.writableDatabase.query("PRAGMA table_info(sync_precio)").use {
                    val names = mutableListOf<String>()
                    while (it.moveToNext()) names += it.getString(1)
                    assertEquals(columns, names)
                }
            } finally { fresh.close() }
        } finally {
            migrated.close()
            context.deleteDatabase(name)
        }
    }
}

internal fun createSyncDatabase(context: Context, name: String, version: Int, seed: (SupportSQLiteDatabase) -> Unit) {
    val schemaFile = listOf(
        File("schemas/com.mipatrimonio.app.data.db.AppDatabase/$version.json"),
        File("app/schemas/com.mipatrimonio.app.data.db.AppDatabase/$version.json"),
    ).first { it.isFile }
    val schema = JSONObject(schemaFile.readText()).getJSONObject("database")
    val helper = FrameworkSQLiteOpenHelperFactory().create(
        SupportSQLiteOpenHelper.Configuration.builder(context).name(name).callback(
            object : SupportSQLiteOpenHelper.Callback(version) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    val entities = schema.getJSONArray("entities")
                    for (index in 0 until entities.length()) {
                        val entity = entities.getJSONObject(index)
                        db.execSQL(entity.getString("createSql").replace("${'$'}{TABLE_NAME}", entity.getString("tableName")))
                        val indices = entity.optJSONArray("indices") ?: continue
                        for (i in 0 until indices.length()) {
                            val index = indices.getJSONObject(i)
                            db.execSQL(index.getString("createSql").replace("${'$'}{INDEX_NAME}", index.getString("name"))
                                .replace("${'$'}{TABLE_NAME}", entity.getString("tableName")))
                        }
                    }
                    val setup = schema.getJSONArray("setupQueries")
                    for (index in 0 until setup.length()) db.execSQL(setup.getString(index))
                    seed(db)
                }
                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            },
        ).build(),
    )
    try { helper.writableDatabase } finally { helper.close() }
}
