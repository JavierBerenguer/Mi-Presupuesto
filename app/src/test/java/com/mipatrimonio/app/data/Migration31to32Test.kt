package com.mipatrimonio.app.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.db.SyncIntentoEntity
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
class Migration31to32Test {
    @Test fun conservaFilasYReiniciaSoloDosCursores() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "migration-31-32-${System.nanoTime()}.db"
        createSyncDatabase(context, name, 31) { old ->
            for (table in listOf("sync_movimiento", "sync_movimiento_base", "sync_movimiento_anterior")) {
                old.execSQL("INSERT INTO $table (id,perfilId,productoId,fecha,tipo,unidades,importeMinor,origen,updatedAt) " +
                    "VALUES ('m','p','f',1,'venta','2',135,'movil','a')")
            }
            old.execSQL("INSERT INTO sync_valoracion (id,perfilId,productoId,fecha) VALUES ('v','p','f','2025-01-01')")
            old.execSQL("INSERT INTO sync_ajustes VALUES ('local','{}','a')")
            old.execSQL("INSERT INTO sync_historico VALUES ('intento','2025-01-01 1'), ('p:f','2024-01-01')")
            for (key in listOf("movimientos", "valoraciones", "productos")) {
                old.execSQL("INSERT INTO sync_cursor VALUES ('$key','a')")
            }
        }
        val db = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(MIGRATION_31_32, MIGRATION_32_33, MIGRATION_33_34, MIGRATION_34_35).allowMainThreadQueries().build()
        try {
            val dao = db.syncDao()
            val movement = checkNotNull(dao.movimiento("m"))
            assertNull(movement.total)
            assertNull(movement.extra)
            assertEquals(135L, movement.importeMinor)
            assertEquals(movement, dao.baseMovimientos("p").single())
            assertEquals(movement, dao.previousVersions("p").single())
            assertEquals("v", dao.observeValoraciones("p").first().single().id)
            assertNull(dao.cursor("movimientos"))
            assertNull(dao.cursor("valoraciones"))
            assertEquals("a", dao.cursor("productos")?.ultimoUpdatedAt)
            assertEquals(listOf("p:f"), dao.historico().map { it.clave })
            dao.upsertIntento(SyncIntentoEntity("p", "hoy"))
            assertEquals("hoy", dao.intento("p"))
            db.clearPriceCache()
            assertNull(dao.intento("p"))
            assertEquals("{}", dao.observeAjustes("local").first()?.datosJson)
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }
}
