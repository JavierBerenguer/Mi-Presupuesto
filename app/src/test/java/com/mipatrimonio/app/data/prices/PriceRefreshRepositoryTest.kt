package com.mipatrimonio.app.data.prices

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.data.backup.BackupRepository
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.db.SyncMovimientoEntity
import com.mipatrimonio.app.data.db.SyncPrecioEntity
import com.mipatrimonio.app.data.db.SyncProductoEntity
import com.mipatrimonio.app.data.sync.LOCAL_PROFILE
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.data.sync.SyncRepository
import com.mipatrimonio.app.data.sync.SessionStore
import com.mipatrimonio.app.data.sync.MemoryTextStore
import com.mipatrimonio.app.data.sync.SyncAuthClient
import com.mipatrimonio.app.data.sync.SyncHttpRequest
import com.mipatrimonio.app.data.sync.SyncHttpResponse
import com.mipatrimonio.app.data.sync.SyncTransport
import com.mipatrimonio.app.data.sync.receiveProduct
import com.mipatrimonio.app.testutil.SettingsStoreRule
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PriceRefreshRepositoryTest {
    @get:Rule val settingsRule = SettingsStoreRule()
    private val fixedNow = Instant.parse("2026-12-22T12:00:00Z")
    private lateinit var db: AppDatabase
    private lateinit var sync: SyncRepository
    private lateinit var backup: BackupRepository

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        sync = SyncRepository(
            db, settingsRule.repository, LedgerRepository(db),
            { _, _ -> client { SyncHttpResponse(200, "[]") } },
        )
        backup = BackupRepository(db, settingsRule.repository, "test")
    }

    @After fun tearDown() = db.close()

    private suspend fun ready(today: LocalDate, onlyUnasked: Boolean = false) = db.missingHistory("cloud", today,
        db.syncDao().observeCierres().first().groupBy({ it.productoId }, { LocalDate.parse(it.fecha) }).mapValues { it.value.min() },
        db.syncDao().observeSeries().first().mapTo(mutableSetOf()) { it.clave }, onlyUnasked).isEmpty()

    private fun repository(
        authProvider: suspend () -> SyncAuthClient?, market: MarketHttp, now: () -> Instant,
        database: AppDatabase = db, profile: String? = null,
    ): PriceRefreshRepository {   // como en la app, con los ajustes de fábrica
        val reserves = ReservePrices(market, MemoryTextStore())
        val providers = PriceProviderRepository(authProvider, MemoryTextStore(), reserves, market, localOnly = { false }, now = now)
        return PriceRefreshRepository(authProvider, database, providers, reserves, market, now, EmptyCoroutineContext) { profile }
    }

    private suspend fun localRepository(
        market: MarketHttp, settings: ProviderSettings = ProviderSettings(), now: () -> Instant = { fixedNow },
        local: suspend () -> Boolean,
    ): PriceRefreshRepository {
        val product = SyncProductoEntity(
            "a", LOCAL_PROFILE, "A", null, "etf", "EUR", null, null, fixedNow.toString(),
            fuente = "yahoo", codigo = "A",
        )
        db.syncDao().upsertProducto(product)
        db.syncDao().upsertProducto(product.copy(id = "b", perfilId = "cloud", codigo = "B"))
        db.syncDao().upsertProducto(product.copy(id = "c", deletedAt = fixedNow.toString(), codigo = "C"))
        val reserves = ReservePrices(market, MemoryTextStore())
        val auth: suspend () -> SyncAuthClient? = { throw AssertionError("Acceso a la nube") }
        val providers = PriceProviderRepository(auth, MemoryTextStore(settings.toJson()), reserves, market, local, now)
        return PriceRefreshRepository(auth, db, providers, reserves, market, now, EmptyCoroutineContext)
    }

    @Test fun revisionAmpliaCuatrocientosDiasACincoAniosEnEuros() = runTest {
        checkPeriodicHistory("EUR", "10")
    }

    @Test fun revisionAmpliaTambienElCambioDeDivisa() = runTest {
        checkPeriodicHistory("USD", "9")
    }

    @Test fun revisionNoVuelveAPedirElAnioCompletoDeCoinGecko() = runTest {
        val repository = localRepository(MarketHttp { throw AssertionError("Descarga repetida") }) { true }
        val dao = db.syncDao()
        dao.upsertProducto(requireNotNull(dao.producto("a")).copy(fuente = PriceSource.COINGECKO.id))
        dao.upsertHistorico(listOf(com.mipatrimonio.app.data.db.SyncHistoricoEntity("p:a", "2025-12-22")))
        repository.refresh(ProductHistory("a", LocalDate.parse("2021-12-07")))
    }

    private suspend fun checkPeriodicHistory(currency: String, expected: String) {
        val today = LocalDate.parse("2026-12-22")
        val first = today.minusYears(5)
        val since = first.minusDays(15)
        val requests = mutableListOf<String>()
        val repository = localRepository(MarketHttp { url ->
            requests += url
            val price = if ("USDEUR" in url) "0.9" else "10"
            val oldest = if ("period1=${fixedNow.epochSecond - 400L * 86400}" in url) today.minusDays(400) else first
            yahooBody(listOf(oldest.toString(), today.toString()), listOf(price, price))
        }) { true }
        val dao = db.syncDao()
        dao.upsertProducto(requireNotNull(dao.producto("a")).copy(moneda = currency))
        repository.refresh()
        assertEquals(today.minusDays(400).toString(), dao.observeCierres().first().minOf { it.fecha })
        requests.clear()

        repository.refresh(ProductHistory("a", since))
        val seconds = (today.toEpochDay() - since.toEpochDay()) * 86400
        assertEquals(if (currency == "EUR") 1 else 2, requests.size)
        assertTrue(requests.all { "period1=${fixedNow.epochSecond - seconds}" in it })
        val close = dao.observeCierres().first().single { it.fecha == first.toString() }
        assertEquals(0, BigDecimal(expected).compareTo(BigDecimal(close.precioEur)))
        assertEquals(since.toString(), dao.historico().single { it.clave == "p:a" }.desde)
        requests.clear()
        // El proveedor solo llega a la primera compra, no a los quince días anteriores.
        repository.refresh(ProductHistory("a", since))
        assertTrue(requests.isEmpty())
    }

    @Test fun historialLocalSeAmpliaSoloAlRetrocederLaPrimeraCompra() = runTest {
        val requests = mutableListOf<String>()
        var fail = true
        val repository = localRepository(MarketHttp { url ->
            requests += url
            if (fail && "/chart/A?" in url) throw IOException()
            yahooBody("5")
        }) { true }
        val dao = db.syncDao()
        repository.refresh()
        assertTrue(dao.historico().isEmpty())
        fail = false
        repository.refresh()
        assertEquals(2, requests.size)
        assertTrue(requests.all { "period1=${fixedNow.epochSecond - 400L * 86400}" in it })
        requests.clear()
        repository.refresh()
        assertTrue("period1=${fixedNow.epochSecond - 30L * 86400}" in requests.single())
        requests.clear()
        val before = dao.observeFirstOperations(com.mipatrimonio.app.data.sync.LOCAL_PROFILE).first()
        repository.completeHistory()
        assertTrue(requests.isEmpty())
        sync.crearCompra("a", java.time.LocalDate.of(2020, 1, 16), 100, BigDecimal.ONE)
        assertFalse(before == dao.observeFirstOperations(com.mipatrimonio.app.data.sync.LOCAL_PROFILE).first())
        repository.completeHistory()
        assertEquals(5, requests.size)
        assertEquals(5, dao.historico().size)
        assertTrue(dao.historico().all { it.desde == "2020-01-01" })
        assertEquals(4, dao.observeSeries().first().size)
        repository.completeHistory()
        assertEquals(5, requests.size)
        sync.portfolioEditor.saveProduct("a", requireNotNull(dao.producto("a")).let {
            com.mipatrimonio.app.data.sync.LocalProduct(it.nombre, it.tipo, fuente = "yahoo", codigo = "X")
        })
        assertFalse(dao.historico().any { it.clave == "p:a" })
    }

    @Test fun `con cuenta guarda todo el historial y sube solo los ultimos catorce dias`() = runTest {
        val dao = db.syncDao()
        val today = LocalDate.parse("2026-12-22")
        val product = SyncProductoEntity("A", "cloud", "A", null, "etf", "EUR", null, null,
            fixedNow.toString(), fuente = "yahoo", codigo = "A")
        dao.upsertProducto(product)
        dao.upsertMovimiento(SyncMovimientoEntity("m", "cloud", "A", LocalDate.parse("2020-01-16").toEpochDay(),
            "compra", "1", 500L, null, null, "manual", null, null, fixedNow.toString()))
        val posts = mutableListOf<SyncHttpRequest>()
        val auth = client { request ->
            when {
                request.method == "POST" -> { posts += request; SyncHttpResponse(201, "") }
                request.pathAndQuery.startsWith("/rest/v1/productos?") -> SyncHttpResponse(200, products(listOf("A")))
                else -> SyncHttpResponse(200, "[]")
            }
        }
        val requests = mutableListOf<String>()
        val repo = repository({ auth }, MarketHttp {
            requests += it
            yahooBody(listOf("2020-01-16", "2026-12-18"), listOf("5", "6"))
        }, { fixedNow }, profile = "cloud")
        assertFalse(ready(today))
        repeat(2) { repo.completeHistory() }
        assertTrue(ready(today))
        assertEquals(5, requests.size)
        assertEquals(5, dao.historico().size)
        assertTrue(dao.historico().all { it.desde == "2020-01-01" })
        assertEquals(2, dao.observeCierres().first().size)
        assertEquals(8, dao.observeSeries().first().size)
        val uploaded = JSONArray(requireNotNull(posts.single().body))
        assertEquals(1, uploaded.length())
        assertEquals("2026-12-18", uploaded.getJSONObject(0).getString("fecha"))
        requests.clear()
        repo.refresh()
        assertEquals(5, requests.size)
        assertTrue(requests.all { "period1=${fixedNow.epochSecond - 30L * 86400}" in it })
    }

    @Test fun `el proveedor apagado no cuenta como intento y la marca caduca por perfil`() = runTest {
        val dao = db.syncDao()
        val today = LocalDate.parse("2026-12-22")
        dao.upsertProducto(SyncProductoEntity("A", "cloud", "A", null, "etf", "EUR", null, null,
            fixedNow.toString(), fuente = "yahoo", codigo = "A"))
        dao.upsertMovimiento(SyncMovimientoEntity("m", "cloud", "A", today.toEpochDay(),
            "compra", "1", 500L, null, null, "manual", null, null, fixedNow.toString()))
        var active = false
        val auth = client { request ->
            when {
                request.pathAndQuery.startsWith("/rest/v1/productos?") -> SyncHttpResponse(200, products(listOf("A")))
                request.pathAndQuery.contains("proveedores_datos") ->
                    SyncHttpResponse(200, """[{"proveedor":"yahoo","activo":$active}]""")
                else -> SyncHttpResponse(200, "[]")
            }
        }
        var requests = 0
        val repo = repository({ auth }, MarketHttp { requests++; throw MarketHttpException(404) },
            { fixedNow }, profile = "cloud")
        repo.completeHistory()
        assertEquals(0, requests)
        assertFalse(ready(today))
        active = true
        repeat(2) { repo.completeHistory() }
        assertEquals(5, requests)
        assertFalse(ready(today))   // intentado, pero sin un solo precio
        assertTrue(dao.historico().isEmpty())
        assertTrue(dao.intento(LOCAL_PROFILE) == null)
    }

    @Test fun `si un proveedor rechaza las consultas basta con el historial de los demas`() = runTest {
        val dao = db.syncDao()
        val today = LocalDate.parse("2026-12-22")
        dao.upsertProducto(SyncProductoEntity("A", "cloud", "A", null, "fondo", "EUR", null, null,
            fixedNow.toString(), fuente = "morningstar", codigo = "0PA"))
        suspend fun operation(id: String, date: String) = dao.upsertMovimiento(SyncMovimientoEntity(id, "cloud", "A",
            LocalDate.parse(date).toEpochDay(), "compra", "1", 500L, null, null, "manual", null, null, fixedNow.toString()))
        operation("m", "2024-01-18")
        val auth = client { request ->
            if (request.pathAndQuery.startsWith("/rest/v1/productos?")) SyncHttpResponse(200,
                products(listOf("A")).replace("\"yahoo\"", "\"morningstar\"").replace("\"codigo\":\"A\"", "\"codigo\":\"0PA\""))
            else SyncHttpResponse(200, "[]")
        }
        var rejected = 0
        var online = false
        val repo = repository({ auth }, MarketHttp { url ->
            if (!online) throw IOException()
            if ("morningstar" in url) { rejected++; throw MarketHttpException(401) }
            yahooBody(listOf("2024-01-16", "2026-12-18"), listOf("5", "6"))
        }, { fixedNow }, profile = "cloud")
        repo.completeHistory()
        assertFalse(ready(today))
        online = true
        repeat(2) { repo.completeHistory() }
        assertEquals(1, rejected)
        assertTrue(ready(today))
        assertTrue(ready(today.plusDays(20)))   // no vuelve atrás mientras se reintenta cada día
        assertFalse(dao.historico().any { it.clave == "p:A" })
        operation("n", "2020-01-16")
        assertFalse(ready(today))
        repo.completeHistory()
        assertFalse(ready(today))   // la reserva no llega hasta esa compra
    }

    @Test fun `un historial recibido que empieza tarde no basta y un producto sin operaciones no estorba`() = runTest {
        val dao = db.syncDao()
        val today = LocalDate.parse("2026-12-22")
        val product = SyncProductoEntity("A", "cloud", "A", null, "etf", "EUR", null, null,
            fixedNow.toString(), fuente = "yahoo", codigo = "A")
        dao.upsertProducto(product)
        dao.upsertProducto(product.copy(id = "B", codigo = null))
        val auth = client { request ->
            if (request.pathAndQuery.startsWith("/rest/v1/productos?")) SyncHttpResponse(200, products(listOf("A")))
            else SyncHttpResponse(200, "[]")
        }
        var first = "2023-01-16"
        val repo = repository({ auth }, MarketHttp { yahooBody(listOf(first, "2026-12-18"), listOf("5", "6")) },
            { fixedNow }, profile = "cloud")
        repo.completeHistory()
        assertTrue(ready(today))
        dao.upsertMovimiento(SyncMovimientoEntity("m", "cloud", "A", LocalDate.parse("2020-01-16").toEpochDay(),
            "compra", "1", 500L, null, null, "manual", null, null, fixedNow.toString()))
        repo.completeHistory()
        assertTrue(dao.historico().any { it.clave == "p:A" && it.desde == "2020-01-01" })
        assertFalse(ready(today))
        assertTrue(ready(today, onlyUnasked = true))   // el proveedor ya ha dado todo lo que tiene
        dao.upsertCierres(listOf(com.mipatrimonio.app.data.db.SyncCierreEntity("A", "2020-01-20", "5")))
        assertTrue(ready(today))
        dao.clearSeries()
        assertFalse(ready(today))   // sin los índices faltaría la comparación
        db.accountDao().upsert(com.mipatrimonio.app.data.db.AccountEntity("usd", "Dólares", "CORRIENTE", "USD", 0, false, 1, 1))
        assertFalse(ready(today, onlyUnasked = true))   // el cambio de esa cuenta aún no se ha pedido
    }

    @Test fun `un fallo de red ajeno no impide anotar lo que si ha contestado`() = runTest {
        val dao = db.syncDao()
        val product = SyncProductoEntity("A", "cloud", "A", null, "etf", "EUR", null, null,
            fixedNow.toString(), fuente = "yahoo", codigo = "A")
        dao.upsertProducto(product)
        dao.upsertProducto(product.copy(id = "B", codigo = "B"))
        val auth = client { request ->
            if (request.pathAndQuery.startsWith("/rest/v1/productos?")) SyncHttpResponse(200, products(listOf("A", "B")))
            else SyncHttpResponse(200, "[]")
        }
        var online = false
        var requests = 0
        val repo = repository({ auth }, MarketHttp { url ->
            requests++
            if ("/chart/A?" in url) "<html></html>" else if (online) throw MarketHttpException(404) else throw IOException()
        }, { fixedNow }, profile = "cloud")
        repo.completeHistory()
        assertEquals(listOf("p:A [yahoo:A]"), readAttempts(dao.intento("cloud")).keys.toList())
        online = true
        repeat(2) { repo.completeHistory() }
        assertEquals(4, requests)   // se insiste una vez y ya no más ese día
        assertEquals(listOf("p:A [yahoo:A]", "p:B [yahoo:B]"), readAttempts(dao.intento("cloud")).keys.toList())
    }

    @Test fun `si el codigo cambia durante la descarga lo recibido se descarta`() = runTest {
        val dao = db.syncDao()
        val product = SyncProductoEntity("A", "cloud", "A", null, "etf", "EUR", null, null,
            fixedNow.toString(), fuente = "yahoo", codigo = "A")
        dao.upsertProducto(product)
        val auth = client { request ->
            if (request.pathAndQuery.startsWith("/rest/v1/productos?")) SyncHttpResponse(200, products(listOf("A")))
            else {
                assertFalse("No se sube lo de otro código", request.method == "POST")
                SyncHttpResponse(200, "[]")
            }
        }
        val repo = repository({ auth }, MarketHttp {
            dao.receiveProduct(product.copy(codigo = "X"))
            yahooBody(listOf("2020-01-16", "2026-12-18"), listOf("5", "6"))
        }, { fixedNow }, profile = "cloud")
        repo.completeHistory()
        assertTrue(dao.observeCierres().first().isEmpty())
        assertTrue(dao.allPrecios().isEmpty())
        assertTrue(dao.historico().isEmpty())
    }

    @Test fun `tras meses sin actualizar pide desde lo ultimo guardado`() = runTest {
        val requests = mutableListOf<String>()
        var today = fixedNow
        val repository = localRepository(MarketHttp { requests += it; yahooBody("5") }, now = { today }) { true }
        repository.refresh()
        requests.clear()
        today = fixedNow.plusSeconds(75L * 86400)
        repository.refresh()
        // El último cierre guardado es del 18 de diciembre, cuatro días antes de la primera descarga.
        assertTrue("period1=${today.epochSecond - 79L * 86400}" in requests.single())
    }

    @Test fun `una respuesta sin datos no da el historial por bajado y se reintenta una vez al dia`() = runTest {
        val requests = mutableListOf<String>()
        var status = 302
        var today = fixedNow
        val repository = localRepository(MarketHttp { requests += it; throw MarketHttpException(status) }, now = { today }) { true }
        for (code in listOf(302, 408, 404)) {
            status = code
            repository.refresh()
            assertTrue(db.syncDao().historico().isEmpty())
        }
        requests.clear()
        repository.completeHistory()
        repository.completeHistory()
        assertEquals(1, requests.size)
        today = fixedNow.plusSeconds(86400)
        repository.completeHistory()
        assertEquals(2, requests.size)
    }

    @Test fun `sin red el historial se vuelve a intentar el mismo dia`() = runTest {
        var online = false
        var requests = 0
        val repository = localRepository(MarketHttp {
            requests++
            if (!online) throw java.io.IOException("sin red")
            yahooBody("5")
        }) { true }
        repository.completeHistory()
        online = true
        repository.completeHistory()
        assertEquals(2, requests)
        assertTrue(db.syncDao().historico().any { it.clave == "p:a" })
    }

    @Test fun `dos actualizaciones a la vez piden el historial una sola vez`() = runTest {
        val requests = mutableListOf<String>()
        val repository = localRepository(MarketHttp { requests += it; delay(1_000); yahooBody("5") }) { true }
        val both = listOf(launch { repository.completeHistory() }, launch { repository.refresh() })
        both.forEach { it.join() }
        assertEquals(1, requests.count { "period1=${fixedNow.epochSecond - 400L * 86400}" in it })
        assertEquals(2, requests.size)
    }

    @Test fun `la composicion se descarga cada treinta dias y respeta la puesta a mano`() = runTest {
        val requests = mutableListOf<String>()
        var today = fixedNow
        val body = """[{"Portfolios":[{"CountryExposure":[{"Type":"Equity","SalePosition":"N","BreakdownValues":[
            {"Type":"USA","Value":"60"},{"Type":"FRA","Value":"20"}]}],"GlobalStockSectorBreakdown":[{"SalePosition":"N",
            "BreakdownValues":[{"Type":"311","Value":"50"}]}],"AssetAllocations":[{"SalePosition":"N","BreakdownValues":[
            {"Type":"1","Value":"98.5"}]}]}]}]"""
        val repository = localRepository(MarketHttp { url ->
            if ("security_details" !in url) throw MarketHttpException(404)
            requests += url
            body
        }, now = { today }) { true }
        val dao = db.syncDao()
        dao.upsertProducto(requireNotNull(dao.producto("a")).copy(fuente = "morningstar", codigo = "F000000001", tipo = "fondo"))
        repeat(2) { repository.refresh() }
        assertEquals(1, requests.size)
        val saved = org.json.JSONObject(requireNotNull(dao.producto("a")?.extra)).getJSONObject("exposicion")
        assertEquals("""[["Estados Unidos",75],["Francia",25]]""", saved.getJSONArray("paises").toString().replace(".00", ""))
        assertEquals(0.985, saved.getDouble("rv"), 0.0)
        today = fixedNow.plusSeconds(31L * 86400)
        repository.refresh()
        assertEquals(2, requests.size)
        dao.upsertProducto(requireNotNull(dao.producto("a")).copy(extra = """{"expoManual":{"paises":[["España",100]],"sectores":[]}}"""))
        repository.refresh()
        assertEquals(2, requests.size)
    }

    @Test fun `en local solo descarga productos vivos y conserva el precio sin red`() = runTest {
        var online = true
        val repository = localRepository(MarketHttp { url ->
            assertTrue(url.contains("/chart/A?"))
            if (!online) throw IOException()
            yahooBody("5")
        }) { true }
        assertEquals(0, repository.refresh().failedProducts)
        val saved = db.syncDao().allPrecios().single()
        assertEquals("a", saved.productoId)
        assertEquals("5", saved.precioEur)
        online = false
        assertEquals(1, repository.refresh().failedProducts)
        assertEquals(saved, db.syncDao().allPrecios().single())
    }

    @Test fun `la reserva local usa los ajustes guardados y el ultimo precio en euros`() = runTest {
        val settings = ProviderSettings(mapOf(
            DataProvider.YAHOO to ProviderSetting(false, 0),
            DataProvider.EODHD to ProviderSetting(true, 1, ProviderSecret("test-only")),
        ))
        val repository = localRepository(MarketHttp { url ->
            assertTrue(url.startsWith("https://eodhd.com/api/eod/A.US?"))
            assertTrue("from=2026-12-11" in url)
            """[{"date":"2026-12-21","close":11}]"""
        }, settings) { true }
        db.syncDao().upsertPrecios(listOf(SyncPrecioEntity("a", "2026-12-10", "10", "Renta variable", fixedNow.toString())))
        assertEquals(0, repository.refresh().failedProducts)
        assertEquals("11", db.syncDao().allPrecios().single().precioEur)
    }

    @Test fun `descarta la descarga local al cambiar el modo`() = runTest {
        var local = true
        val repository = localRepository(MarketHttp {
            local = false
            yahooBody("9")
        }) { local }
        repository.refresh()
        assertFalse(local)
        assertTrue(db.syncDao().allPrecios().isEmpty())
        assertTrue(db.syncDao().observeCierres().first().isEmpty())
    }

    @Test fun `guarda precio convertido aunque falle subida y conserva anterior si falla descarga`() = runTest {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            var marketFails = false
            val auth = client { request ->
                if (request.method == "GET") SyncHttpResponse(200, """[{"id":"a","tipo":"accion","fuente":"yahoo","codigo":"A","moneda":"GBp","extra":{}}]""")
                else SyncHttpResponse(500, "")
            }
            val repository = repository({ auth }, MarketHttp { url ->
                if (marketFails) throw IOException("Sin red")
                yahooBody(if (url.contains("GBPEUR")) "1.2" else "100")
            }, { fixedNow }, db)
            repository.refresh()
            val saved = db.syncDao().observePrecios().first().single()
            assertEquals(0, BigDecimal("1.2").compareTo(BigDecimal(saved.precioEur)))
            assertEquals("Renta variable", saved.clase)
            assertEquals("2026-12-18", saved.fecha)
            val close = db.syncDao().observeCierres().first().single()
            assertEquals(saved.precioEur, close.precioEur)
            assertEquals(saved.fecha, close.fecha)
            marketFails = true
            repository.refresh()
            assertEquals(saved, db.syncDao().observePrecios().first().single())
            assertEquals(close, db.syncDao().observeCierres().first().single())
            db.clearPriceCache()
            assertTrue(db.syncDao().observeCierres().first().isEmpty())
        } finally { db.close() }
    }

    @Test fun `guarda precio local antes de subir tipos de cambio`() = runTest {
        var savedBeforeUpload = false
        val auth = client { request ->
            if (request.method == "GET") SyncHttpResponse(200, """[{"id":"a","tipo":"accion","fuente":"yahoo","codigo":"A","moneda":"USD","extra":{}}]""")
            else {
                if (request.pathAndQuery.contains("tipos_cambio")) {
                    savedBeforeUpload = db.syncDao().observePrecios().first().singleOrNull()?.precioEur == "9.0"
                }
                SyncHttpResponse(500, "")
            }
        }
        repository({ auth }, MarketHttp { url -> yahooBody(if (url.contains("USDEUR")) "0.9" else "10") }, { fixedNow }).refresh()
        assertTrue(savedBeforeUpload)
    }

    @Test fun `sin tipo de cambio conserva precio local anterior`() = runTest {
        val previous = com.mipatrimonio.app.data.db.SyncPrecioEntity("a", "2026-12-17", "8", "Renta variable", "2026-12-21T12:00:00Z")
        db.syncDao().upsertPrecios(listOf(previous))
        val auth = client { request ->
            if (request.method == "GET") SyncHttpResponse(200, """[{"id":"a","tipo":"accion","fuente":"yahoo","codigo":"A","moneda":"USD","extra":{}}]""")
            else SyncHttpResponse(201, "")
        }
        repository({ auth }, MarketHttp { url ->
            if (url.contains("USDEUR")) throw IOException("Sin cambio") else yahooBody("10")
        }, { fixedNow }).refresh()
        assertEquals(previous, db.syncDao().observePrecios().first().single())
    }

    @Test fun `cotizacion fuera de ventana y anterior a la guardada no renueva hora`() = runTest {
        val previous = SyncPrecioEntity("a", "2026-12-19", "8", "Fondos", "2026-12-21T12:00:00Z")
        db.syncDao().upsertPrecios(listOf(previous))
        val auth = client { request ->
            if (request.method == "GET") SyncHttpResponse(200, products(listOf("a"))) else SyncHttpResponse(201, "")
        }
        repository({ auth }, MarketHttp { yahooBody(listOf("2026-12-01"), listOf("10")) }, { fixedNow }).refresh()
        assertEquals(previous, db.syncDao().allPrecios().single())
        assertEquals("2026-12-01", db.syncDao().observeCierres().first().single().fecha)
        repository({ auth }, MarketHttp { yahooBody(listOf("2026-12-18"), listOf("10")) }, { fixedNow }).refresh()
        assertEquals(previous, db.syncDao().allPrecios().single())
    }

    @Test fun `divisa con serie incompleta conserva la fila anterior`() = runTest {
        val previous = SyncPrecioEntity("a", "2026-12-19", "8", "Fondos", "2026-12-21T12:00:00Z")
        db.syncDao().upsertPrecios(listOf(previous))
        val auth = client { request ->
            if (request.method == "GET") SyncHttpResponse(200,
                """[{"id":"a","tipo":"accion","fuente":"yahoo","codigo":"A","moneda":"USD","extra":{}}]""")
            else SyncHttpResponse(201, "")
        }
        repository({ auth }, MarketHttp { url ->
            if (url.contains("USDEUR")) yahooBody(listOf("2026-12-10"), listOf("0.9"))
            else yahooBody(listOf("2026-12-18", "2026-12-20"), listOf("10", "11"))
        }, { fixedNow }).refresh()
        assertEquals(previous, db.syncDao().allPrecios().single())
    }

    @Test fun `catalogo valido borra precios de productos ya no descargables`() = runTest {
        db.syncDao().upsertPrecios(listOf(SyncPrecioEntity("gone", "2026-12-18", "8", "Fondos", "2026-12-21T12:00:00Z")))
        val auth = client { request ->
            if (request.method == "GET") SyncHttpResponse(200, "[]") else SyncHttpResponse(201, "")
        }
        repository({ auth }, MarketHttp { error("No debe descargar") }, { fixedNow }).refresh()
        assertTrue(db.syncDao().allPrecios().isEmpty())
    }

    @Test fun `vaciado durante descarga impide repoblar precios`() = runTest {
        val auth = client { request ->
            if (request.method == "GET") SyncHttpResponse(200, products(listOf("a"))) else SyncHttpResponse(201, "")
        }
        val job = launch { repository({ auth }, MarketHttp { delay(1_000); yahooBody("10") }, { fixedNow }).refresh() }
        runCurrent()
        sync.signOut()
        job.join()
        assertTrue(db.syncDao().allPrecios().isEmpty())

        val secondJob = launch { repository({ auth }, MarketHttp { delay(1_000); yahooBody("10") }, { fixedNow }).refresh() }
        runCurrent()
        backup.restore(backup.export())
        secondJob.join()
        assertTrue(db.syncDao().allPrecios().isEmpty())
    }

    @Test fun `clase explicita vacia y tipo desconocido son Otros`() = runTest {
        val auth = client { request ->
            if (request.method == "GET") SyncHttpResponse(200,
                """[{"id":"a","tipo":"accion","fuente":"yahoo","codigo":"A","extra":{"clase":"  "}},
                   {"id":"b","tipo":"desconocido","fuente":"yahoo","codigo":"B","extra":{}},
                   {"id":"c","tipo":"fondo","fuente":"yahoo","codigo":"C","extra":{"clase":null}}]""")
            else SyncHttpResponse(201, "")
        }
        repository({ auth }, MarketHttp { yahooBody("10") }, { fixedNow }).refresh()
        assertEquals(listOf("Otros", "Otros", "Fondos"), db.syncDao().allPrecios().sortedBy { it.productoId }.map { it.clase })
    }

    @Test fun `sin sesion no hace peticiones`() = runTest {
        var calls = 0
        val result = repository({ null }, MarketHttp { calls++; error("No debe llamar") }, { fixedNow }).refresh()
        assertEquals(0, result.failedProducts)
        assertEquals(0, calls)
    }

    @Test fun `catalogo rechazado no inventa un numero de productos fallidos`() = runTest {
        var marketCalls = 0
        val transport = SyncTransport { request ->
            if (request.pathAndQuery.startsWith("/auth/")) SyncHttpResponse(200, """{"access_token":"token","refresh_token":"new","expires_in":3600}""")
            else SyncHttpResponse(429, "")
        }
        val auth = SyncAuthClient(transport, MemorySession("refresh"))
        val result = repository({ auth }, MarketHttp { marketCalls++; "" }, { fixedNow }).refresh()
        assertTrue(result.catalogUnavailable)
        assertEquals(0, result.failedProducts)
        assertEquals(0, marketCalls)
    }

    @Test fun `aisla fuente fallida sube precios y cambio con claves naturales`() = runTest {
        val requests = mutableListOf<SyncHttpRequest>()
        val transport = SyncTransport { request ->
            requests += request
            when {
                request.pathAndQuery.startsWith("/auth/") -> SyncHttpResponse(200, """{"access_token":"token","refresh_token":"new","expires_in":3600}""")
                request.method == "GET" -> SyncHttpResponse(200, """[
                    {"id":"good","tipo":"accion","fuente":"yahoo","codigo":"GOOD","moneda":"USD","extra":{}},
                    {"id":"bad","tipo":"accion","fuente":"yahoo","codigo":"BAD","moneda":"EUR","extra":{}},
                    {"id":"manual","tipo":"otro","fuente":"manual","codigo":"","moneda":"EUR","extra":{}}
                ]""")
                else -> SyncHttpResponse(201, "")
            }
        }
        val auth = SyncAuthClient(transport, MemorySession("refresh"))
        val urls = mutableListOf<String>()
        val market = MarketHttp { url ->
            urls += url
            if (url.contains("BAD")) throw IOException("404")
            yahooBody(if (url.contains("USDEUR")) "0.9" else "12.5")
        }
        val repository = repository({ auth }, market, { fixedNow })
        assertEquals(1, repository.refresh().failedProducts)
        assertEquals(1, repository.refresh().failedProducts)
        val priceRequests = requests.filter { it.pathAndQuery.startsWith("/rest/v1/precios?") }
        val rateRequests = requests.filter { it.pathAndQuery.startsWith("/rest/v1/tipos_cambio?") }
        assertEquals(2, priceRequests.size)
        assertEquals(2, rateRequests.size)
        assertTrue(priceRequests.all { it.pathAndQuery.contains("on_conflict=user_id,producto_id,fecha") })
        assertTrue(rateRequests.all { it.pathAndQuery.contains("on_conflict=user_id,moneda,fecha") })
        val row = JSONArray(requireNotNull(priceRequests.first().body)).getJSONObject(0)
        assertEquals("good", row.getString("producto_id"))
        assertEquals("USD", row.getString("moneda"))
        assertEquals("2026-12-18", row.getString("fecha"))
        assertFalse(row.has("id"))
        assertFalse(row.has("user_id"))
        assertEquals("0.9", JSONArray(requireNotNull(rateRequests.first().body)).getJSONObject(0).get("tipo").toString())
        assertEquals(2, urls.count { it.contains("USDEUR") })
        assertFalse(urls.any { it.contains("manual") })
        assertFalse(urls.any { it.contains("token") || it.contains("refresh") })
    }

    @Test fun `rechaza HTTP y host ajeno antes de abrir conexion`() = runTest {
        val http = RestrictedMarketHttp()
        for (url in listOf("http://query1.finance.yahoo.com/a", "https://example.com/a", "https://query1.finance.yahoo.com.evil.com/a")) {
            var rejected = false
            try { http.get(url) } catch (_: IllegalArgumentException) { rejected = true }
            assertTrue(rejected)
        }
    }

    @Test fun `redireccion no se sigue y las peticiones de mercado solo llevan codigos`() = runTest {
        var redirects = false
        val http = RestrictedMarketHttp { uri ->
            object : HttpURLConnection(URL(uri.toString())) {
                override fun connect() = Unit
                override fun disconnect() = Unit
                override fun usingProxy() = false
                override fun getResponseCode(): Int {
                    redirects = instanceFollowRedirects
                    return 302
                }
            }
        }
        var rejected = false
        try { http.get("https://query1.finance.yahoo.com/v8/finance/chart/ABC") } catch (_: IOException) { rejected = true }
        assertTrue(rejected)
        assertFalse(redirects)

        val urls = mutableListOf<String>()
        val auth = client { request ->
            if (request.method == "GET") SyncHttpResponse(200, products(listOf("ABC"))) else SyncHttpResponse(201, "")
        }
        repository({ auth }, MarketHttp { url -> urls += url; yahooBody("10") }, { fixedNow }).refresh()
        assertEquals(1, urls.size)
        assertTrue(urls.single().startsWith("https://query1.finance.yahoo.com/v8/finance/chart/ABC?"))
        assertFalse(urls.single().contains("token", true) || urls.single().contains("session", true) || urls.single().contains("amount", true))
    }

    @Test fun `cancelar lectura bloqueada desconecta la conexion`() = runTest {
        val entered = CountDownLatch(1)
        val released = CountDownLatch(1)
        var disconnected = false
        val http = RestrictedMarketHttp { uri ->
            object : HttpURLConnection(URL(uri.toString())) {
                override fun connect() = Unit
                override fun disconnect() { disconnected = true; released.countDown() }
                override fun usingProxy() = false
                override fun getResponseCode(): Int {
                    entered.countDown()
                    released.await(5, TimeUnit.SECONDS)
                    return 200
                }
            }
        }
        val job = launch { http.get("https://query1.finance.yahoo.com/v8/finance/chart/A") }
        runCurrent()
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        job.cancel()
        job.join()
        assertTrue(disconnected)
    }

    @Test fun `descargas limitadas a cuatro comparten codigo y conservan resultados al vencer plazo`() = runTest {
        var running = 0
        var peak = 0
        val calls = mutableMapOf<String, Int>()
        val uploaded = mutableListOf<SyncHttpRequest>()
        val auth = client { request ->
            if (request.method == "GET") SyncHttpResponse(200, products((1..6).map { "P$it" } + "P1"))
            else { uploaded += request; SyncHttpResponse(201, "") }
        }
        val market = MarketHttp { url ->
            val code = url.substringAfter("/chart/").substringBefore('?')
            calls[code] = (calls[code] ?: 0) + 1
            running++
            peak = maxOf(peak, running)
            try { if (code == "P6") delay(70_000) else delay(1_000); yahooBody("10") }
            finally { running-- }
        }
        val result = repository({ auth }, market, { fixedNow }).refresh()
        assertEquals(1, result.failedProducts)
        assertEquals(4, peak)
        assertEquals(1, calls["P1"])
        assertEquals(6, calls.size)
        assertEquals(6, JSONArray(requireNotNull(uploaded.single().body)).length())
    }

    @Test fun `error de conexion o servidor detiene subida sin reintentar filas`() = runTest {
        for (status in listOf(null, 500, 401)) {
            val posts = mutableListOf<SyncHttpRequest>()
            val auth = client { request ->
                if (request.method == "GET") SyncHttpResponse(200, products(listOf("A", "B")))
                else {
                    posts += request
                    if (status == null) throw IOException("Sin red") else SyncHttpResponse(status, "")
                }
            }
            val result = repository({ auth }, MarketHttp { yahooBody("10") }, { fixedNow }).refresh()
            assertEquals(2, result.failedProducts)
            // Con 401, SyncAuthClient renueva la sesión y repite el lote una sola vez.
            assertEquals(if (status == 401) 2 else 1, posts.size)
        }
    }

    @Test fun `solo respuesta 4xx del lote permite reintento por fila`() = runTest {
        val posts = mutableListOf<SyncHttpRequest>()
        val auth = client { request ->
            if (request.method == "GET") SyncHttpResponse(200, products(listOf("A", "B")))
            else {
                posts += request
                val count = JSONArray(requireNotNull(request.body)).length()
                SyncHttpResponse(if (count == 2) 400 else 201, "")
            }
        }
        assertEquals(0, repository({ auth }, MarketHttp { yahooBody("10") }, { fixedNow }).refresh().failedProducts)
        assertEquals(3, posts.size)
    }

    @Test fun `404 y 429 detienen subida con un envio por tabla`() = runTest {
        for (status in listOf(404, 429)) {
            val posts = mutableListOf<SyncHttpRequest>()
            val auth = client { request ->
                if (request.method == "GET") SyncHttpResponse(200, """[{"id":"a","fuente":"yahoo","codigo":"A","moneda":"USD","extra":{}},{"id":"b","fuente":"yahoo","codigo":"B","moneda":"USD","extra":{}}]""")
                else { posts += request; SyncHttpResponse(status, "") }
            }
            val result = repository({ auth }, MarketHttp { yahooBody("10") }, { fixedNow }).refresh()
            assertEquals(2, result.failedProducts)
            assertEquals(1, posts.count { it.pathAndQuery.contains("/precios?") })
            assertEquals(1, posts.count { it.pathAndQuery.contains("/tipos_cambio?") })
        }
    }

    @Test fun `respaldo no descargado impide subir el producto`() = runTest {
        val posts = mutableListOf<SyncHttpRequest>()
        val auth = client { request ->
            if (request.method == "GET") SyncHttpResponse(200, """[{"id":"a","fuente":"yahoo","codigo":"A","moneda":"EUR","extra":{"respaldo":"B"}}]""")
            else { posts += request; SyncHttpResponse(201, "") }
        }
        val result = repository({ auth }, MarketHttp { url ->
            if (url.contains("/chart/B?")) throw IOException("Sin respaldo") else yahooBody("10")
        }, { fixedNow }).refresh()
        assertEquals(1, result.failedProducts)
        assertTrue(posts.isEmpty())
    }

    @Test fun `descarga treinta dias pero sube catorce con referencia anterior y cambio filtrado`() = runTest {
        val posts = mutableListOf<SyncHttpRequest>()
        val urls = mutableListOf<String>()
        val auth = client { request ->
            if (request.method == "GET") SyncHttpResponse(200, """[{"id":"a","fuente":"yahoo","codigo":"A","moneda":"USD","extra":{"respaldo":"B","respaldoMoneda":"EUR"}}]""")
            else { posts += request; SyncHttpResponse(201, "") }
        }
        val dates = listOf("2026-12-01", "2026-12-10", "2026-12-18")
        val market = MarketHttp { url ->
            urls += url
            val values = when {
                url.contains("USDEUR") -> listOf("1", "1", "1")
                url.contains("/chart/B?") -> listOf("100", "null", "null")
                else -> listOf("100", "130", "100")
            }
            yahooBody(dates, values)
        }
        assertEquals(0, repository({ auth }, market, { fixedNow }).refresh().failedProducts)
        assertTrue(urls.filter { it.contains("/chart/") }.all { it.contains("period1=${fixedNow.epochSecond - 30L * 86400}") })
        val prices = JSONArray(requireNotNull(posts.single { it.pathAndQuery.contains("/precios?") }.body))
        assertEquals(1, prices.length())
        assertEquals("2026-12-18", prices.getJSONObject(0).getString("fecha"))
        val rates = JSONArray(requireNotNull(posts.single { it.pathAndQuery.contains("/tipos_cambio?") }.body))
        assertEquals(2, rates.length())
        assertEquals("2026-12-10", rates.getJSONObject(0).getString("fecha"))
    }

    @Test fun `respaldo sin cambio necesario no sube producto`() = runTest {
        val posts = mutableListOf<SyncHttpRequest>()
        val auth = client { request ->
            if (request.method == "GET") SyncHttpResponse(200, """[{"id":"a","fuente":"yahoo","codigo":"A","moneda":"USD","extra":{"respaldo":"B","respaldoMoneda":"EUR"}}]""")
            else { posts += request; SyncHttpResponse(201, "") }
        }
        val result = repository({ auth }, MarketHttp { url ->
            if (url.contains("USDEUR")) throw IOException("Sin cambio") else yahooBody("10")
        }, { fixedNow }).refresh()
        assertEquals(1, result.failedProducts)
        assertTrue(posts.none { it.pathAndQuery.contains("/precios?") })
    }

    @Test fun `Yahoo sustituye Morningstar vacio y error de autorizacion XML`() = runTest {
        for (morningstarBody in listOf("[]", """<WebServiceException><Code>102</Code><Message>Authorization failed</Message></WebServiceException>""")) {
            val posts = mutableListOf<SyncHttpRequest>()
            val auth = client { request ->
                if (request.method == "GET") SyncHttpResponse(200, """[{"id":"a","fuente":"morningstar","codigo":"0PABC","moneda":"EUR","extra":{}}]""")
                else { posts += request; SyncHttpResponse(201, "") }
            }
            val result = repository({ auth }, MarketHttp { url ->
                if (url.contains("lt.morningstar.com")) morningstarBody else yahooBody("10")
            }, { fixedNow }).refresh()
            assertEquals(0, result.failedProducts)
            val row = JSONArray(requireNotNull(posts.single().body)).getJSONObject(0)
            assertEquals("yahoo", row.getString("fuente"))
            assertEquals("10", row.get("precio").toString())
        }
    }

    @Test fun `Morningstar y Yahoo vacios cuentan producto fallido`() = runTest {
        val posts = mutableListOf<SyncHttpRequest>()
        val auth = client { request ->
            if (request.method == "GET") SyncHttpResponse(200, """[{"id":"a","fuente":"morningstar","codigo":"0PABC","moneda":"EUR","extra":{}}]""")
            else { posts += request; SyncHttpResponse(201, "") }
        }
        val result = repository({ auth }, MarketHttp { url ->
            if (url.contains("lt.morningstar.com")) "[]" else yahooBody("null")
        }, { fixedNow }).refresh()
        assertEquals(1, result.failedProducts)
        assertTrue(posts.isEmpty())
    }

    @Test fun `cinco rechazos de filas seguidas cortan la subida`() = runTest {
        val posts = mutableListOf<SyncHttpRequest>()
        val auth = client { request ->
            if (request.method == "GET") SyncHttpResponse(200, products((1..6).map { "P$it" }))
            else { posts += request; SyncHttpResponse(400, "") }
        }
        val result = repository({ auth }, MarketHttp { yahooBody("10") }, { fixedNow }).refresh()
        assertEquals(6, result.failedProducts)
        assertEquals(6, posts.size)
        assertEquals(1, posts.count { JSONArray(requireNotNull(it.body)).length() == 6 })
    }

    @Test fun `segundo refresco corrige cierre provisional del dia anterior`() = runTest {
        val posts = mutableListOf<SyncHttpRequest>()
        var refresh = 0
        val auth = client { request ->
            if (request.method == "GET") SyncHttpResponse(200, products(listOf("A")))
            else { posts += request; SyncHttpResponse(201, "") }
        }
        val firstDate = Instant.parse("2026-12-22T00:00:00Z").epochSecond
        val secondDate = Instant.parse("2026-12-23T00:00:00Z").epochSecond
        val repository = repository({ auth }, MarketHttp {
            val provisional = if (refresh == 0) "10" else "11"
            """{"chart":{"result":[{"meta":{"dataGranularity":"1d"},"timestamp":[$firstDate,$secondDate],"indicators":{"quote":[{"close":[$provisional,12]}]}}]}}"""
        }, { fixedNow })
        repository.refresh()
        refresh++
        repository.refresh()
        val rows = posts.filter { it.pathAndQuery.contains("/precios?") }.map { JSONArray(requireNotNull(it.body)) }
        assertEquals(2, rows.size)
        assertEquals(2, rows[0].length())
        assertEquals("10", rows[0].getJSONObject(0).get("precio").toString())
        assertEquals("11", rows[1].getJSONObject(0).get("precio").toString())
        assertEquals(rows[0].getJSONObject(0).getString("fecha"), rows[1].getJSONObject(0).getString("fecha"))
    }

    @Test fun `fallo de cambio cuenta cada producto una vez aunque guarde precio`() = runTest {
        val posts = mutableListOf<SyncHttpRequest>()
        val auth = client { request ->
            if (request.method == "GET") SyncHttpResponse(200, """[{"id":"a","fuente":"yahoo","codigo":"A","moneda":"USD","extra":{}},{"id":"b","fuente":"yahoo","codigo":"B","moneda":"USD","extra":{}}]""")
            else { posts += request; SyncHttpResponse(if (request.pathAndQuery.contains("tipos_cambio")) 500 else 201, "") }
        }
        val result = repository({ auth }, MarketHttp { yahooBody("10") }, { fixedNow }).refresh()
        assertEquals(2, result.failedProducts)
        assertEquals(2, JSONArray(requireNotNull(posts.last().body)).length())
    }

    @Test fun `cambio no descargado cuenta producto aunque se guarde precio bruto`() = runTest {
        val posts = mutableListOf<SyncHttpRequest>()
        val auth = client { request ->
            if (request.method == "GET") SyncHttpResponse(200, """[{"id":"a","fuente":"yahoo","codigo":"A","moneda":"USD","extra":{}}]""")
            else { posts += request; SyncHttpResponse(201, "") }
        }
        val result = repository({ auth }, MarketHttp { url ->
            if (url.contains("USDEUR")) throw IOException("429") else yahooBody("10")
        }, { fixedNow }).refresh()
        assertEquals(1, result.failedProducts)
        assertEquals(1, posts.size)
        assertTrue(posts.single().pathAndQuery.contains("precios"))
    }

    @Test fun `pagina productos y conserva clave natural en segundo refresco`() = runTest {
        val posts = mutableListOf<SyncHttpRequest>()
        val auth = client { request ->
            if (request.method == "GET") SyncHttpResponse(200,
                if (request.pathAndQuery.contains("offset=0")) products((1..200).map { "P$it" }) else products(listOf("P201")))
            else { posts += request; SyncHttpResponse(201, "") }
        }
        val repository = repository({ auth }, MarketHttp { yahooBody("10") }, { fixedNow })
        assertEquals(0, repository.refresh().failedProducts)
        assertEquals(0, repository.refresh().failedProducts)
        val first = posts.filter { it.pathAndQuery.contains("precios") }.flatMap { request ->
            JSONArray(requireNotNull(request.body)).let { array -> (0 until array.length()).map { array.getJSONObject(it) } }
        }
        assertEquals(402, first.size)
        assertEquals(201, first.map { it.getString("producto_id") to it.getString("fecha") }.toSet().size)
    }

    @Test fun `cancelacion se propaga y no sube precios`() = runTest {
        var posts = 0
        val auth = client { request ->
            if (request.method == "GET") SyncHttpResponse(200, products(listOf("A")))
            else { posts++; SyncHttpResponse(201, "") }
        }
        val job = launch { repository({ auth }, MarketHttp { delay(70_000); yahooBody("10") }, { fixedNow }).refresh() }
        runCurrent()
        job.cancel()
        job.join()
        assertTrue(job.isCancelled)
        assertEquals(0, posts)
    }

    private fun products(codes: List<String>) = codes.map { code ->
        """{"id":"$code","fuente":"yahoo","codigo":"$code","moneda":"EUR","extra":{}}"""
    }.joinToString(prefix = "[", postfix = "]")

    private fun client(handle: suspend (SyncHttpRequest) -> SyncHttpResponse): SyncAuthClient =
        SyncAuthClient(SyncTransport { request ->
            if (request.pathAndQuery.startsWith("/auth/")) SyncHttpResponse(200, """{"access_token":"token","refresh_token":"new","expires_in":3600}""")
            else handle(request)
        }, MemorySession("refresh"))

    private fun yahooBody(price: String): String = """{"chart":{"result":[{"meta":{"dataGranularity":"1d"},"timestamp":[1797552000],"indicators":{"quote":[{"close":[$price]}]}}]}}"""

    private fun yahooBody(dates: List<String>, values: List<String>): String {
        val timestamps = dates.map { java.time.LocalDate.parse(it).atStartOfDay(java.time.ZoneOffset.UTC).toEpochSecond() }
        return """{"chart":{"result":[{"meta":{"dataGranularity":"1d"},"timestamp":${timestamps.joinToString(prefix = "[", postfix = "]")},"indicators":{"quote":[{"close":${values.joinToString(prefix = "[", postfix = "]")}}]}}]}}"""
    }

    private class MemorySession(private var token: String?) : SessionStore {
        override suspend fun readRefreshToken() = token
        override suspend fun writeRefreshToken(token: String) { this.token = token }
        override suspend fun clear() { token = null }
    }
}
