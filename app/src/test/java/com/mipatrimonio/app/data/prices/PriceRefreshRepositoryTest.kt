package com.mipatrimonio.app.data.prices

import com.mipatrimonio.app.data.sync.SessionStore
import com.mipatrimonio.app.data.sync.SyncAuthClient
import com.mipatrimonio.app.data.sync.SyncHttpRequest
import com.mipatrimonio.app.data.sync.SyncHttpResponse
import com.mipatrimonio.app.data.sync.SyncTransport
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PriceRefreshRepositoryTest {
    private val fixedNow = Instant.parse("2026-12-22T12:00:00Z")

    @Test fun `sin sesion no hace peticiones`() = runTest {
        var calls = 0
        val auth = SyncAuthClient(SyncTransport { calls++; error("No debe llamar") }, MemorySession(null))
        val result = PriceRefreshRepository({ auth }, MarketHttp { calls++; error("No debe llamar") }, { fixedNow }).refresh()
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
        val result = PriceRefreshRepository({ auth }, MarketHttp { marketCalls++; "" }, { fixedNow }).refresh()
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
        val repository = PriceRefreshRepository({ auth }, market, { fixedNow })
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

    private fun yahooBody(price: String): String = """{"chart":{"result":[{"meta":{"dataGranularity":"1d"},"timestamp":[1797552000],"indicators":{"quote":[{"close":[$price]}]}}]}}"""

    private class MemorySession(private var token: String?) : SessionStore {
        override suspend fun readRefreshToken() = token
        override suspend fun writeRefreshToken(token: String) { this.token = token }
        override suspend fun clear() { token = null }
    }
}
