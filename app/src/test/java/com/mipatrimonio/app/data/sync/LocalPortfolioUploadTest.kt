package com.mipatrimonio.app.data.sync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.data.backup.BackupRepository
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.db.SyncCierreEntity
import com.mipatrimonio.app.data.db.SyncHistoricoEntity
import com.mipatrimonio.app.data.db.SyncPrecioEntity
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.domain.calc.BalanceCalculator
import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.AccountBalanceRecord
import com.mipatrimonio.app.domain.model.AccountType
import com.mipatrimonio.app.domain.model.MoneyMath
import com.mipatrimonio.app.testutil.SettingsStoreRule
import java.math.BigDecimal
import java.time.LocalDate
import java.util.Base64
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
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

    private var transport = SyncTransport { server.handle(it) }

    private fun repository(database: AppDatabase, store: SettingsStoreRule, storage: FakeVault): SyncRepository =
        SyncRepository(database, store.repository, LedgerRepository(database), { _, _ ->
            server.client(storage) { transport.execute(it) }
        },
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

    @Test fun productoNuevoEntreLaSincronizacionYElEnvio() = runBlocking {
        profile()
        val id = sync.localInvestments.saveProduct(product = fund)
        connect()
        assertTrue(requireNotNull(sync.localPortfolioOffer.first()).canUpload)
        transport = SyncTransport { request ->
            server.handle(request).also {
                if (request.pathAndQuery.startsWith("/rest/v1/ajustes_cartera?")) cloudProduct()
            }
        }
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

    @Test fun dividendoRepetidoNoDetieneCuentasNiApuntes() = runBlocking {
        profile()
        cloudProduct()
        val id = sync.localInvestments.saveProduct(product = fund)
        val op = sync.crearCompra(id, day, 100, BigDecimal.ONE)
        dao.upsertMovimiento(requireNotNull(dao.movimiento(op)).copy(tipo = "dividendo", unidades = "0"))
        seed("movimientos", """{"id":"$op","perfil_id":"p","producto_id":"web","tipo":"dividendo",
            "fecha":"$day","unidades":0,"importe":2,"origen":"importacion"}""")
        seed("cuentas_app", """{"id":"$account","perfil_id":"p","nombre":"Banco"}""")
        val entry = "22222222-2222-2222-2222-222222222222"
        seed("apuntes", """{"id":"$entry","tipo":"GASTO","importe":5,"moneda":"EUR","fecha":"$day",
            "cuenta_id":"$account","descripcion":"Pan","origen":"MANUAL","editado_en":"2026-01-02T00:00:00Z"}""")
        settings.repository.setSyncLedgerEnabled(true)
        connect()
        assertEquals(1, sync.localPortfolioOffer.first()?.collisions)
        assertNull(dao.cursor("movimientos"))
        assertEquals(LOCAL_PROFILE, dao.movimiento(op)?.perfilId)
        assertEquals("Banco", db.accountDao().getById(account)?.name)
        assertEquals(500L, db.transactionDao().getById(entry)?.amountMinor)
        sync.signOut()
        sync.localInvestments.clear(sync.localInvestments.clearEffect())
        server.events.clear()
        connect()
        assertEquals(1, server.events.count { it == "GET productos" })
        assertEquals(200L, sync.movimientos.first().single().importeMinor)
    }

    @Test fun referenciasAusentesImpidenInclusoCrearElPerfil() = runBlocking {
        val id = sync.localInvestments.saveProduct(product = fund)
        val op = sync.crearCompra(id, day, 100, BigDecimal.ONE)
        val row = requireNotNull(dao.movimiento(op))
        connect()
        for (invalid in listOf(row.copy(tipo = "traspaso"), row.copy(tipo = "traspaso", destinoId = "ausente"),
            row.copy(cuentaId = account), row.copy(productoId = "ausente"))) {
            dao.upsertMovimiento(invalid)
            assertTrue(runCatching { sync.uploadLocalPortfolio() }.exceptionOrNull() is PortfolioReferenceException)
            assertEquals(invalid, dao.movimiento(op))
            assertTrue(sync.outbox.first().isEmpty())
            assertTrue(server.writes.isEmpty())
        }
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
        val ledger = LedgerRepository(db)
        val accounts = ledger.accounts.first()
        val before = BalanceCalculator.balance(accounts.single(), emptyList(), emptyList(), day,
            mapLiquidityMovements(sync.accountMovements.first(), accounts).entries, ledger.accountBalances.first())
        assertEquals(40000L, before)
        fun published() = MoneyMath.toMinor(read("cuentas_app", account).getString("saldo").toBigDecimal(), "EUR")
        connect()
        assertEquals(2, requireNotNull(sync.localPortfolioOffer.first()).count)
        assertTrue(server.rows("productos").isEmpty())
        if (server.rows("perfiles").isNotEmpty()) assertEquals(before, published())
        assertTrue(sync.uploadLocalPortfolio())
        assertEquals(before, published())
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
        val local = sync.localInvestments
        val id = local.saveProduct(product = fund)
        val buy = sync.crearCompra(id, day.minusDays(1), 100, BigDecimal.ONE)
        val row = requireNotNull(dao.movimiento(buy))
        repeat(200) { dao.upsertMovimiento(row.copy(id = "op-$it", fecha = day.toEpochDay())) }
        val valuation = local.saveValuation(null, id, day, 130, 100)
        dao.upsertPrecios(listOf(SyncPrecioEntity(id, day.toString(), "1", "Fondos", "2026-01-02T00:00:00Z")))
        local.goals.saveMilestones(listOf(12300L))
        val backup = BackupRepository(db, settings.repository, "test", clock = { 1L })
        val original = backup.export()
        connect()
        val batches = listOf("perfiles", "productos", "movimientos", "movimientos", "valoraciones", "ajustes_cartera")
        for (index in batches.indices) {
            var movementBatch = 0
            transport = SyncTransport { request ->
                val response = server.handle(request)
                if (request.method == "POST" && request.pathAndQuery.startsWith("/rest/v1/${batches[index]}?")) {
                    if (index != 3 || ++movementBatch == 2) throw SyncConnectionException("Respuesta perdida")
                }
                response
            }
            val error = runCatching { sync.uploadLocalPortfolio() }.exceptionOrNull()
            assertTrue("Lote $index: $error", error is SyncConnectionException)
            assertEquals(original, backup.export().copy(settings = original.settings))
            assertTrue(sync.outbox.first().isEmpty())
            if (index == 2) {
                assertEquals(200, server.rows("movimientos").size)
                seed("movimientos", read("movimientos", buy).put("nota", "Edición web")
                    .put("editado_en", "2026-01-02T13:00:00Z").toString())
            }
            sync.signOut()
            settings.reopen()
            vault = device()
            sync = repository(db, settings, vault)
            connect()
            if (index > 0) assertTrue(requireNotNull(sync.localPortfolioOffer.first()).partial)
        }
        server.writes.clear()
        transport = SyncTransport { request ->
            if (request.method == "GET" && server.writes.isNotEmpty()) throw SyncConnectionException("Sin recepción")
            server.handle(request)
        }
        assertTrue(sync.uploadLocalPortfolio())
        assertFalse(dao.hasInvestments(LOCAL_PROFILE))
        transport = SyncTransport { server.handle(it) }
        sync.synchronize()
        val sent = server.writes.filter { it.pathAndQuery.startsWith("/rest/v1/movimientos?") }
        val rows = sent.map { JSONArray(it.body.orEmpty()) }
        assertEquals(listOf(200, 1), rows.map { it.length() })
        assertEquals(listOf(buy) + (0 until 200).map { "op-$it" }.sorted(),
            rows.flatMap { batch -> (0 until batch.length()).map { batch.getJSONObject(it).getString("id") } })
        assertEquals(id, server.rows("productos").keys.single())
        assertEquals(201, sync.movimientos.first().size)
        assertEquals(id, dao.allPrecios().single().productoId)
        assertEquals("Edición web", read("movimientos", buy).getString("nota"))
        assertEquals(valuation, server.rows("valoraciones").keys.single())
        val profile = java.util.UUID.nameUUIDFromBytes("mipatrimonio:principal:${server.userId}".toByteArray()).toString()
        assertEquals(profile, server.rows("perfiles").keys.single())
        assertEquals(profile, server.rows("ajustes_cartera").keys.single())
    }

    @Test fun loEditadoEntreDosIntentosLlegaALaCuenta() = editedBetweenAttempts()
    @Test fun loEditadoEntreDosIntentosLlegaCifrado() { encrypted(); editedBetweenAttempts() }

    private fun editedBetweenAttempts() = runBlocking {
        val local = sync.localInvestments
        val id = local.saveProduct(product = fund)
        val buy = sync.crearCompra(id, day, 10000, BigDecimal.ONE)
        val first = requireNotNull(dao.movimiento(buy))
        // Llegaron en este orden, contrario al de sus ids.
        dao.upsertMovimiento(first.copy(id = "z", creadoAt = "2026-01-01T10:00:00.000000001Z"))
        dao.upsertMovimiento(first.copy(id = "a", creadoAt = "2026-01-01T10:00:00.000000002Z"))
        val valuation = local.saveValuation(null, id, day, 130, 100)
        connect()
        transport = SyncTransport { request ->
            val response = server.handle(request)
            if (request.method == "POST" && "/valoraciones?" in request.pathAndQuery) throw SyncConnectionException("Respuesta perdida")
            response
        }
        assertTrue(runCatching { sync.uploadLocalPortfolio() }.isFailure)
        transport = SyncTransport { server.handle(it) }
        sync.signOut()
        dao.upsertProducto(requireNotNull(dao.producto(id)).copy(nombre = "Corregido", updatedAt = "2026-01-02T14:00:00Z"))
        dao.upsertMovimiento(first.copy(importeMinor = 15000, updatedAt = "2026-01-02T14:00:00Z"))
        sync.localInvestments.deleteValuation(valuation)
        sync.localInvestments.saveValuation(null, id, day, 140, 100)
        vault = device()
        sync = repository(db, settings, vault)
        connect()
        assertTrue(sync.uploadLocalPortfolio())
        assertFalse(dao.hasInvestments(LOCAL_PROFILE))
        assertEquals("Corregido", sync.productos.first().single().nombre)
        val rows = sync.movimientos.first().associateBy { it.id }
        assertEquals(15000L, rows.getValue(buy).importeMinor)
        assertEquals(listOf("z", "a", buy), rows.values.sortedWith(movementOrder).map { it.id })
        assertEquals(valuation, server.rows("valoraciones").keys.single())
    }

    @Test fun rechazoPersistentePermiteCopiaYCerrarSesion() = rejection()
    @Test fun rechazoPersistenteConCifrado() { encrypted(); rejection() }

    private fun rejection() = runBlocking {
        profile()
        val id = sync.localInvestments.saveProduct(product = fund)
        val buy = sync.crearCompra(id, day, 100, BigDecimal.ONE)
        connect()
        server.rejectedIds += buy
        repeat(2) {
            val error = runCatching { sync.uploadLocalPortfolio() }.exceptionOrNull()
            assertEquals(IllegalStateException::class.java, error?.javaClass)
            val backup = BackupRepository(db, settings.repository, "test").export()
            assertEquals(id, backup.investmentProducts.single().id)
            assertEquals(buy, backup.investmentMovements.single().id)
            sync.signOut()
            vault = device()
            sync = repository(db, settings, vault)
            connect()
        }
        server.rejectedIds.clear()
        assertTrue(sync.uploadLocalPortfolio())
        assertEquals(buy, server.rows("movimientos").keys.single())
    }

    @Test fun saldoRechazadoImpideEnviarLaCartera() = runBlocking {
        profile()
        saveAccount()
        val id = sync.localInvestments.saveProduct(product = fund)
        sync.crearCompra(id, day, 100, BigDecimal.ONE, cuentaId = account)
        server.rejectedIds += "balance"
        connect()
        assertTrue(runCatching { sync.uploadLocalPortfolio() }.exceptionOrNull() is PortfolioAccountsPendingException)
        assertTrue(server.rows("productos").isEmpty())
        assertEquals(LOCAL_PROFILE, dao.producto(id)?.perfilId)
    }

    @Test fun elEfectivoCuentaLasOperacionesDelMovilAunqueSeVeaLaCuenta() = runBlocking {
        profile()
        cloudProduct()
        LedgerRepository(db) { 1000L }.saveAccount(Account(account, "Banco", AccountType.OTRA, "EUR", 50000, false, 1))
        val id = sync.localInvestments.saveProduct(product = fund)
        sync.crearCompra(id, day, 10000, BigDecimal.ONE, cuentaId = account)
        connect()
        assertEquals("web", sync.productos.first().single().id)
        val summary = (sync.currentPortfolio.first { it != null } as PortfolioSummaryResult.Success).summary
        assertEquals(40000L, summary.detail?.netWorthMinor)
        assertEquals(400, read("cuentas_app", account).getInt("saldo"))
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
