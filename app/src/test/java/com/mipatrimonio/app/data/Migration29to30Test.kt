package com.mipatrimonio.app.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.db.migrations.MIGRATION_29_30
import com.mipatrimonio.app.data.db.migrations.MIGRATION_30_31
import com.mipatrimonio.app.data.db.migrations.MIGRATION_31_32
import com.mipatrimonio.app.data.db.migrations.MIGRATION_32_33
import com.mipatrimonio.app.data.db.migrations.MIGRATION_33_34
import com.mipatrimonio.app.data.db.migrations.MIGRATION_34_35
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Migration29to30Test {
    @Test fun `conserva los datos de la nube sin inventar precios ni importes`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "migration-29-30-${System.nanoTime()}.db"
        createSyncDatabase(context, name, 29) { db ->
            db.execSQL("INSERT INTO sync_producto(id,perfilId,nombre,tipo,moneda,updatedAt) VALUES ('f','p','Fondo','fondo','EUR','a')")
            db.execSQL("INSERT INTO sync_valoracion(id,perfilId,productoId,fecha) VALUES ('v','p','f','2026-01-02')")
        }
        val migrated = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(MIGRATION_29_30, MIGRATION_30_31, MIGRATION_31_32, MIGRATION_32_33, MIGRATION_33_34, MIGRATION_34_35).allowMainThreadQueries().build()
        try {
            val dao = migrated.syncDao()
            val product = requireNotNull(dao.producto("f"))
            assertEquals("Fondo", product.nombre)
            assertNull(product.codigo)
            assertNull(product.extra)
            val row = dao.valoracionesForBackup("p").single()
            assertEquals("2026-01-02", row.fecha)
            assertNull(row.valorMinor)
            assertNull(row.aportadoMinor)
        } finally {
            migrated.close()
            context.deleteDatabase(name)
        }
    }
}
