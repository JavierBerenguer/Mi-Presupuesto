package com.mipatrimonio.app.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.db.SyncCierreEntity
import com.mipatrimonio.app.data.db.SyncOutboxEntity
import com.mipatrimonio.app.data.db.SyncResumenEntity
import com.mipatrimonio.app.data.db.migrations.MIGRATION_28_29
import com.mipatrimonio.app.data.db.migrations.MIGRATION_29_30
import com.mipatrimonio.app.data.db.migrations.MIGRATION_30_31
import com.mipatrimonio.app.data.db.migrations.MIGRATION_31_32
import com.mipatrimonio.app.data.db.migrations.MIGRATION_32_33
import com.mipatrimonio.app.data.db.migrations.MIGRATION_33_34
import com.mipatrimonio.app.data.db.migrations.MIGRATION_34_35
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Migration28to29Test {
    @Test fun `Room valida 28 con datos y vuelve a bajar productos y operaciones`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "migration-28-29-${System.nanoTime()}.db"
        createSyncDatabase(context, name, 28) { db ->
            db.execSQL("INSERT INTO sync_cursor VALUES ('productos','a'), ('movimientos','b'), ('perfiles','c')")
            db.execSQL("INSERT INTO sync_producto(id,perfilId,nombre,tipo,moneda,updatedAt) VALUES ('f','p','Fondo','fondo','EUR','a')")
            db.execSQL("INSERT INTO sync_resumen VALUES ('p', '{}', '2026-12-01T10:00:00Z', 'a')")
            db.execSQL("""
                INSERT INTO sync_movimiento(id,perfilId,productoId,fecha,tipo,unidades,importeMinor,origen,updatedAt)
                VALUES ('m','p','f',1,'compra','2',100,'movil','2026-12-01T11:00:00+01:00')
            """)
        }
        val migrated = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(MIGRATION_28_29, MIGRATION_29_30, MIGRATION_30_31, MIGRATION_31_32, MIGRATION_32_33, MIGRATION_33_34, MIGRATION_34_35).allowMainThreadQueries().build()
        try {
            val dao = migrated.syncDao()
            assertNull(dao.cursor("productos"))
            assertNull(dao.cursor("movimientos"))
            assertEquals("c", dao.cursor("perfiles")?.ultimoUpdatedAt)
            val product = requireNotNull(dao.producto("f"))
            assertEquals("Fondo", product.nombre)
            assertNull(product.clase)
            assertNull(product.entidad)
            val close = SyncCierreEntity("f", "2026-12-01", "1.25")
            dao.upsertCierres(listOf(close))
            assertEquals(close, dao.observeCierres().first().single())
            assertNull(dao.observeBase("p").first())
            dao.ensureBase("p")
            val original = requireNotNull(dao.movimiento("m"))
            assertEquals(listOf(original), dao.observeBase("p").first()?.movimientos)
            val edited = original.copy(importeMinor = 200, updatedAt = "2026-12-01T10:01:00Z")
            val later = original.copy(id = "n", updatedAt = "2026-12-01T09:00:00-02:00")
            dao.replaceMovimiento(edited)
            dao.upsertMovimiento(later)
            dao.upsertOutbox(SyncOutboxEntity(tabla = "movimientos", filaId = "m", json = "{}", creadoAt = 1))
            suspend fun publish(time: String) {
                dao.upsertResumen(SyncResumenEntity("p", "{}", time, time))
                dao.ensureBase("p")
            }
            publish("2026-12-01T10:30:00Z")
            assertEquals(listOf(original), dao.observeBase("p").first()?.movimientos)
            dao.movementSent(dao.observeOutbox().first().single().id, "m", "2026-12-01T10:45:00Z")
            val sent = edited.copy(updatedAt = "2026-12-01T10:45:00Z", creadoAt = "2026-12-01T10:45:00Z")
            publish("2026-12-01T11:30:00+01:00")
            assertEquals(listOf(original), dao.observeBase("p").first()?.movimientos)
            publish("2026-12-01T11:01:00Z")
            assertEquals(setOf(sent, later), dao.observeBase("p").first()?.movimientos?.toSet())
            dao.upsertMovimiento(sent.copy(deletedAt = "b", updatedAt = "2026-12-01T12:00:00Z"))
            dao.upsertMovimiento(later.copy(deletedAt = "a", updatedAt = "2026-12-01T11:03:00Z"))
            publish("2026-12-01T11:30:00Z")
            assertEquals(listOf(sent), dao.observeBase("p").first()?.movimientos)
            publish("2026-12-01T12:30:00Z")
            val empty = requireNotNull(dao.observeBase("p").first())
            assertEquals("2026-12-01T12:30:00Z", empty.generadoAt)
            assertTrue(empty.movimientos.isEmpty())
            dao.upsertResumen(SyncResumenEntity("q", "{}", empty.generadoAt, empty.generadoAt))
            dao.ensureBase("q")
            dao.deleteBasesOf(listOf("p"))
            dao.clearSyncCursors()
            assertNull(dao.observeBase("p").first())
            assertEquals(empty.generadoAt, dao.observeBase("q").first()?.generadoAt)
            assertNull(dao.cursor("movimientos"))
            dao.clearBases()
            assertNull(dao.observeBase("q").first())
        } finally {
            migrated.close()
            context.deleteDatabase(name)
        }
    }
}
