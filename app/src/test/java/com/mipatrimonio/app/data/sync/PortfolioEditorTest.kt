package com.mipatrimonio.app.data.sync

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.db.SyncCierreEntity
import com.mipatrimonio.app.data.db.SyncPrecioEntity
import com.mipatrimonio.app.data.db.SyncValoracionEntity
import com.mipatrimonio.app.data.prices.ProductCandidate
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.testutil.SettingsStoreRule
import java.math.BigDecimal
import java.time.LocalDate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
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
class PortfolioEditorTest {
    @get:Rule val settings = SettingsStoreRule()
    private lateinit var db: AppDatabase
    private lateinit var sync: SyncRepository
    private val dao get() = db.syncDao()
    private val local get() = sync.portfolioEditor
    private val day = LocalDate.of(2026, 1, 2)
    private val fund = LocalProduct("Fondo", "fondo", fuente = "yahoo", codigo = "F")

    @Before fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        sync = SyncRepository(db, settings.repository, LedgerRepository(db), { _, _ -> error("Acceso a la nube") },
            clock = { 1767355200000L }, today = { day }, onOutboxEnqueued = { error("Envío inesperado") })
    }

    @After fun close() = db.close()

    @Test fun cuentasSinProductosConSaldoCompartidoRedondeoYDivisa() = runBlocking {
        val shared = com.mipatrimonio.app.domain.model.Account("a", "Banco",
            com.mipatrimonio.app.domain.model.AccountType.CORRIENTE, "EUR", 10001, false, 0, shareBasisPoints = 5000)
        val manual = shared.copy(id = "b", useInApp = false, currency = "USD", shareBasisPoints = 10000)
        val accounts = engineAccounts(listOf(shared, manual, shared.copy(id = "c", archived = true)),
            emptyList(), emptyList(), listOf(com.mipatrimonio.app.domain.model.AccountBalanceRecord(
                "v", "b", day.minusDays(1), 1234, 0)), emptyList(), mapOf("a" to 100L), day)
        assertEquals(2, accounts.products.size)
        assertEquals(listOf(49.51, 12.34), accounts.points.map { it.valor })
        val input = EngineInput(PortfolioMarket(emptyList(), emptyList(), emptyList()), emptyList(),
            emptyList(), listOf(com.mipatrimonio.app.data.db.SyncSerieEntity("USDEUR=X", day.minusDays(1).toString(), "0.9")), null)
        val result = input.summary(day, java.time.Instant.EPOCH, accounts) { _, _ -> error("Sin compras") }
        val summary = (result as PortfolioSummaryResult.Success).summary
        assertTrue(summary.products.isEmpty())
        assertNotNull(summary.detail?.fund)
        assertFalse(summary.detail?.milestones.isNullOrEmpty())
    }

    @Test fun `el perfil local no se mezcla con una conexion parcial ni con la nube`() = runBlocking {
        assertTrue(sync.canRecordInvestments())
        val id = local.saveProduct(product = fund)
        assertEquals(id, sync.productos.first().single().id)
        assertTrue(sync.currentPortfolio.first() is PortfolioSummaryResult.Success)
        assertTrue(settings.repository.settings.first().localOnly)
        settings.repository.setSyncEmail("a@example.org")
        assertFalse(sync.canRecordInvestments())
        assertTrue(sync.productos.first().isEmpty())
        assertNull(sync.currentPortfolio.first())
        settings.repository.setSyncProfile("p")
        assertTrue(sync.productos.first().isEmpty())
        assertTrue(runCatching { local.deleteProduct(id) }.exceptionOrNull() is IllegalStateException)
        sync.signOut()
        assertEquals(id, sync.productos.first().single().id)
    }

    @Test fun `operaciones locales sin envios ni versiones y borrado persistente`() = runBlocking {
        val id = local.saveProduct(product = fund)
        val op = withTimeout(5_000) {
            settings.repository.investmentModeLock.withLock {
                db.withTransaction { sync.crearCompra(id, day, 100, BigDecimal.ONE) }
            }
        }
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

    @Test fun `sin productos vivos Inicio conserva la bienvenida y un dato invalido emite error`() = runBlocking {
        assertNull(sync.currentPortfolio.first())
        val id = local.saveProduct(product = fund)
        dao.upsertValoracion(SyncValoracionEntity("v", LOCAL_PROFILE, id, "fecha", 100, null))
        assertTrue(sync.currentPortfolio.first() is PortfolioSummaryResult.Error)
        local.deleteProduct(id)
        assertNull(sync.currentPortfolio.first())
        assertEquals(0, dao.productCount())
    }

    @Test fun `el catalogo local no adelanta las ordenes pendientes de la nube`() = runBlocking {
        val id = local.saveProduct(product = fund)
        assertEquals(0, dao.productCount())
        dao.upsertProducto(requireNotNull(dao.producto(id)).copy(id = "otro", perfilId = "p"))
        assertEquals(1, dao.productCount())
        assertEquals(LOCAL_PROFILE, settings.repository.settings.first().investmentProfile)
        settings.repository.setSyncEmail("a@example.org")
        assertNull(settings.repository.settings.first().investmentProfile)
        settings.repository.setSyncProfile("p")
        assertEquals("otro", sync.productos.first().single().id)
    }

    @Test fun `sin sesion no sincroniza y al entrar limpia las marcas antes de descargar sin bloqueo`() = runBlocking {
        val url = "https://example.supabase.co"
        val key = "sb_publishable_test"
        settings.repository.setSyncConfiguration(url, key)
        val store = object : SessionStore {
            override suspend fun readRefreshToken(): String? = null
            override suspend fun writeRefreshToken(token: String) = Unit
            override suspend fun clear() = Unit
        }
        val id = local.saveProduct(product = fund)
        val movement = sync.crearCompra(id, day, 100, BigDecimal.ONE)
        local.deleteProduct(id)
        var requests = 0
        val client = SyncAuthClient(SyncTransport { request ->
            requests++
            if (request.pathAndQuery.startsWith("/auth/v1/token")) {
                SyncHttpResponse(200, """{"access_token":"a","refresh_token":"r","expires_in":3600}""")
            } else {
                assertFalse(settings.repository.investmentModeLock.isLocked)
                assertNull(dao.producto(id))
                assertNull(dao.movimiento(movement))
                SyncHttpResponse(200, "[]")
            }
        }, store)
        val repository = SyncRepository(db, settings.repository, LedgerRepository(db), { _, _ -> client })
        repository.synchronize()
        assertEquals(0, requests)
        assertNotNull(dao.movimiento(movement))
        repository.signIn(url, key, "a@example.org", "test")
        assertTrue(requests > 1)
    }

    @Test fun `cambiar codigo invalida cierres y conserva campos ajenos`() = runBlocking {
        val candidate = ProductCandidate("yahoo", "F", "Fondo", "fondo", "ISIN", "V", null, "EUR", BigDecimal.ONE, day)
        val typed = candidate.toLocalProduct().copy(
            corto = "Fondo", gestora = "G", respaldo = "R", respaldoMoneda = "USD", clase = "Fondos",
            entidad = "Banco", riesgo = 3, comision = "0.1",
        )
        assertEquals(fund.copy(identificador = "ISIN", vivo = "V"), candidate.toLocalProduct())
        val id = local.saveProduct(product = typed)
        val original = requireNotNull(dao.producto(id))
        assertEquals(typed.copy(slot = 1), original.toLocalProduct())
        dao.upsertProducto(original.copy(extra = JSONObject(requireNotNull(original.extra)).put("otra", 42).toString()))
        dao.upsertPrecios(listOf(SyncPrecioEntity(id, day.toString(), "1", "Fondos", "now")))
        dao.upsertCierres(listOf(SyncCierreEntity(id, day.toString(), "1")))
        local.saveProduct(id, typed.copy(codigo = "F2", gestora = null))
        assertTrue(dao.allPrecios().isEmpty())
        assertTrue(dao.cierreIds().isEmpty())
        val edited = requireNotNull(dao.producto(id)).toLocalProduct()
        assertNull(edited.gestora)
        local.saveProduct(id, edited.copy(tipo = "private_equity"))
        val row = requireNotNull(dao.producto(id))
        assertEquals("manual", row.fuente)
        assertNull(row.codigo)
        val extra = JSONObject(requireNotNull(row.extra))
        assertEquals(42, extra.getInt("otra"))
        assertFalse(extra.has("respaldoMoneda"))
        assertFalse(extra.has("vivo"))
        assertFalse(extra.has("respaldo"))
    }

    @Test fun `ficha aplica los limites de la web y conserva el color elegido`() = runBlocking {
        val draft = fund.copy(
            nombre = " <Fondo> ", gestora = "<>" + "g".repeat(220), papel = " <a> " + "b".repeat(420),
            respaldo = " <AB.SW> ", respaldoMoneda = "GBp", expoComo = " ie00 byx5nx33 ", slot = 12,
        )
        val id = local.saveProduct(product = draft)
        val reopened = requireNotNull(dao.producto(id)).toLocalProduct()
        assertEquals("Fondo", reopened.nombre)
        assertEquals("g".repeat(200), reopened.gestora)
        assertEquals("a " + "b".repeat(398), reopened.papel)
        assertEquals("AB.SW", reopened.respaldo)
        assertEquals("GBp", reopened.respaldoMoneda)
        assertEquals("IE00BYX5NX33", reopened.expoComo)
        assertEquals(12, reopened.slot)
        val invalid = runCatching { local.saveProduct(id, reopened.copy(expoComo = "invalido")) }
        assertEquals("«INVALIDO» no parece un ISIN (12 caracteres, como IE00BYX5NX33).", invalid.exceptionOrNull()?.message)
        local.saveProduct(id, reopened.copy(fuente = "manual", papel = "", expoComo = ""))
        val manual = requireNotNull(dao.producto(id)).toLocalProduct()
        assertNull(manual.respaldo)
        assertNull(manual.respaldoMoneda)
        assertNull(manual.papel)
        assertNull(manual.expoComo)
        assertEquals(12, manual.slot)
    }

    @Test fun `el color automático usa el primero menos frecuente entre productos activos`() = runBlocking {
        val first = local.saveProduct(product = fund.copy(slot = 1))
        local.saveProduct(product = fund.copy(slot = 3))
        val second = local.saveProduct(product = fund)
        assertEquals(2, dao.producto(second)?.toLocalProduct()?.slot)
        local.deleteProduct(first)
        val next = local.saveProduct(product = fund)
        assertEquals(1, dao.producto(next)?.toLocalProduct()?.slot)
        local.saveProduct(second, fund.copy(nombre = "Otro nombre"))
        assertEquals(2, dao.producto(second)?.toLocalProduct()?.slot)
    }

    @Test fun `el reparto usa un solo salto y respeta los datos manuales`() = runBlocking {
        val first = "IE00BYX5NX33"
        val second = "IE00BYX5NX34"
        val third = "IE00BYX5NX35"
        val a = local.saveProduct(product = fund.copy(identificador = first, expoComo = second))
        val b = local.saveProduct(product = fund.copy(identificador = second, paises = listOf(ExposureRow("España", "100"))))
        val c = local.saveProduct(product = fund.copy(identificador = third, expoComo = first))
        suspend fun exposure(id: String) = local.engineInput(emptyMap()).first()
            .input(day, EngineAccounts()) { _, _ -> }.productos.single { it.id == id }.expoManual
        assertNotNull(exposure(b))
        assertEquals(exposure(b), exposure(a))
        assertNull(exposure(c))
        local.saveProduct(a, fund.copy(identificador = first, expoComo = first))
        assertNull(exposure(a))
        local.saveProduct(a, fund.copy(identificador = first, expoComo = third))
        assertNull(exposure(c))
        assertNull(exposure(a))
        local.saveProduct(a, fund.copy(identificador = first, expoComo = second, paises = listOf(ExposureRow("Francia", "100"))))
        assertNotEquals(exposure(b), exposure(a))
        assertNotNull(exposure(a))
        assertEquals(exposure(a), exposure(c))
        local.saveProduct(a, fund.copy(identificador = first, expoComo = second))
        assertNull(exposure(c))
        local.deleteProduct(b)
        assertNull(exposure(a))
    }

    @Test fun `un valor diario por producto sin negativos ni fechas futuras`() = runBlocking {
        for (invalid in listOf(fund.copy(nombre = " "), fund.copy(tipo = "deuda"), fund.copy(codigo = ""), fund.copy(moneda = "X"),
            fund.copy(comision = "-1"), fund.copy(comision = "algo"), fund.copy(riesgo = 8))) {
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
