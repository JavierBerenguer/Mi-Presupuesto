package com.mipatrimonio.app.data.sync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.db.SyncMovimientoEntity
import com.mipatrimonio.app.data.db.SyncProductoEntity
import com.mipatrimonio.app.data.db.SyncPrecioEntity
import com.mipatrimonio.app.data.db.SyncResumenEntity
import com.mipatrimonio.app.data.prices.PriceProviderRepository
import com.mipatrimonio.app.data.prices.PriceRefreshRepository
import com.mipatrimonio.app.data.prices.ReservePrices
import com.mipatrimonio.app.ui.home.EvolutionSeries
import com.mipatrimonio.app.ui.home.buildEvolutionSeries
import com.mipatrimonio.app.ui.home.toInvestmentSummary
import com.mipatrimonio.app.ui.portfolio.SyncPortfolioGateway
import com.mipatrimonio.app.domain.usecase.NetWorthPoint
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.AccountType
import com.mipatrimonio.app.testutil.SettingsStoreRule
import java.math.BigDecimal
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class InvestmentMovementSyncRepositoryTest {
    @get:Rule val settingsRule = SettingsStoreRule()
    private lateinit var db: AppDatabase
    private lateinit var ledger: LedgerRepository
    private lateinit var sync: SyncRepository
    private val date = LocalDate.of(2026, 1, 2)

    @Before fun setUp() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        ledger = LedgerRepository(db) { 1_000L }
        sync = SyncRepository(db, settingsRule.repository, ledger, { _, _ -> error("No se usa") }, clock = { 1_000L }, today = { date })
        settingsRule.repository.setSyncProfile("profile")
        db.syncDao().upsertProducto(SyncProductoEntity("p", "profile", "Fondo", null, "fondo", "EUR", null, null, "now", "manual"))
        ledger.saveAccount(Account("a", "A", AccountType.CORRIENTE, "EUR", 0, false, 1))
        ledger.saveAccount(Account("b", "B", AccountType.CORRIENTE, "EUR", 0, false, 1))
        ledger.saveAccount(Account("external", "Neverless", AccountType.OTRA, "EUR", 0, false, 1, useInApp = false))
    }

    @After fun tearDown() = db.close()

    @Test fun `Inicio y Cartera comparten total revalorizado y evolucion termina en el mismo valor`() = runBlocking {
        val today = LocalDate.now()
        val yesterday = today.minusDays(1)
        val generated = yesterday.atStartOfDay().toString()
        val json = """{"version":1,"generado":"$generated","moneda":"EUR","total":{"valor":10,"aportado":8,"ganancia":2,"rentabilidad":0.25,"tir":null,"realizado":0},"porClase":[{"clase":"Fondos","valor":10}],"productos":[{"id":"p","nombre":"Fondo","tipo":"fondo","valor":10,"aportado":8,"ganancia":2,"rentabilidad":0.25,"tir":null,"unidades":2,"precio":5,"peso":1}],"serie":{"fechas":["$yesterday"],"inversion":[10]},"avisos":[]}"""
        db.syncDao().upsertResumen(SyncResumenEntity("profile", json, generated, generated))
        val downloadedAt = today.atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant()
        db.syncDao().upsertProducto(SyncProductoEntity("p", "profile", "Fondo", null, "fondo", "EUR", null,
            null, yesterday.atStartOfDay().atZone(ZoneId.systemDefault()).toInstant().toString(), "yahoo"))
        db.syncDao().upsertPrecios(listOf(SyncPrecioEntity("p", today.toString(), "6", "Fondos", downloadedAt.toString())))
        val home = (sync.portfolioSummary.first() as PortfolioSummaryResult.Success).summary
        val gateway = SyncPortfolioGateway(sync, ReservePrices({ error("Sin red") }, MemoryTextStore()).let { reserves ->
            PriceRefreshRepository({ null }, db, PriceProviderRepository({ null }, MemoryTextStore(), reserves, localOnly = { false }), reserves)
        })
        val portfolio = (gateway.summary.first() as PortfolioSummaryResult.Success).summary
        assertEquals(1_200L, portfolio.total.valueMinor)
        assertEquals(portfolio.total.valueMinor, home.toInvestmentSummary().valueMinor)
        val evolution = buildEvolutionSeries(listOf(NetWorthPoint(yesterday, 0), NetWorthPoint(today, 0)), home.history, EvolutionSeries.INVESTMENT)
        assertEquals(portfolio.total.valueMinor, evolution.last().totalMinor)
    }

    @Test fun `la cuenta y la inversión se compensan al crear y borrar la compra`() = runBlocking {
        val dao = db.syncDao()
        val generated = "2026-01-01T10:00:00Z"
        val json = """{"version":1,"generado":"$generated","total":{"valor":0,"aportado":0,"ganancia":0,"rentabilidad":0,"realizado":0},"productos":[]}"""
        dao.upsertResumen(SyncResumenEntity("profile", json, generated, generated))
        val id = sync.crearMovimientoInversion("compra", "p", date, 10000, BigDecimal.TEN, 100, "a", null)
        suspend fun summary() = (sync.portfolioSummary.first() as PortfolioSummaryResult.Success).summary
        val first = summary()
        val liquidity = mapLiquidityMovements(sync.movimientos.first(), ledger.accounts.first()).entries.single()
        assertEquals(-100L, first.total.valueMinor + liquidity.effectMinor)
        assertEquals(1, first.pendingOperations)
        sync.borrarMovimientoInversion(id)
        assertEquals(0L, summary().total.valueMinor)
    }

    @Test fun `crea cuatro tipos con json limitado a columnas conocidas`() = runBlocking {
        sync.crearMovimientoInversion("compra", "p", date, 100, BigDecimal.ONE, 2, "a", "nota")
        sync.crearMovimientoInversion("venta", "p", date, 100, BigDecimal.ONE, null, "a", null)
        sync.crearMovimientoInversion("dividendo", "p", date, 100, null, null, "a", null)
        sync.crearMovimientoInversion("comision", "p", date, 100, null, null, "a", null)

        val rows = db.syncDao().outboxFor("movimientos")
        assertEquals(setOf("compra", "venta", "dividendo", "comision"), rows.map { JSONObject(it.json).getString("tipo") }.toSet())
        rows.forEach { row ->
            val json = JSONObject(row.json)
            assertFalse(json.has("destino_id"))
            assertFalse(json.has("unidades_destino"))
            assertFalse(json.has("total"))
            assertFalse(json.has("extra"))
        }
    }

    @Test fun `dividendo importado conserva id determinista y origen`() = runBlocking {
        val id = "11111111-1111-1111-1111-111111111111"
        sync.crearMovimientoInversion(
            "dividendo", "p", date, 100, null, null, "a", "Dividendo TR",
            origen = "importacion", id = id,
        )

        assertEquals(id, db.syncDao().movimiento(id)?.id)
        assertEquals("importacion", db.syncDao().movimiento(id)?.origen)
        val json = JSONObject(db.syncDao().outboxFor("movimientos").single().json)
        assertEquals("importacion", json.getString("origen"))
    }

    @Test fun `edita origen escritorio sin cambiarlo y publica ambas cuentas`() = runBlocking {
        db.syncDao().upsertMovimiento(movement("m", "escritorio", SyncRepository.accountIdToRemoteId("a")))

        sync.editarMovimientoInversion("m", date, 200, BigDecimal("2"), null, "b", "editado")

        val saved = db.syncDao().movimiento("m")!!
        assertEquals("escritorio", saved.origen)
        assertEquals(SyncRepository.accountIdToRemoteId("b"), saved.cuentaId)
        val movementJson = JSONObject(db.syncDao().outboxFor("movimientos").single().json)
        assertEquals("escritorio", movementJson.getString("origen"))
        assertTrue(db.syncDao().outboxFor("cuentas_app").isNotEmpty())
    }

    @Test fun `crea y edita con cuenta eur sin uso en app`() = runBlocking {
        val id = sync.crearMovimientoInversion(
            "compra", "p", date, 100, BigDecimal.ONE, null, "external", null,
        )

        sync.editarMovimientoInversion(id, date, 250, BigDecimal("2"), null, "external", "editado")

        val saved = db.syncDao().movimiento(id)!!
        assertEquals(250L, saved.importeMinor)
        assertEquals(SyncRepository.accountIdToRemoteId("external"), saved.cuentaId)
    }

    @Test fun `upsert parcial de edicion conserva extra remoto`() = runBlocking {
        val remote = JSONObject()
            .put("id", "remote")
            .put("perfil_id", "profile")
            .put("producto_id", "p")
            .put("fecha", date.toString())
            .put("tipo", "compra")
            .put("unidades", 1)
            .put("importe", 1)
            .put("comision", JSONObject.NULL)
            .put("cuenta_id", SyncRepository.accountIdToRemoteId("external"))
            .put("origen", "escritorio")
            .put("nota", JSONObject.NULL)
            .put("total", true)
            .put("extra", JSONObject().put("neverlessId", "nl-42"))
            .put("deleted_at", JSONObject.NULL)
            .put("updated_at", "2026-01-01T00:00:00Z")
        val transport = SyncTransport { request ->
            when {
                request.pathAndQuery.startsWith("/auth/v1/token") -> SyncHttpResponse(
                    200, """{"access_token":"a","refresh_token":"r","expires_in":3600}""",
                )
                request.method == "GET" && request.pathAndQuery.startsWith("/rest/v1/movimientos?") ->
                    SyncHttpResponse(200, "[$remote]")
                request.method == "GET" -> SyncHttpResponse(200, "[]")
                request.method == "POST" && request.pathAndQuery.startsWith("/rest/v1/movimientos?") -> {
                    val patch = JSONObject(request.body!!)
                    assertFalse(patch.has("total"))
                    patch.keys().forEachRemaining { key -> remote.put(key, patch.get(key)) }
                    SyncHttpResponse(201, "")
                }
                request.method == "POST" -> SyncHttpResponse(201, "")
                else -> SyncHttpResponse(200, "[]")
            }
        }
        val client = SyncAuthClient(transport, MemoryStore(), now = { 0L })
        client.signIn("a@b.es", "secret")
        settingsRule.repository.setSyncConfiguration("https://example.supabase.co", "sb_publishable_test")
        val connected = SyncRepository(
            db, settingsRule.repository, ledger, { _, _ -> client }, clock = { 1_000L }, today = { date },
        )

        connected.pullTable("movimientos", client)
        connected.editarMovimientoInversion("remote", date, 250, BigDecimal("2"), null, "external", "editado")
        while (db.syncDao().observeOutbox().first().isNotEmpty()) connected.processNextOutbox()

        assertEquals("true", db.syncDao().movimiento("remote")?.total)
        assertEquals("nl-42", remote.getJSONObject("extra").getString("neverlessId"))
        assertEquals(2.5, remote.getDouble("importe"), 0.0)
    }

    @Test fun `borrar marca deleted at y lo encola`() = runBlocking {
        db.syncDao().upsertMovimiento(movement("m", "escritorio", null))
        sync.borrarMovimientoInversion("m")
        assertNotNull(db.syncDao().movimiento("m")!!.deletedAt)
        assertFalse(JSONObject(db.syncDao().outboxFor("movimientos").single().json).isNull("deleted_at"))
    }

    @Test fun `id proporcionado no resucita una fila borrada`() = runBlocking {
        val deleted = movement("deterministic", "movil", null).copy(deletedAt = "2026-01-01T00:00:00Z")
        db.syncDao().upsertMovimiento(deleted)

        val id = sync.crearMovimientoInversion(
            "compra", "p", date, 100, null, null, "a", "recurrente", id = "deterministic",
        )

        assertEquals("deterministic", id)
        assertEquals(deleted, db.syncDao().movimiento(id))
        assertTrue(db.syncDao().outboxFor("movimientos").isEmpty())
    }

    @Test fun `compra recurrente cotizada admite participaciones pendientes`() = runBlocking {
        db.syncDao().upsertProducto(db.syncDao().producto("p")!!.copy(fuente = "morningstar"))

        sync.crearMovimientoInversion(
            "compra", "p", date, 100, null, null, "a", "recurrente", id = "deterministic",
        )

        assertEquals("0", db.syncDao().movimiento("deterministic")?.unidades)
        assertEquals(1, db.syncDao().pendingCount("movimientos", "deterministic"))
    }

    @Test fun `descarga fuente destino y unidades destino`() = runBlocking {
        val rows = """[{"id":"p2","perfil_id":"profile","nombre":"Producto","tipo":"fondo","moneda":"EUR","fuente":"yahoo","deleted_at":null,"updated_at":"2026-01-01T00:00:00Z"}]"""
        val movementRows = """[{"id":"m2","perfil_id":"profile","producto_id":"p2","fecha":"2026-01-01","tipo":"traspaso","unidades":1,"importe":10,"comision":null,"cuenta_id":null,"origen":"escritorio","nota":null,"destino_id":"p","unidades_destino":2.5,"deleted_at":null,"updated_at":"2026-01-01T00:00:00Z"}]"""
        val client = signedClient { request ->
            when {
                request.pathAndQuery.contains("/productos?") -> SyncHttpResponse(200, rows)
                request.pathAndQuery.contains("/movimientos?") -> SyncHttpResponse(200, movementRows)
                else -> SyncHttpResponse(200, "[]")
            }
        }
        sync.pullTable("productos", client)
        sync.pullTable("movimientos", client)
        assertEquals("yahoo", db.syncDao().producto("p2")!!.fuente)
        assertEquals("p", db.syncDao().movimiento("m2")!!.destinoId)
        assertEquals("2.5", db.syncDao().movimiento("m2")!!.unidadesDestino)
    }

    @Test fun `retencion se envia solo con valor y se descarga en centimos`() = runBlocking {
        sync.crearMovimientoInversion(
            "dividendo", "p", date, 12_000, null, null, "a", null, retencionMinor = 3_000,
        )
        val json = JSONObject(db.syncDao().outboxFor("movimientos").single().json)
        assertEquals(0, BigDecimal(json.get("retencion").toString()).compareTo(BigDecimal("30")))

        db.syncDao().deletePendingFor("movimientos", json.getString("id"))
        sync.crearMovimientoInversion("dividendo", "p", date, 12_000, null, null, "a", null)
        assertFalse(JSONObject(db.syncDao().outboxFor("movimientos").single().json).has("retencion"))

        val rows = """[{"id":"remote","perfil_id":"profile","producto_id":"p","fecha":"2026-01-02","tipo":"dividendo","unidades":0,"importe":120,"retencion":30,"comision":null,"cuenta_id":null,"origen":"escritorio","nota":null,"deleted_at":null,"updated_at":"2026-01-01T00:00:00Z"}]"""
        sync.pullTable("movimientos", signedClient { SyncHttpResponse(200, rows) })
        assertEquals(3_000L, db.syncDao().movimiento("remote")!!.retencionMinor)
    }

    @Test fun `editar borrando retencion envia nulo explicito`() = runBlocking {
        db.syncDao().upsertMovimiento(movement("m", "escritorio", null).copy(tipo = "dividendo", unidades = "0", retencionMinor = 3_000))

        sync.editarMovimientoInversion("m", date, 12_000, null, null, null, null, retencionMinor = null)

        val json = JSONObject(db.syncDao().outboxFor("movimientos").single().json)
        assertTrue(json.has("retencion"))
        assertTrue(json.isNull("retencion"))
    }

    private fun movement(id: String, origin: String, account: String?) = SyncMovimientoEntity(
        id, "profile", "p", date.toEpochDay(), "compra", "1", 100, null, account,
        origin, null, null, "now",
    )

    private suspend fun signedClient(response: suspend (SyncHttpRequest) -> SyncHttpResponse): SyncAuthClient {
        val client = SyncAuthClient(SyncTransport { request ->
            if (request.pathAndQuery.startsWith("/auth/v1/token")) {
                SyncHttpResponse(200, """{"access_token":"a","refresh_token":"r","expires_in":3600}""")
            } else response(request)
        }, MemoryStore(), now = { 0L })
        client.signIn("a@b.es", "secret")
        return client
    }

    private class MemoryStore : SessionStore {
        override suspend fun readRefreshToken(): String? = null
        override suspend fun writeRefreshToken(token: String) = Unit
        override suspend fun clear() = Unit
    }
}
