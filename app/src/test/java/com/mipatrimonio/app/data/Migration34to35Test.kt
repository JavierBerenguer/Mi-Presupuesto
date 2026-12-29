package com.mipatrimonio.app.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.data.db.AccountEntity
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.db.TransferEntity
import com.mipatrimonio.app.data.db.migrations.MIGRATION_34_35
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class Migration34to35Test {
    @Test fun conservaNotificacionesYDesvinculaAlEliminar() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "migration-34-35-${System.nanoTime()}.db"
        createSyncDatabase(context, name, 34) { old ->
            old.execSQL(
                """INSERT INTO notification_structure
                   (id,packageName,name,template,direction,enabled,createdAt,updatedAt,target)
                   VALUES ('s','pkg','Pago','{}','INGRESO',1,1,1,'APUNTE')""",
            )
            old.execSQL(
                """INSERT INTO notification_rule
                   (id,structureId,variableKey,variableDisplay,enabled,createdAt,updatedAt)
                   VALUES ('r','s','ana','Ana',1,1,1)""",
            )
            old.execSQL(
                """INSERT INTO notification_record
                   (id,packageName,postedAt,text,structureId,ruleId,status,createdAt)
                   VALUES ('n','pkg',1,'Pago','s','r','AUTOMATIZADA',1)""",
            )
        }
        val db = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(MIGRATION_34_35).allowMainThreadQueries().build()
        try {
            val dao = db.notificationDao()
            val rule = requireNotNull(dao.getRule("r"))
            val record = requireNotNull(dao.getRecord("n"))
            assertNull(rule.transferAccountId)
            assertNull(record.transferId)
            assertEquals("r", record.ruleId)
            db.accountDao().insertAllForRestore(listOf("a", "b").map {
                AccountEntity(it, it, "CORRIENTE", "EUR", 0, false, 1, 1)
            })
            db.transferDao().upsert(TransferEntity("t", "a", "b", 100, 100, 1, "Pago", 1, 1, null))
            dao.upsertRule(rule.copy(transferAccountId = "a"))
            dao.upsertRecord(record.copy(transferId = "t"))
            assertEquals("a", dao.getRule("r")?.transferAccountId)
            assertEquals("t", dao.getRecord("n")?.transferId)
            db.transferDao().deleteAllForRestore()
            db.accountDao().deleteById("a")
            assertEquals(rule, dao.getRule("r"))
            assertEquals(record, dao.getRecord("n"))
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }
}
