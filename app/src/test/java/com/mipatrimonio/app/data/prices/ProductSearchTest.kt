package com.mipatrimonio.app.data.prices

import com.mipatrimonio.app.data.sync.MemoryTextStore
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ProductSearchTest {
    private val store = MemoryTextStore()
    private val fixedNow = Instant.parse("2026-12-22T12:00:00Z")

    private fun providers(http: MarketHttp) = PriceProviderRepository(
        { throw AssertionError("Acceso a la nube") }, store, ReservePrices(http, MemoryTextStore()), http,
        localOnly = { true }, now = { fixedNow },
    )

    private fun search(http: MarketHttp) = ProductSearch(providers(http), http) { fixedNow }

    private fun chart(currency: String, price: String = "12") =
        """{"chart":{"result":[{"meta":{"currency":"$currency"},"timestamp":[1797552000],"indicators":{"quote":[{"close":[$price]}]}}]}}"""

    @Test fun `distingue la falta de red de una busqueda vacia`() = runTest {
        val missing = search { "{}" }.search("abc")
        assertFalse(missing.offline)
        assertTrue(missing.products.isEmpty())
        val offline = search { throw IOException() }.search("oro")
        assertTrue(offline.offline)
        assertTrue(offline.products.isEmpty())
    }

    @Test fun `402 y 429 señalan el limite del proveedor incluso al verificar el precio`() = runTest {
        for (status in listOf(402, 429)) {
            val http = MarketHttp { url ->
                if (status == 429 && "/search?" in url) """{"quotes":[{"symbol":"A","quoteType":"ETF"}]}"""
                else throw MarketHttpException(status)
            }
            val providers = providers(http)
            val result = ProductSearch(providers, http) { fixedNow }.search("IE00B4L5Y983")
            assertTrue(result.offline)
            assertTrue(result.products.isEmpty())
            assertEquals(ProviderFailure.LIMIT, providers.state.value.statuses[DataProvider.YAHOO]?.failure)
        }
    }

    @Test fun `conserva el simbolo del fondo y ofrece primero la bolsa en euros`() = runTest {
        val result = search { url ->
            assertTrue(url.startsWith("https://query1.finance.yahoo.com/"))
            when {
                "q=IE00B4L5Y983&" in url ->
                    """{"quotes":[{"symbol":"A.L","quoteType":"ETF"},{"symbol":"0P123.F","quoteType":"MUTUALFUND"}]}"""
                "q=A&" in url ->
                    """{"quotes":[{"symbol":"A.L","quoteType":"ETF"},{"symbol":"A.DE","quoteType":"ETF"},{"symbol":"A.PA","quoteType":"ETF"}]}"""
                "/chart/A.DE?" in url -> chart("EUR")
                "/chart/A.PA?" in url -> chart("EUR", "null")
                else -> chart("USD")
            }
        }.search("ie00b4l5y983")
        assertEquals(listOf("A.DE", "A.L", "0P123.F"), result.products.map { it.code })
        assertTrue(result.products.all { it.source == "yahoo" && it.identifier == "IE00B4L5Y983" })
    }

    @Test fun `un ticker exacto tiene prioridad sobre una alternativa en euros`() = runTest {
        val result = search { url ->
            when {
                "/search?query=" in url -> "{}"
                "/search?q=" in url ->
                    """{"quotes":[{"symbol":"A.DE","quoteType":"ETF"},{"symbol":"A","quoteType":"ETF"}]}"""
                "/chart/A?" in url -> chart("USD")
                else -> chart("EUR")
            }
        }.search("a")
        assertEquals(listOf("A", "A.DE"), result.products.map { it.code })
    }

    @Test fun `el atajo del oro requiere un precio comprobado`() = runTest {
        val result = search { url ->
            if ("/chart/" in url) chart("USD") else "{}"
        }.search("oro")
        assertEquals("GC=F", result.products.single().code)
    }

    @Test fun `cripto en euros con identificador de CoinGecko`() = runTest {
        val result = search { url ->
            when {
                "/search?query=" in url -> """{"coins":[{"symbol":"btc","id":"bitcoin","market_cap_rank":1}]}"""
                "/search?q=" in url -> """{"quotes":[{"symbol":"BTC-USD","quoteType":"CRYPTOCURRENCY"}]}"""
                "/chart/BTC-EUR?" in url -> chart("EUR")
                else -> throw AssertionError()
            }
        }.search("btc").products.single()
        assertEquals("bitcoin", result.liveCode)
        assertEquals("BTC-EUR", result.code)
    }

    @Test fun `persiste orden clave y activacion sin nube y omite Yahoo apagado`() = runTest {
        val http = MarketHttp { url ->
            assertTrue(url.startsWith("https://api.coingecko.com/"))
            if ("/search?" in url) """{"coins":[{"symbol":"abc","id":"abc","market_cap_rank":3}]}"""
            else """{"prices":[[1797552000000,1]]}"""
        }
        val providers = providers(http)
        providers.setActive(DataProvider.YAHOO, false)
        providers.setOrder(DataProvider.entries.reversed())
        providers.setKey(DataProvider.COINGECKO, "test-only")
        val restored = this@ProductSearchTest.providers(http).load()
        assertEquals(providers.state.value.settings, restored)
        assertFalse(restored.usable(DataProvider.YAHOO))
        assertEquals("coingecko", search(http).search("oro").products.single().source)
        providers.removeKey(DataProvider.COINGECKO)
        assertEquals(null, this@ProductSearchTest.providers(http).load()[DataProvider.COINGECKO].secret)
    }
}
