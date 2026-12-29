package com.mipatrimonio.app.data.sync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.db.SyncCierreEntity
import com.mipatrimonio.app.data.db.SyncHistoricoEntity
import com.mipatrimonio.app.data.db.SyncPrecioEntity
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.AccountBalanceRecord
import com.mipatrimonio.app.domain.model.AccountType
import com.mipatrimonio.app.testutil.SettingsStoreRule
import java.math.BigDecimal
import java.time.LocalDate
import java.util.Base64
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
class LocalPortfolioUploadTest {
    @get:Rule val settings = SettingsStoreRule()
    @get:Rule val otherSettings = SettingsStoreRule()
    private val server = FakeSupabase().apply { checkPortfolioKeys = true }
    private val cipher = CloudCipher(ByteArray(32) { it.toByte() })
    private val day = LocalDate.of(2026, 1, 2)
    private val fund = LocalProduct("Fondo privado", "fondo")
    private val account = "11111111-1111-1111-1111-111111111111"
    private lateinit var db: AppDatabase
    private val dao get() = db.syncDao()
    private lateinit var sync: SyncRepository
    private lateinit var vault: FakeVault

    private fun database() = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java,
    ).allowMainThreadQueries().build()

    private fun device() = FakeVault().apply {
        if (server.encryption != null) record.write(JSONObject().put("owner", server.userId).put("id", "m")
            .put("key", Base64.getEncoder().encodeToString(cipher.key)).toString())
    }

    private fun repository(database: AppDatabase, store: SettingsStoreRule, storage: FakeVault): SyncRepository =
        SyncRepository(database, store.repository, LedgerRepository(database), { _, _ -> server.client(storage) },
            clock = { 1767355200000L }, today = { day })

    @Before fun setup() {
        db = database()
        vault = device()
        sync = repository(db, settings, vault)
    }

    @After fun close() = db.close()

    private fun encrypted() {
        server.encryption = "activo"
        server.device = JSONObject("""{"id":"m","estado":"autorizado"}""")
        vault = device()
        sync = repository(db, settings, vault)
    }

    private suspend fun connect(repo: SyncRepository = sync) {
        repo.signIn("https://example.supabase.co", "sb_publishable_test", "test@example.org", "test")
    }

    private fun seed(table: String, data: String) {
        val row = JSONObject(data)
        server.seed(table, if (server.encryption == null) row else cipher.encrypt(table, row))
    }

    private fun read(table: String, id: String): JSONObject {
        val row = server.rows(table).getValue(id)
        if (server.encryption == null) return row
        assertTrue(table, row.getJSONObject("cifrado").length() > 0)
        return cipher.decrypt(table, row, active = true)
    }

    private fun profile() = seed("perfiles", """{"id":"p","nombre":"Principal","orden":0}""")
    private fun cloudProduct() = seed("productos", """{"id":"web","perfil_id":"p","nombre":"Web","tipo":"fondo","moneda":"EUR"}""")

    @Test fun conservaLaCarteraAlConectar() = isolation()
    @Test fun conservaLaCarteraAlConectarConCifrado() { encrypted(); isolation() }

    private fun isolation() = runBlocking {
        profile()
        cloudProduct()
        val id = sync.localInvestments.saveProduct(product = fund)
        val op = sync.crearCompra(id, day, 100, BigDecimal.ONE)
        sync.localInvestments.saveValuation(null, id, day, 130, 100)
        sync.localInvestments.goals.saveMilestones(listOf(12300L))
        val date = day.toString()
        dao.upsertPrecios(listOf(SyncPrecioEntity(id, date, "1", "Fondos", "2026-01-02T00:00:00Z")))
        dao.upsertCierres(listOf(SyncCierreEntity(id, date, "1")))
        dao.upsertHistorico(listOf(SyncHistoricoEntity("p:$id", date)))
        val original = dao.producto(id)
        connect()
        // El refresco de precios solo conoce el catálogo remoto.
        dao.deleteProductPrices(listOf(id))
        assertEquals("web", sync.productos.first().single().id)
        assertFalse(requireNotNull(sync.localPortfolioOffer.first()).canUpload)
        assertFalse(sync.uploadLocalPortfolio())
        assertTrue(server.writes.isEmpty())
        sync.signOut()
        assertEquals(original, sync.productos.first().single())
        assertEquals(op, sync.movimientos.first().single().id)
        assertEquals(130L, sync.localInvestments.valuations.first().single().valorMinor)
        assertEquals(listOf(12300L), sync.localInvestments.goals.load().milestonesMinor)
        assertEquals(id, dao.allPrecios().single().productoId)
        assertEquals(id, dao.cierreIds().single())
        assertEquals("p:$id", dao.historico().single().clave)
    }

    @Test fun vuelveAComprobarLaCuentaAntesDeMoverNada() = runBlocking {
        profile()
        val id = sync.localInvestments.saveProduct(product = fund)
        connect()
        assertTrue(requireNotNull(sync.localPortfolioOffer.first()).canUpload)
        cloudProduct()
        assertFalse(sync.uploadLocalPortfolio())
        assertEquals(LOCAL_PROFILE, dao.producto(id)?.perfilId)
        assertTrue(server.writes.isEmpty())
    }

    @Test fun conservaObjetivosExistentes() = runBlocking {
        profile()
        seed("ajustes_cartera", """{"perfil_id":"p","datos":{"hitos":[200]}}""")
        sync.localInvestments.saveProduct(product = fund)
        sync.localInvestments.goals.saveMilestones(listOf(12300L))
        connect()
        assertTrue(sync.uploadLocalPortfolio())
        assertFalse("POST ajustes_cartera" in server.events)
        assertEquals(200, read("ajustes_cartera", "p").getJSONObject("datos").getJSONArray("hitos").getInt(0))
    }

    @Test fun productoBorradoEnLaCuentaTambienImpideLaSubida() = runBlocking {
        profile()
        seed("productos", """{"id":"web","perfil_id":"p","nombre":"Web","tipo":"fondo","deleted_at":"2026-01-01T00:00:00Z"}""")
        val id = sync.localInvestments.saveProduct(product = fund)
        connect()
        assertFalse(requireNotNull(sync.localPortfolioOffer.first()).canUpload)
        assertFalse(sync.uploadLocalPortfolio())
        assertEquals(LOCAL_PROFILE, dao.producto(id)?.perfilId)
        assertTrue(server.writes.isEmpty())
    }

    @Test fun unaClaveRepetidaAlDescargarNoSobrescribeElProductoDelMovil() = runBlocking {
        profile()
        val id = sync.localInvestments.saveProduct(product = fund)
        val original = dao.producto(id)
        seed("productos", """{"id":"$id","perfil_id":"p","nombre":"Web","tipo":"fondo"}""")
        assertTrue(runCatching { connect() }.isFailure)
        assertNull(sync.localPortfolioOffer.first())
        assertEquals(original, dao.producto(id))
        assertTrue(server.writes.isEmpty())
    }

    @Test fun destinoAusenteRevierteProductosMovimientosYCola() = runBlocking {
        profile()
        val id = sync.localInvestments.saveProduct(product = fund)
        val op = sync.crearCompra(id, day, 100, BigDecimal.ONE)
        dao.upsertMovimiento(requireNotNull(dao.movimiento(op)).copy(tipo = "traspaso", destinoId = "ausente"))
        connect()
        assertTrue(runCatching { sync.uploadLocalPortfolio() }.isFailure)
        assertEquals(LOCAL_PROFILE, dao.producto(id)?.perfilId)
        assertEquals(LOCAL_PROFILE, dao.movimiento(op)?.perfilId)
        assertTrue(sync.outbox.first().isEmpty())
        assertTrue(server.writes.isEmpty())
        sync.signOut()
        assertEquals(id, sync.productos.first().single().id)
    }

    @Test fun cuentaAusenteNoDejaUnaColaImposibleDeEnviar() = runBlocking {
        profile()
        val id = sync.localInvestments.saveProduct(product = fund)
        val op = sync.crearCompra(id, day, 100, BigDecimal.ONE)
        dao.upsertMovimiento(requireNotNull(dao.movimiento(op)).copy(cuentaId = account))
        connect()
        assertTrue(runCatching { sync.uploadLocalPortfolio() }.exceptionOrNull() is PortfolioReferenceException)
        assertEquals(LOCAL_PROFILE, dao.producto(id)?.perfilId)
        assertNull(dao.cursor(PORTFOLIO_UPLOAD_CURSOR))
        assertTrue(sync.outbox.first().isEmpty())
    }

    @Test fun subidaConPerfil() { profile(); roundTrip() }
    @Test fun subidaSinPerfil() = roundTrip()
    @Test fun subidaCifradaConPerfil() { encrypted(); profile(); roundTrip() }
    @Test fun subidaCifradaSinPerfil() { encrypted(); roundTrip() }

    private suspend fun saveAccount() {
        val ledger = LedgerRepository(db) { 1000L }
        ledger.saveAccount(Account(account, "Banco", AccountType.OTRA, "EUR", 50000, false, 1, useInApp = false))
        ledger.saveAccountBalance(AccountBalanceRecord("balance", account, day.minusDays(6), 50000, 1))
    }

    private fun roundTrip() = runBlocking {
        saveAccount()
        val local = sync.localInvestments
        val id = local.saveProduct(product = fund)
        val target = local.saveProduct(product = fund.copy(nombre = "Destino"))
        dao.upsertProducto(requireNotNull(dao.producto(id)).copy(extra = """{"otra":42}"""))
        val buy = sync.crearCompra(id, day.minusDays(5), 10000, BigDecimal("10.1234567891"), cuentaId = account)
        val base = requireNotNull(dao.movimiento(buy)).copy(cuentaId = null, unidades = "1", importeMinor = 1000)
        dao.upsertMovimiento(requireNotNull(dao.movimiento(buy)).copy(extra = """{"fechaEstimada":true}"""))
        dao.upsertMovimiento(base.copy(id = "sale", fecha = day.minusDays(4).toEpochDay(), tipo = "venta", origen = "importado"))
        dao.upsertMovimiento(base.copy(id = "div", fecha = day.minusDays(3).toEpochDay(), tipo = "dividendo",
            unidades = "0", retencionMinor = 190, origen = "myinvestor"))
        dao.upsertMovimiento(base.copy(id = "transfer", fecha = day.minusDays(2).toEpochDay(), tipo = "traspaso",
            destinoId = target, unidadesDestino = "2.1234567891", origen = "myinvestor-traspaso",
            extra = """{"paraTraspaso":true,"fechaEstimada":true}"""))
        dao.upsertMovimiento(base.copy(id = "adjust", fecha = day.minusDays(1).toEpochDay(), tipo = "ajuste", total = "true"))
        val valuation = local.saveValuation(null, id, day, 12000, 8000)
        local.goals.saveMilestones(listOf(12300L))
        connect()
        assertEquals(2, requireNotNull(sync.localPortfolioOffer.first()).count)
        assertTrue(server.rows("productos").isEmpty())
        assertTrue(sync.uploadLocalPortfolio())
        assertTrue(sync.outbox.first().isEmpty())
        val profile = server.rows("perfiles").keys.single()
        assertEquals("Principal", read("perfiles", profile).getString("nombre"))
        val expected = listOf("cuentas_app", "saldos_cuenta", "productos", "movimientos", "valoraciones", "ajustes_cartera")
        assertEquals(expected, server.events.filter { it.startsWith("POST ") }.map { it.removePrefix("POST ") }
            .filter { it in expected }.distinct())
        assertEquals(setOf(id, target), server.rows("productos").keys)
        assertEquals(42, read("productos", id).getJSONObject("extra").getInt("otra"))
        assertEquals(account, read("movimientos", buy).getString("cuenta_id"))
        assertEquals("10.1234567891", read("movimientos", buy).getString("unidades"))
        assertTrue(read("movimientos", "adjust").getBoolean("total"))
        for ((key, origin) in mapOf("sale" to "importado", "div" to "myinvestor", "transfer" to "myinvestor-traspaso")) {
            val row = read("movimientos", key)
            assertEquals("importacion", row.getString("origen"))
            assertEquals(origin, row.getJSONObject("extra").getString("origen"))
        }
        val transfer = read("movimientos", "transfer")
        assertTrue(transfer.getJSONObject("extra").getBoolean("paraTraspaso"))
        assertTrue(transfer.getJSONObject("extra").getBoolean("fechaEstimada"))
        assertEquals(target, transfer.getString("destino_id"))
        assertEquals("2.1234567891", transfer.getString("unidades_destino"))
        assertEquals(123, read("ajustes_cartera", profile).getJSONObject("datos").getJSONArray("hitos").getInt(0))
        assertEquals(80, read("valoraciones", valuation).getInt("aportado"))
        sync.synchronize()
        val secondDb = database()
        try {
            val second = repository(secondDb, otherSettings, device())
            connect(second)
            assertEquals(sync.productos.first(), second.productos.first())
            val rows = second.movimientos.first().associateBy { it.id }
            assertEquals(setOf(buy, "sale", "transfer", "div", "adjust"), rows.keys)
            assertEquals(190L, rows.getValue("div").retencionMinor)
            assertEquals(sync.movimientos.first().associateBy { it.id }, rows)
            assertEquals(dao.valoracionesForBackup(profile), secondDb.syncDao().valoracionesForBackup(profile))
            val summary = (sync.currentPortfolio.first() as PortfolioSummaryResult.Success).summary
            assertEquals(summary.total, (second.currentPortfolio.first() as PortfolioSummaryResult.Success).summary.total)
        } finally {
            secondDb.close()
        }
        sync.editarMovimientoInversion(buy, day.minusDays(5), 10001, BigDecimal("10.1234567891"), null, account, "Cambio")
        assertFalse(JSONObject(dao.outboxFor("movimientos").single().json).has("extra"))
        sync.synchronize()
        val edited = read("movimientos", buy)
        assertEquals("Cambio", edited.getString("nota"))
        assertTrue(edited.getJSONObject("extra").getBoolean("fechaEstimada"))
    }

    @Test fun reinicioTrasCadaEnvio() = restarts()
    @Test fun reinicioTrasCadaEnvioCifrado() { encrypted(); restarts() }

    private fun restarts() = runBlocking {
        saveAccount()
        val id = sync.localInvestments.saveProduct(product = fund)
        val buy = sync.crearCompra(id, day, 100, BigDecimal.ONE, cuentaId = account)
        val valuation = sync.localInvestments.saveValuation(null, id, day, 130, 100)
        sync.localInvestments.goals.saveMilestones(listOf(12300L))
        connect()
        val tables = listOf("perfiles", "cuentas_app", "saldos_cuenta", "productos", "movimientos", "valoraciones", "ajustes_cartera")
        for (table in tables) {
            server.disconnectOnTable = table
            val error = runCatching {
                if (dao.hasInvestments(LOCAL_PROFILE)) sync.uploadLocalPortfolio() else sync.synchronize()
            }.exceptionOrNull()
            assertTrue("$table: $error", error == null || error is SyncConnectionException || error is LocalUploadPendingException)
            assertNull(table, server.disconnectOnTable)
            if (table in listOf("perfiles", "cuentas_app", "saldos_cuenta")) {
                assertTrue(dao.hasInvestments(LOCAL_PROFILE))
            } else {
                assertTrue(dao.outboxFor(table).isNotEmpty())
                assertTrue(runCatching { sync.signOut() }.exceptionOrNull() is LocalUploadPendingException)
            }
            settings.reopen()
            sync = repository(db, settings, vault)
        }
        sync.synchronize()
        assertTrue(sync.outbox.first().isEmpty())
        val profile = server.rows("perfiles").keys.single()
        assertEquals(account, server.rows("cuentas_app").keys.single())
        assertEquals("balance", server.rows("saldos_cuenta").keys.single())
        assertEquals(id, server.rows("productos").keys.single())
        assertEquals(buy, server.rows("movimientos").keys.single())
        assertEquals(valuation, server.rows("valoraciones").keys.single())
        assertEquals(profile, server.rows("ajustes_cartera").keys.single())
    }

    @Test fun rechazoDeProductoNoPierdeLasOperacionesNiAdelantaDependencias() = runBlocking {
        profile()
        val id = sync.localInvestments.saveProduct(product = fund)
        val buy = sync.crearCompra(id, day, 100, BigDecimal.ONE)
        connect()
        server.rejectedIds += id
        assertTrue(runCatching { sync.uploadLocalPortfolio() }.exceptionOrNull() is LocalUploadPendingException)
        assertFalse("POST movimientos" in server.events)
        assertNotNull(dao.movimiento(buy))
        assertTrue(dao.outboxFor("productos").single().ultimoError.orEmpty().contains("400"))
        assertTrue(runCatching { sync.signOut() }.exceptionOrNull() is LocalUploadPendingException)
        server.rejectedIds.clear()
        sync.synchronize()
        assertEquals(buy, server.rows("movimientos").keys.single())
    }

    @Test fun movilSinAutorizarNoOfreceNiMueveProductos() = runBlocking {
        server.encryption = "activo"
        server.authorized = false
        val id = sync.localInvestments.saveProduct(product = fund)
        connect()
        assertNull(sync.localPortfolioOffer.first())
        assertTrue(runCatching { sync.uploadLocalPortfolio() }.exceptionOrNull() is CloudAccessException)
        assertEquals(LOCAL_PROFILE, dao.producto(id)?.perfilId)
        assertTrue(server.writes.isEmpty())
    }

    @Test fun sesionCaducadaAlConfirmar() = runBlocking {
        val id = sync.localInvestments.saveProduct(product = fund)
        connect()
        server.sessionExpired = true
        sync = repository(db, settings, vault)
        assertTrue(runCatching { sync.uploadLocalPortfolio() }.exceptionOrNull() is SyncSessionExpiredException)
        assertNull(sync.localPortfolioOffer.first())
        assertEquals(LOCAL_PROFILE, dao.producto(id)?.perfilId)
        assertTrue(server.writes.isEmpty())
    }
}
