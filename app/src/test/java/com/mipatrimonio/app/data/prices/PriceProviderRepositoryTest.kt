package com.mipatrimonio.app.data.prices

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.sync.MemoryTextStore
import com.mipatrimonio.app.data.sync.SessionStore
import com.mipatrimonio.app.data.sync.SyncAuthClient
import com.mipatrimonio.app.data.sync.SyncConnectionException
import com.mipatrimonio.app.data.sync.SyncHttpRequest
import com.mipatrimonio.app.data.sync.SyncHttpResponse
import com.mipatrimonio.app.data.sync.SyncTransport
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.CompletableDeferred
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PriceProviderRepositoryTest {
    private val key = "clave-secreta-de-prueba"
    private val now = Instant.parse("2026-12-18T20:00:00Z")
    private val today = "2026-12-18"

    /** Imita la tabla: mezcla por proveedor y descarta en silencio lo más antiguo. */
    private inner class Cloud {
        val rows = linkedMapOf<String, JSONObject>()
        val posts = mutableListOf<JSONObject>()
        val uploaded = mutableListOf<JSONObject>()
        var offline = false
        var hold: CompletableDeferred<Unit>? = null
        val held = CompletableDeferred<Unit>()
        var status = 200
        var products = "[]"
        var shared = "[]"

        val client = SyncAuthClient(SyncTransport { request ->
            when {
                request.pathAndQuery.startsWith("/auth/") ->
                    SyncHttpResponse(200, """{"access_token":"token","refresh_token":"new","expires_in":3600}""")
                offline -> throw SyncConnectionException("sin red")
                "/proveedores_datos" in request.pathAndQuery -> providers(request)
                request.method == "GET" && "/productos" in request.pathAndQuery -> SyncHttpResponse(200, products)
                request.method == "GET" -> SyncHttpResponse(200, shared)
                else -> {
                    JSONArray(request.body).let { rows -> repeat(rows.length()) { uploaded += rows.getJSONObject(it) } }
                    SyncHttpResponse(201, "")
                }
            }
        }, object : SessionStore {
            override suspend fun readRefreshToken() = "refresh"
            override suspend fun writeRefreshToken(token: String) = Unit
            override suspend fun clear() = Unit
        })

        private suspend fun providers(request: SyncHttpRequest): SyncHttpResponse {
            if (status != 200) return SyncHttpResponse(status, "Failing row contains ($key)")
            hold?.let { held.complete(Unit); it.await() }
            if (request.method == "GET") return SyncHttpResponse(200, JSONArray(rows.values.toList()).toString())
            val accepted = JSONArray()
            val sent = JSONArray(request.body)
            repeat(sent.length()) { index ->
                val row = sent.getJSONObject(index).also { posts += it }
                val saved = rows.getOrPut(row.getString("proveedor")) { JSONObject() }
                if (row.getString("editado_en") >= saved.optString("editado_en")) {
                    row.keys().forEach { saved.put(it, row.get(it)) }
                    accepted.put(row)
                }
            }
            return SyncHttpResponse(200, accepted.toString())
        }
    }

    private class FakeMarket(var answer: (DataProvider, String) -> String) : MarketHttp {
        val asked = mutableListOf<DataProvider>()
        override suspend fun get(url: String): String = error("Falta el proveedor")
        override suspend fun get(url: String, provider: DataProvider, secret: ProviderSecret?): String {
            asked += provider
            return answer(provider, url)
        }
    }

    private val cloud = Cloud()
    private val store = MemoryTextStore()
    private val market = FakeMarket { provider, _ -> if (provider == DataProvider.EODHD) eodhd("105") else throw IOException("sin red") }
    private fun eodhd(price: String) = """[{"date":"$today","close":$price}]"""
    private fun yahoo(date: String, price: String): String {
        val seconds = LocalDate.parse(date).atTime(12, 0).toEpochSecond(ZoneOffset.UTC)
        return """{"chart":{"result":[{"timestamp":[$seconds],"indicators":{"quote":[{"close":[$price]}]}}]}}"""
    }
    private val reserves = ReservePrices(market, MemoryTextStore())
    private fun repository(signedIn: Boolean = true) =
        PriceProviderRepository({ cloud.client.takeIf { signedIn } }, store, reserves, market, localOnly = { false }) { now }

    private suspend fun errorOf(action: suspend () -> Unit): ProviderError? =
        (runCatching { action() }.exceptionOrNull() as? ProviderSettingsException)?.error

    @Test fun `la clave se comprueba, se comparte con la web y queda para usarla sin conexion`() = runTest {
        val repository = repository()
        repository.setKey(DataProvider.EODHD, " $key ")
        assertEquals(key, cloud.rows.getValue("eodhd").getString("clave"))
        assertEquals("movil", cloud.rows.getValue("eodhd").getString("editado_por"))
        assertEquals(ProviderStatus(null), repository.state.value.statuses[DataProvider.EODHD])
        cloud.offline = true
        assertEquals(key, repository().load()[DataProvider.EODHD].secret?.value)
    }

    @Test fun `una clave rechazada no se guarda y una sin comprobar si`() = runTest {
        market.answer = { _, _ -> throw MarketHttpException(401) }
        assertEquals(ProviderError.INVALID_KEY, errorOf { repository().setKey(DataProvider.EODHD, key) })
        for (text in listOf("", "corta", "con espacios dentro", "ñ".repeat(12), "a".repeat(201)))
            assertEquals(ProviderError.INVALID_KEY, errorOf { repository().setKey(DataProvider.EODHD, text) })
        assertEquals(ProviderError.INVALID_KEY, errorOf { repository().setKey(DataProvider.YAHOO, key) })
        assertTrue(cloud.posts.isEmpty())
        market.answer = { _, _ -> throw MarketHttpException(429) }
        repository().setKey(DataProvider.EODHD, key)
        assertEquals(key, cloud.rows.getValue("eodhd").getString("clave"))
    }

    @Test fun `encender y ordenar no envian la clave y respetan lo que cambio la web`() = runTest {
        val repository = repository()
        repository.setKey(DataProvider.EODHD, key)
        cloud.posts.clear()
        cloud.rows.getValue("eodhd").put("activo", false)
        repository.setOrder(listOf(DataProvider.FRANKFURTER, DataProvider.EODHD))
        assertFalse(cloud.posts.any { it.has("clave") })
        val settings = repository.state.value.settings
        assertFalse(settings[DataProvider.EODHD].active)
        assertEquals(key, settings[DataProvider.EODHD].secret?.value)
        assertEquals(listOf(DataProvider.FRANKFURTER, DataProvider.EODHD), settings.reserves().filter(settings::available))
    }

    @Test fun `gana la edicion mas reciente`() = runTest {
        val repository = repository()
        repository.setActive(DataProvider.MORNINGSTAR, false)
        cloud.rows.getValue("morningstar").put("editado_en", "2099-01-01T00:00Z").put("activo", true)
        assertEquals(ProviderError.CHANGED_ELSEWHERE, errorOf { repository.setActive(DataProvider.MORNINGSTAR, false) })
        assertTrue(repository.state.value.settings[DataProvider.MORNINGSTAR].active)
    }

    @Test fun `quitar la clave y cerrar sesion no dejan rastro`() = runTest {
        val repository = repository()
        repository.setKey(DataProvider.EODHD, key)
        repository.removeKey(DataProvider.EODHD)
        assertTrue(cloud.rows.getValue("eodhd").isNull("clave"))
        assertFalse(store.text.orEmpty().contains(key))
        repository.setKey(DataProvider.EODHD, key)
        repository.clear()
        assertNull(store.text)
        assertNull(repository.state.value.settings[DataProvider.EODHD].secret)
    }

    @Test fun `cerrar sesion no espera a la red y descarta lo que llegue despues`() = runTest {
        val repository = repository()
        repository.setKey(DataProvider.EODHD, key)
        val answer = CompletableDeferred<Unit>().also { cloud.hold = it }
        val reading = launch { repository.load() }
        cloud.held.await()
        repository.clear()
        assertNull(store.text)
        answer.complete(Unit)
        reading.join()
        assertNull(store.text)
        assertNull(repository.state.value.settings[DataProvider.EODHD].secret)
    }

    @Test fun `sin tabla, sin sesion o sin conexion valen los ajustes conocidos`() = runTest {
        cloud.status = 404
        assertEquals(ProviderSettings(), repository().load())
        assertEquals(ProviderError.REJECTED, errorOf { repository().setActive(DataProvider.YAHOO, false) })
        assertEquals(ProviderError.SESSION, errorOf { repository(signedIn = false).setActive(DataProvider.YAHOO, false) })
        cloud.offline = true
        assertEquals(ProviderError.CONNECTION, errorOf { repository().setActive(DataProvider.YAHOO, false) })
        store.text = """[{"proveedor":"yahoo","activo":false,"orden":0,"clave":null},{"proveedor":"otro"},3]"""
        assertFalse(repository().load()[DataProvider.YAHOO].active)
    }

    private suspend fun refresh(repository: PriceProviderRepository): Pair<PriceRefreshResult, String?> {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        return try {
            PriceRefreshRepository({ cloud.client }, db, repository, reserves, market, { now }, EmptyCoroutineContext).refresh() to
                db.syncDao().observePrecios().first().singleOrNull()?.precioEur
        } finally { db.close() }
    }

    @Test fun `la reserva pone al dia un producto atrasado`() = runTest {
        cloud.products = """[{"id":"p","tipo":"accion","fuente":"yahoo","codigo":"ABC.DE","moneda":"EUR","extra":{}}]"""
        market.answer = { provider, _ -> if (provider == DataProvider.EODHD) eodhd("105") else yahoo("2026-12-10", "100") }
        val repository = repository()
        repository.setKey(DataProvider.EODHD, key)
        val (result, price) = refresh(repository)
        assertEquals(PriceRefreshResult(), result)
        assertEquals("105", price)
        assertEquals(listOf("yahoo", "eodhd"), cloud.uploaded.map { it.getString("fuente") })
        assertFalse(cloud.uploaded.any { key in it.toString() })
    }

    @Test fun `con el principal caido la referencia es el ultimo precio compartido`() = runTest {
        cloud.products = """[{"id":"p","tipo":"etf","fuente":"yahoo","codigo":"ABC.DE","moneda":"EUR","extra":{}}]"""
        val repository = repository()
        repository.setKey(DataProvider.EODHD, key)
        cloud.shared = """[{"producto_id":"p","fecha":"2026-12-17","precio":100,"moneda":"EUR"}]"""
        assertEquals("105", refresh(repository).second)
        cloud.shared = "[]"
        assertNull(refresh(repository()).second)
    }

    @Test fun `con el principal apagado y un precio reciente no se pregunta`() = runTest {
        cloud.products = """[{"id":"p","tipo":"etf","fuente":"yahoo","codigo":"ABC.DE","moneda":"EUR","extra":{}}]"""
        val repository = repository()
        repository.setKey(DataProvider.EODHD, key)
        repository.setActive(DataProvider.YAHOO, false)
        market.asked.clear()
        for ((date, asked) in listOf("2026-12-17" to 0, "2026-12-10" to 1)) {
            cloud.shared = """[{"producto_id":"p","fecha":"$date","precio":100,"moneda":"EUR"}]"""
            refresh(repository)
            assertEquals(asked, market.asked.size)
        }
    }

    @Test fun `en peniques o sin la serie de comparacion no se piden reservas`() = runTest {
        val repository = repository()
        repository.setKey(DataProvider.EODHD, key)
        cloud.shared = """[{"producto_id":"p","fecha":"2026-12-10","precio":100,"moneda":"GBP"}]"""
        cloud.products = """[{"id":"p","tipo":"etf","fuente":"yahoo","codigo":"ABC","moneda":"GBp","extra":{}}]"""
        market.asked.clear()
        refresh(repository)
        cloud.products = """[{"id":"p","tipo":"etf","fuente":"yahoo","codigo":"ABC.DE","moneda":"EUR","extra":{"respaldo":"XYZ"}}]"""
        market.answer = { _, url -> if ("ABC.DE" in url) yahoo(today, "100") else throw IOException("sin red") }
        assertEquals(1, refresh(repository).first.failedProducts)
        assertFalse(DataProvider.EODHD in market.asked)
    }

    @Test fun `el cambio de divisa se completa con Frankfurter`() = runTest {
        cloud.products = """[{"id":"p","tipo":"accion","fuente":"yahoo","codigo":"ABC","moneda":"USD","extra":{}}]"""
        market.answer = { provider, url -> when {
            provider == DataProvider.FRANKFURTER -> """{"rates":{"$today":{"EUR":0.9}}}"""
            "USDEUR" in url -> yahoo("2026-12-10", "0.92")
            else -> yahoo(today, "100")
        } }
        assertEquals("90.0", refresh(repository()).second)
        assertEquals(setOf("0.92", "0.9"), cloud.uploaded.filter { it.has("tipo") }.map { it.get("tipo").toString() }.toSet())
    }

    @Test fun `un proveedor apagado no se consulta y al dia no se piden reservas`() = runTest {
        cloud.products = """[{"id":"p","tipo":"accion","fuente":"yahoo","codigo":"ABC.DE","moneda":"EUR","extra":{}}]"""
        market.answer = { provider, _ -> if (provider == DataProvider.EODHD) eodhd("105") else yahoo(today, "100") }
        val repository = repository()
        repository.setKey(DataProvider.EODHD, key)
        market.asked.clear()
        assertEquals("100", refresh(repository).second)
        assertEquals(listOf(DataProvider.YAHOO), market.asked)
        repository.setActive(DataProvider.YAHOO, false)
        repository.setActive(DataProvider.EODHD, false)
        market.asked.clear()
        refresh(repository)
        assertTrue(market.asked.isEmpty())
    }
}
