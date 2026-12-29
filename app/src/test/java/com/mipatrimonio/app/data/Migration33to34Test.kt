package com.mipatrimonio.app.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.db.SyncCursorEntity
import com.mipatrimonio.app.data.db.migrations.MIGRATION_33_34
import com.mipatrimonio.app.data.db.migrations.MIGRATION_34_35
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class Migration33to34Test {
    @Test fun conservaLaOrdenYPermitePurgarlaTrasElEnvio() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "migration-33-34-${System.nanoTime()}.db"
        createSyncDatabase(context, name, 33) { old ->
            old.execSQL(
                """INSERT INTO account (id,name,type,currency,initialBalanceMinor,archived,createdAt,updatedAt)
                    VALUES ('a','Cuenta','CORRIENTE','EUR',0,0,1,1)""",
            )
            old.execSQL(
                """INSERT INTO recurring_rule
                    (id,kind,amountMinor,currency,accountId,description,merchant,startEpochDay,
                    periodQuantity,periodUnit,reminder,lastGeneratedEpochDay,createdAt,updatedAt)
                    VALUES ('r','GASTO',123,'EUR','a','','',1,1,'MES','NO',32,1,2)""",
            )
        }
        val db = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(MIGRATION_33_34, MIGRATION_34_35).allowMainThreadQueries().build()
        try {
            val dao = db.recurringRuleDao()
            val rule = dao.getActive().single()
            assertNull(rule.deletedAt)
            assertEquals(32L, rule.lastGeneratedEpochDay)
            dao.setLastGenerated("r", 63)
            assertEquals(rule.copy(lastGeneratedEpochDay = 63), dao.getById("r"))
            dao.upsert(rule.copy(deletedAt = 3, updatedAt = 3))
            assertNull(dao.getById("r"))
            assertEquals(0, dao.countForAccount("a"))
            assertEquals(1, db.syncDao().countUnsentRowsOfAccountIncludingDeleted("a"))
            db.syncDao().upsertCursor(SyncCursorEntity("env:ordenes_permanentes:r", "huella"))
            assertEquals(0, db.syncDao().countUnsentRowsOfAccountIncludingDeleted("a"))
            db.accountDao().deleteById("a")
            assertNull(dao.getByIdIncludingDeleted("r"))
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }
}
