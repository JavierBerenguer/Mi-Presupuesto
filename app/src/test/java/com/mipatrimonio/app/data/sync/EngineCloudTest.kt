package com.mipatrimonio.app.data.sync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.db.SyncAjustesEntity
import com.mipatrimonio.app.data.db.SyncCierreEntity
import com.mipatrimonio.app.data.db.SyncHistoricoEntity
import com.mipatrimonio.app.data.db.SyncPrecioEntity
import com.mipatrimonio.app.data.db.SyncResumenEntity
import com.mipatrimonio.app.data.prices.PriceRefreshResult
import com.mipatrimonio.app.data.db.SyncSerieEntity
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.domain.calc.motor.REFERENCIAS
import com.mipatrimonio.app.domain.calc.motor.calcularResumen
import com.mipatrimonio.app.domain.calc.motor.diferencias
import com.mipatrimonio.app.testutil.SettingsStoreRule
import java.io.File
import java.io.InputStream
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class EngineCloudTest {
    @get:Rule val settings = SettingsStoreRule()
    private val profile = "perfil"
    private val stamp = "2026-01-01T00:00:00Z"

    private fun JSONObject.rows(key: String) = optJSONArray(key)?.let { array ->
        List(array.length()) { array.getJSONObject(it) }
    }.orEmpty()

    private fun row() = JSONObject().put("perfil_id", profile).put("updated_at", stamp)

    private suspend fun pull(sync: SyncRepository, table: String, rows: List<JSONObject>) {
        val store = object : SessionStore {
            override suspend fun readRefreshToken(): String? = null
            override suspend fun writeRefreshToken(token: String) = Unit
            override suspend fun clear() = Unit
        }
        val client = SyncAuthClient(SyncTransport { request ->
            val path = request.pathAndQuery
            if (path.startsWith("/auth/v1/token")) {
                SyncHttpResponse(200, """{"access_token":"a","refresh_token":"r","expires_in":3600}""")
            } else {
                assertEquals("/rest/v1/$table", path.substringBefore('?'))
                assertEquals("GET", request.method)
                val query = path.substringAfter('?').split('&').associate { it.substringBefore('=') to it.substringAfter('=') }
                val page = rows.drop(query["offset"]?.toInt() ?: 0).take(query["limit"]?.toInt() ?: rows.size)
                SyncHttpResponse(200, JSONArray(page).toString())
            }
        }, store, now = { 0L })
        client.signIn("test@example.org", "test")
        sync.pullTable(table, client)
    }

    private suspend fun receive(sync: SyncRepository, cfg: JSONObject) {
        val (cash, products) = cfg.rows("productos").partition { it.optBoolean("cuentaApp") }
        val byProduct = cash.associateBy { it.getString("id") }
        val (balances, valuations) = cfg.rows("valoraciones").partition { it.getString("producto") in byProduct }
        pull(sync, "productos", products.map { product ->
            row().apply {
                for (key in listOf("id", "nombre", "corto", "tipo", "moneda", "identificador", "fuente", "codigo")) {
                    put(key, product.opt(key))
                }
                put("extra", product)
            }
        })
        pull(sync, "movimientos", cfg.rows("movimientos").mapIndexed { index, movement ->
            row().apply {
                for (key in listOf("id", "fecha", "tipo", "unidades", "importe", "comision", "cuenta_id", "total", "retencion")) {
                    put(key, movement.opt(key))
                }
                put("producto_id", movement.get("producto"))
                put("destino_id", movement.opt("destino"))
                put("unidades_destino", movement.opt("unidadesDestino"))
                put("origen", movement.optString("origen", "escritorio"))
                put("created_at", Instant.EPOCH.plusSeconds(index.toLong()).toString())
            }
        })
        pull(sync, "valoraciones", valuations.map {
            row().put("id", it.get("id")).put("producto_id", it.get("producto"))
                .put("fecha", it.get("fecha")).put("valor", it.get("valor")).put("aportado", it.opt("aportado"))
        })
        // El fichero trae saldos ponderados por fecha, sin el libro del que proceden.
        pull(sync, "cuentas_app", cash.map {
            row().put("id", it.get("cuentaAppId")).put("nombre", it.get("nombre"))
                .put("corto", it.opt("corto")).put("entidad", it.opt("entidad")).put("moneda", it.get("moneda"))
                .put("uso_app", false).put("liquidez", it.optBoolean("liquidez", true))
                .put("parte_patrimonio", it.optInt("parte", 10000))
        })
        pull(sync, "saldos_cuenta", balances.map {
            val account = byProduct.getValue(it.getString("producto"))
            val share = account.optInt("parte", 10000)
            val weighted = it.getString("valor").toBigDecimal()
            val amount = if (share == 0) weighted else weighted.movePointRight(4)
                .divide(share.toBigDecimal(), 8, RoundingMode.HALF_UP)
            row().put("id", it.get("id")).put("cuenta_id", account.get("cuentaAppId"))
                .put("fecha", it.get("fecha")).put("saldo", amount.toPlainString())
        })
        val adjustments = JSONObject()
        for (key in listOf("hitos", "colchon", "objetivoReparto", "comparador", "traspasosCartera")) {
            adjustments.put(key, cfg.opt(key))
        }
        pull(sync, "ajustes_cartera", listOf(row().put("datos", adjustments)))
    }

    private suspend fun prices(db: AppDatabase, case: JSONObject, series: JSONArray) {
        fun <T> points(key: String, build: (String, String, String) -> T): List<T> {
            val ids = case.getJSONObject(key)
            return ids.keys().asSequence().flatMap { id ->
                val data = series.getJSONObject(ids.getInt(id))
                data.keys().asSequence().map { build(id, it, data.getString(it)) }
            }.toList()
        }
        db.syncDao().upsertCierres(points("precios", ::SyncCierreEntity))
        db.syncDao().upsertSeries(points("referencias", ::SyncSerieEntity) +
            points("cambios") { code, date, value -> SyncSerieEntity("${code}EUR=X", date, value) })
    }

    private suspend fun scenario(day: LocalDate, block: suspend (AppDatabase, SyncRepository, LedgerRepository) -> Unit) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        try {
            settings.repository.setSyncProfile(profile)
            val ledger = LedgerRepository(db) { 0L }
            val sync = SyncRepository(db, settings.repository, ledger, { _, _ -> error("Sin red") },
                clock = { day.atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli() }, today = { day })
            block(db, sync, ledger)
        } finally {
            db.close()
        }
    }

    private suspend fun compare(stream: InputStream, privateData: Boolean) {
        val root = GZIPInputStream(stream).bufferedReader().use { JSONObject(it.readText()) }
        val cases = root.rows("casos")
        assertTrue(cases.isNotEmpty())
        for (case in cases) {
            val day = LocalDate.parse(case.getString("hoy"))
            scenario(day) { db, sync, ledger ->
                val cfg = case.getJSONObject("cfg")
                receive(sync, cfg)
                prices(db, case, root.getJSONArray("series"))
                val input = LocalInvestments(db, settings.repository, { day }, { "" }).engineInput(emptyMap(), profile).first()
                val accounts = ledger.accounts.first()
                val cash = engineAccounts(accounts, emptyList(), emptyList(), ledger.accountBalances.first(),
                    input.rows, emptyMap(), day)
                // Los casos inventados usan ids como c0 que la app convierte a UUID.
                val ids = accounts.associate { SyncRepository.accountIdToRemoteId(it.id) to it.id }
                val original = EngineAccounts(cash.products.map {
                    val id = ids.getValue(it.cuentaAppId)
                    it.copy(id = "cuenta_app:$id", cuentaAppId = id)
                }, cash.points.map {
                    it.copy(producto = "cuenta_app:" + ids.getValue(it.producto.removePrefix("cuenta_app:")))
                })
                val entry = input.input(day, original) { _, _ -> error("Falta un cierre") }
                val order = cfg.rows("productos").map { it.getString("id") }
                val actual = calcularResumen(entry.copy(productos = entry.productos.sortedBy { order.indexOf(it.id) }))
                val errors = diferencias(case.getString("nombre"), unpack(case.get("resumen")), actual)
                assertTrue(if (privateData) "${errors.size} diferencias" else errors.take(10).joinToString("\n"), errors.isEmpty())
            }
        }
    }

    @Test fun escenariosWeb() = runBlocking {
        compare(checkNotNull(javaClass.classLoader?.getResourceAsStream("casos_motor.json.gz")), false)
        System.getenv("MOTOR_WEB_REAL")?.let { compare(File(it).inputStream(), true) }
        Unit
    }

    @Test fun refrescaPreciosDespuesDeSincronizarSoloConCuenta() = runBlocking {
        val events = mutableListOf<String>()
        suspend fun refresh(local: Boolean) = refreshPortfolioData(local, { events += "sync" }) {
            events += "precios"
            PriceRefreshResult()
        }
        refresh(true)
        assertEquals(listOf("precios"), events)
        events.clear()
        refresh(false)
        assertEquals(listOf("sync", "precios"), events)
        events.clear()
        val failure = runCatching {
            refreshPortfolioData(false, { error("sin red") }) { events += "precios"; PriceRefreshResult() }
        }
        assertTrue(failure.isFailure)
        assertEquals(listOf("precios"), events)
    }

    @Test fun usaLaReservaHastaRecibirAjustesImportesEHistorialYSiFallaElCalculo() = runBlocking {
        val day = LocalDate.of(2026, 1, 1)
        scenario(day) { db, sync, _ ->
            val dao = db.syncDao()
            val json = """{"version":1,"generado":"$stamp","total":{"valor":0,"aportado":0,"ganancia":0,"rentabilidad":0,"realizado":0},"productos":[]}"""
            dao.upsertResumen(SyncResumenEntity(profile, json, stamp, stamp))
            suspend fun shows(expected: PortfolioSource) = coroutineScope {
                var last: PortfolioSource? = null
                val job = launch { sync.portfolioSummary.collect { last = (it as? PortfolioSummaryResult.Success)?.summary?.source } }
                withTimeoutOrNull(10_000) { while (last != expected) delay(20) }
                delay(300)
                job.cancelAndJoin()
                assertEquals(expected, last)
            }
            val product = row().put("id", "p").put("nombre", "Fondo").put("tipo", "fondo").put("fuente", "manual")
            pull(sync, "productos", listOf(product))
            shows(PortfolioSource.PUBLISHED)
            val value = row().put("id", "v").put("producto_id", "p").put("fecha", day.toString())
            pull(sync, "valoraciones", listOf(value))
            pull(sync, "ajustes_cartera", emptyList())
            shows(PortfolioSource.PUBLISHED)
            pull(sync, "valoraciones", listOf(value.put("valor", 75)))
            shows(PortfolioSource.OWN)
            pull(sync, "movimientos", listOf(row().put("id", "m").put("producto_id", "p").put("tipo", "compra")
                .put("fecha", "2025-12-01").put("importe", "70").put("unidades", "1").put("origen", "escritorio")
                .put("created_at", stamp)))
            pull(sync, "productos", listOf(product.put("fuente", "yahoo")))
            shows(PortfolioSource.PUBLISHED)
            pull(sync, "productos", listOf(product.put("codigo", "F")))
            shows(PortfolioSource.PUBLISHED)
            dao.upsertHistorico((listOf("p:p") + REFERENCIAS.map { "s:$it" }).map { SyncHistoricoEntity(it, "2024-01-01") })
            dao.upsertSeries(REFERENCIAS.map { SyncSerieEntity(it, "2025-12-01", "5") })
            shows(PortfolioSource.PUBLISHED)   // las marcas ya están, pero los cierres aún no
            dao.upsertCierres(listOf(SyncCierreEntity("p", "2025-12-01", "70")))
            shows(PortfolioSource.OWN)
            // Lo publicado manda mientras sus precios sean más recientes que los del móvil.
            dao.upsertPrecios(listOf(SyncPrecioEntity("p", "2025-12-30", "75", "Bolsa", "2025-12-30T10:00:00Z")))
            fun published(at: String) = SyncResumenEntity(profile, JSONObject(json).put("preciosActualizados", at).toString(), at, at)
            dao.upsertResumen(published("2025-12-31 09:00"))
            shows(PortfolioSource.PUBLISHED)
            dao.upsertResumen(published("2025-12-29 09:00"))
            shows(PortfolioSource.OWN)
            // Una descarga a medias no tapa lo publicado: manda el precio que se quedó atrás.
            dao.upsertProducto(checkNotNull(dao.producto("p")).copy(id = "q", codigo = "Q"))
            dao.upsertMovimiento(checkNotNull(dao.movimiento("m")).copy(id = "n", productoId = "q"))
            dao.upsertHistorico(listOf(SyncHistoricoEntity("p:q", "2024-01-01")))
            dao.upsertCierres(listOf(SyncCierreEntity("q", "2025-12-01", "70")))
            dao.upsertPrecios(listOf(SyncPrecioEntity("q", "2025-12-20", "75", "Bolsa", "2025-12-20T10:00:00Z")))
            shows(PortfolioSource.PUBLISHED)
            dao.upsertPrecios(listOf(SyncPrecioEntity("q", "2025-12-30", "75", "Bolsa", "2025-12-30T10:00:00Z")))
            shows(PortfolioSource.OWN)
            dao.clearSeries()
            shows(PortfolioSource.PUBLISHED)
            // El ordenador lleva días sin publicar: no se espera a lo que ningún proveedor da.
            dao.upsertResumen(published("2025-12-10 09:00"))
            shows(PortfolioSource.OWN)
            dao.upsertResumen(published("2025-12-29 09:00"))
            shows(PortfolioSource.PUBLISHED)
            // Sin nada publicado, mejor lo que se tenga.
            dao.deleteResumenOf(listOf(profile))
            shows(PortfolioSource.OWN)
            dao.upsertResumen(SyncResumenEntity(profile, json, stamp, stamp))
            dao.upsertSeries(REFERENCIAS.map { SyncSerieEntity(it, "2025-12-01", "5") })
            shows(PortfolioSource.OWN)
            dao.upsertAjustes(SyncAjustesEntity(profile, "{", stamp))
            shows(PortfolioSource.PUBLISHED)
            dao.upsertAjustes(SyncAjustesEntity(LOCAL_PROFILE, "{}", stamp))
            dao.upsertSeries(listOf(SyncSerieEntity("IWDA.AS", day.toString(), "5")))
            sync.signOut()
            assertNull(dao.observeAjustes(profile).first())
            assertEquals("{}", dao.observeAjustes(LOCAL_PROFILE).first()?.datosJson)
            assertTrue(dao.historico().isEmpty())
            assertTrue(dao.observeSeries().first().isEmpty())
            settings.repository.setSyncProfile("otra")
            assertNull(sync.portfolioSummary.first { it == null })
        }
    }

    @Test fun laComposicionQueDescargaElOrdenadorSeConservaEnElCalculoPropio() = runBlocking {
        val day = LocalDate.of(2026, 1, 1)
        fun composition(country: String) = JSONObject().put("regiones", JSONArray("""[["Europa",1]]"""))
            .put("paises", JSONArray().put(JSONArray().put(country).put(1))).put("sectores", JSONArray("""[["Salud",1]]"""))
        scenario(day) { db, sync, _ ->
            val json = JSONObject("""{"version":1,"generado":"$stamp","total":{"valor":0,"aportado":0,"ganancia":0,"rentabilidad":0,"realizado":0}}""")
                .put("productos", JSONArray(listOf("p", "m").map {
                    JSONObject().put("id", it).put("nombre", it).put("tipo", "Fondo").put("valor", 75).put("aportado", 70)
                        .put("ganancia", 5).put("rentabilidad", 0).put("unidades", 0).put("peso", 0.5).put("reparto", composition("España"))
                }))
            db.syncDao().upsertResumen(SyncResumenEntity(profile, json.toString(), stamp, stamp))
            fun product(id: String) = row().put("id", id).put("nombre", id).put("tipo", "fondo").put("fuente", "manual")
            pull(sync, "productos", listOf(product("p"), product("m").put("extra", JSONObject().put("expoManual",
                JSONObject().put("paises", JSONArray("""[["Francia",100]]"""))))))
            pull(sync, "valoraciones", listOf("p", "m").map {
                row().put("id", "v$it").put("producto_id", it).put("fecha", day.toString()).put("valor", 75).put("aportado", 70)
            })
            pull(sync, "ajustes_cartera", emptyList())
            val summary = sync.portfolioSummary.first { (it as? PortfolioSummaryResult.Success)?.summary?.isOwn == true }
            // Las principales posiciones, también en cada bróker.
            val own = (summary as PortfolioSummaryResult.Success).summary
            val top = PortfolioInside(null, null, 9, emptyList())
            val profile = checkNotNull(own.detail?.profiles).getValue("p")
            val published = own.copy(products = own.products.map { it.copy(exposure = null) },
                detail = own.detail.copy(profiles = mapOf("p" to profile.copy(inside = top))))
            val completed = own.copy(portfolios = listOf(Portfolio("Bróker", own))).withComposition(published, emptySet())
            for (part in listOf(completed, completed.portfolios.single().summary)) {
                assertEquals(top, part.detail?.profiles?.get("p")?.inside)
                assertEquals(own.products.map { it.exposure }, part.products.map { it.exposure })
            }
            val countries = (summary as PortfolioSummaryResult.Success).summary.products.associate { it.id to it.exposure?.countries?.first()?.name }
            assertEquals(mapOf("p" to "España", "m" to "Francia"), countries)
        }
    }

    @Test fun ventasDelMismoDiaYBorrados() = runBlocking {
        val day = LocalDate.of(2026, 1, 1)
        scenario(day) { db, sync, _ ->
            val product = row().put("id", "p").put("nombre", "Fondo").put("tipo", "fondo")
            val value = row().put("id", "v").put("producto_id", "p").put("fecha", day.toString())
                .put("valor", "75.12").put("aportado", "73.98")
            pull(sync, "productos", listOf(product))
            pull(sync, "valoraciones", listOf(value))
            pull(sync, "movimientos", listOf("b", "z", "a").map {
                row().put("id", it).put("producto_id", "p").put("tipo", "venta").put("fecha", day.toString())
                    .put("importe", "10").put("unidades", "1").put("origen", "escritorio")
                    .put("created_at", if (it == "z") stamp else "2026-01-01T01:00:00Z")
            })
            val dao = db.syncDao()
            dao.upsertMovimiento(checkNotNull(dao.movimiento("a")).copy(id = "0", creadoAt = null))
            val source = LocalInvestments(db, settings.repository, { day }, { "" }).engineInput(emptyMap(), profile)
            suspend fun entry() = source.first().input(day, EngineAccounts()) { _, _ -> error("Falta un cierre") }
            assertEquals(listOf("z", "a", "b", "0"), entry().movimientos.map { it.id })
            assertEquals(7512L, source.first().valuations.single().valorMinor)
            assertEquals(7398L, source.first().valuations.single().aportadoMinor)
            pull(sync, "valoraciones", listOf(value.put("deleted_at", stamp)))
            assertTrue(entry().valoraciones.isEmpty())
            pull(sync, "productos", listOf(product.put("deleted_at", stamp)))
            assertTrue(entry().productos.isEmpty())
            assertTrue(entry().movimientos.isEmpty())
            val goals = row().put("datos", JSONObject().put("extra", 1))
            pull(sync, "ajustes_cartera", listOf(goals))
            assertEquals(1, JSONObject(checkNotNull(source.first().adjustments)).getInt("extra"))
            pull(sync, "ajustes_cartera", listOf(goals.put("deleted_at", stamp)))
            assertNull(source.first().adjustments)
        }
    }
}
