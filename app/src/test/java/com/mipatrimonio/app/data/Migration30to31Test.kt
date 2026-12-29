package com.mipatrimonio.app.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.db.SyncHistoricoEntity
import com.mipatrimonio.app.data.db.SyncSerieEntity
import com.mipatrimonio.app.data.db.migrations.MIGRATION_30_31
import com.mipatrimonio.app.data.db.migrations.MIGRATION_31_32
import com.mipatrimonio.app.data.db.migrations.MIGRATION_32_33
import com.mipatrimonio.app.data.db.migrations.MIGRATION_33_34
import com.mipatrimonio.app.data.db.migrations.MIGRATION_34_35
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class Migration30to31Test {
    @Test fun conservaProductoYVaciaSoloLaCache() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "migration-30-31-${System.nanoTime()}.db"
        createSyncDatabase(context, name, 30) {
            it.execSQL("INSERT INTO sync_producto(id,perfilId,nombre,tipo,moneda,updatedAt) VALUES ('f','local','Fondo','fondo','EUR','a')")
        }
        val db = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(MIGRATION_30_31, MIGRATION_31_32, MIGRATION_32_33, MIGRATION_33_34, MIGRATION_34_35).allowMainThreadQueries().build()
        try {
            val dao = db.syncDao()
            assertNull(dao.observeAjustes("local").first())
            dao.upsertHistorico(listOf(SyncHistoricoEntity("p:f", "2024-01-01")))
            dao.upsertSeries(listOf(SyncSerieEntity("IWDA.AS", "2024-01-01", "123.45")))
            db.clearPriceCache()
            assertTrue(dao.historico().isEmpty())
            assertTrue(dao.observeSeries().first().isEmpty())
            assertEquals("Fondo", dao.producto("f")?.nombre)
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }
}
