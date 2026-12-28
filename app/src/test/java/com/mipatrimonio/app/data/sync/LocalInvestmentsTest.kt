package com.mipatrimonio.app.data.sync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.db.SyncCierreEntity
import com.mipatrimonio.app.data.db.SyncPrecioEntity
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.testutil.SettingsStoreRule
import java.math.BigDecimal
import java.time.LocalDate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LocalInvestmentsTest {
    @get:Rule val settings = SettingsStoreRule()
    private lateinit var db: AppDatabase
    private lateinit var sync: SyncRepository
    private val dao get() = db.syncDao()
    private val local get() = sync.localInvestments
    private val day = LocalDate.of(2026, 1, 2)
    private val fund = LocalProduct("Fondo", "fondo", fuente = "yahoo", codigo = "F")

    @Before fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        sync = SyncRepository(db, settings.repository, LedgerRepository(db), { _, _ -> error("Acceso a la nube") },
            clock = { 1767355200000L }, today = { day }, onOutboxEnqueued = { error("Envío inesperado") })
    }

    @After fun close() = db.close()

    @Test fun `el perfil local no se mezcla con una conexion parcial ni con la nube`() = runBlocking {
        assertTrue(sync.canRecordInvestments())
        val id = local.saveProduct(product = fund)
        assertEquals(id, sync.productos.first().single().id)
        assertTrue(sync.portfolioSummary.first() is PortfolioSummaryResult.Success)
        val failure = runCatching { sync.signIn("", "", "", "") }.exceptionOrNull()
        assertTrue(failure is LocalInvestmentsException)
        assertTrue(settings.repository.settings.first().localOnly)
        settings.repository.setSyncEmail("a@example.org")
        assertFalse(sync.canRecordInvestments())
        assertTrue(sync.productos.first().isEmpty())
        assertNull(sync.portfolioSummary.first())
        settings.repository.setSyncProfile("p")
        assertTrue(sync.productos.first().isEmpty())
        assertTrue(runCatching { local.deleteProduct(id) }.exceptionOrNull() is IllegalStateException)
        sync.signOut()
        assertEquals(id, sync.productos.first().single().id)
    }

    @Test fun `operaciones locales sin envios ni versiones y borrado persistente`() = runBlocking {
        val id = local.saveProduct(product = fund)
        val op = sync.crearCompra(id, day, 100, BigDecimal.ONE)
        sync.editarMovimientoInversion(op, day, 200, BigDecimal.TEN, null, null, null)
        assertEquals(200L, sync.movimientos.first().single().importeMinor)
        sync.borrarMovimientoInversion(op)
        assertTrue(sync.movimientos.first().isEmpty())
        assertNotNull(dao.movimiento(op)?.deletedAt)
        val other = sync.crearMovimientoInversion("compra", id, day, 100, BigDecimal.ONE, null, null, null)
        val target = local.saveProduct(product = fund.copy(nombre = "Destino"))
        dao.upsertMovimiento(requireNotNull(dao.movimiento(other)).copy(id = "transfer", tipo = "traspaso", destinoId = target))
        local.deleteProduct(target)
        assertNotNull(dao.movimiento("transfer")?.deletedAt)
        local.deleteProduct(id)
        assertNotNull(dao.movimiento(other)?.deletedAt)
        assertFalse(dao.hasInvestments(LOCAL_PROFILE))
        assertTrue(dao.previousVersions(LOCAL_PROFILE).isEmpty())
        assertTrue(sync.outbox.first().isEmpty())
    }

    @Test fun `cambiar codigo invalida cierres y conserva campos ajenos`() = runBlocking {
        val id = local.saveProduct(product = fund.copy(extra = JSONObject().put("gestora", "G").put("respaldo", "R")))
        dao.upsertPrecios(listOf(SyncPrecioEntity(id, day.toString(), "1", "Fondos", "now")))
        dao.upsertCierres(listOf(SyncCierreEntity(id, day.toString(), "1")))
        local.saveProduct(id, fund.copy(codigo = "F2"))
        assertTrue(dao.allPrecios().isEmpty())
        assertTrue(dao.cierreIds().isEmpty())
        local.saveProduct(id, fund.copy(tipo = "private_equity"))
        val row = requireNotNull(dao.producto(id))
        assertEquals("manual", row.fuente)
        assertNull(row.codigo)
        val extra = JSONObject(requireNotNull(row.extra))
        assertEquals("G", extra.getString("gestora"))
        assertFalse(extra.has("respaldo"))
    }

    @Test fun `un valor diario por producto sin negativos ni fechas futuras`() = runBlocking {
        for (invalid in listOf(fund.copy(nombre = " "), fund.copy(tipo = "deuda"), fund.copy(codigo = ""), fund.copy(moneda = "X"))) {
            assertTrue(runCatching { local.saveProduct(product = invalid) }.exceptionOrNull() is IllegalArgumentException)
        }
        val id = local.saveProduct(product = LocalProduct("Piso", "inmueble"))
        val key = local.saveValuation(null, id, day, 0)
        assertEquals(key, local.saveValuation(null, id, day, 150, 100))
        assertEquals(150L, local.valuations.first().single().valorMinor)
        assertTrue(runCatching { local.saveValuation(null, id, day, -1) }.isFailure)
        assertTrue(runCatching { local.saveValuation(null, id, day.plusDays(1), 0) }.isFailure)
        local.deleteValuation(key)
        assertTrue(local.valuations.first().isEmpty())
        local.saveValuation(null, id, day, 1)
        local.deleteProduct(id)
        assertTrue(local.valuations.first().isEmpty())
    }
}
