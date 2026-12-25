package com.mipatrimonio.app.data.prices

import com.mipatrimonio.app.data.sync.MemoryTextStore
import com.mipatrimonio.app.data.sync.PlainTextFile
import java.io.File
import java.io.IOException
import java.math.BigDecimal
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.time.LocalDate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Mismos casos que tests/test_proveedores.py de la web. */
@RunWith(RobolectricTestRunner::class)
class ReservePricesTest {
    private val today = LocalDate.of(2026, 12, 18)
    private val before = LocalDate.of(2026, 12, 10)
    private val hundred = BigDecimal("100")
    private val secret = ProviderSecret("clave-secreta-de-prueba")
    private val eodhd = "[{\"date\":\"$today\",\"close\":105}]"
    private val alpha = "{\"Time Series (Daily)\":{\"$today\":{\"4. close\":\"104\"}}}"

    private class FakeMarket(val answer: (DataProvider) -> String) : MarketHttp {
        val asked = mutableListOf<Pair<DataProvider, String>>()
        override suspend fun get(url: String): String = error("La reserva siempre dice qué proveedor es")
        override suspend fun get(url: String, provider: DataProvider, secret: ProviderSecret?): String {
            asked += provider to url
            return answer(provider)
        }
    }

    private fun settings(vararg providers: DataProvider) = ProviderSettings(
        providers.withIndex().associate { (index, provider) -> provider to ProviderSetting(true, index, secret) },
    )

    private suspend fun ReservePrices.stock(
        code: String, settings: ProviderSettings, day: LocalDate = today, failures: MutableList<ProviderFailure?> = mutableListOf(),
    ) = complete(code, ReserveKind.STOCK, before, hundred, settings, day) { _, failure -> failures += failure }

    @Test fun `simbolos por mercado`() {
        val cases = mapOf("" to (".US" to ""), ".DE" to (".XETRA" to ".DEX"), ".PA" to (".PA" to ".PAR"),
            ".AS" to (".AS" to ".AMS"), ".F" to (".F" to ".FRK")) +
            listOf(".MC", ".BR", ".SW", ".VI", ".LS").associateWith { it to null }
        cases.forEach { (suffix, expected) ->
            assertEquals("ABC" + expected.first, ReserveSource.EODHD.symbol("ABC$suffix", ReserveKind.STOCK))
            assertEquals(expected.second?.let { "ABC$it" }, ReserveSource.ALPHAVANTAGE.symbol("ABC$suffix", ReserveKind.STOCK))
        }
        for (code in listOf("ABC.L", "ABC.MI", "ABC.TO", "USD=X", "ES=F", "^GSPC", "ABC?x=1", "ABC/DEF", "A%2FC", "A\n", "ÁBC")) {
            assertNull(code, ReserveSource.EODHD.symbol(code, ReserveKind.STOCK))
            assertNull(code, ReserveSource.ALPHAVANTAGE.symbol(code, ReserveKind.STOCK))
        }
        assertEquals("USD", ReserveSource.FRANKFURTER.symbol("USDEUR=X", ReserveKind.CURRENCY))
        assertNull(ReserveSource.FRANKFURTER.symbol("ABC", ReserveKind.STOCK))
    }

    @Test fun `cinco dias laborables y filtro del quince por ciento`() {
        val monday = LocalDate.of(2026, 12, 21)
        assertFalse(isStale(LocalDate.of(2026, 12, 15), monday))
        assertTrue(isStale(LocalDate.of(2026, 12, 14), monday))
        val candidates = mapOf("2026-12-10" to "95", "2026-12-11" to "115.01", "2026-12-12" to "110",
            "2026-12-17" to "115", "2026-12-18" to "114", "2026-12-21" to "116")
            .map { (date, price) -> LocalDate.parse(date) to BigDecimal(price) }.toMap()
        assertEquals(
            mapOf(LocalDate.of(2026, 12, 17) to SourcedPrice(BigDecimal("115"), "eodhd"), today to SourcedPrice(BigDecimal("114"), "eodhd")),
            filterReserve(before, hundred, listOf(DataProvider.EODHD to candidates), today),
        )
    }

    @Test fun `la primera que pone al dia el precio evita preguntar a la siguiente`() = runTest {
        val market = FakeMarket { if (it == DataProvider.EODHD) eodhd else alpha }
        val found = ReservePrices(market, MemoryTextStore()).stock("ABC.DE", settings(DataProvider.EODHD, DataProvider.ALPHAVANTAGE))
        assertEquals(mapOf(today to SourcedPrice(BigDecimal("105"), "eodhd")), found)
        assertEquals(listOf(DataProvider.EODHD), market.asked.map { it.first })
        assertTrue(market.asked.single().second.startsWith("https://eodhd.com/api/eod/ABC.XETRA?"))
    }

    @Test fun `si la primera no da un cierre valido se pregunta a la siguiente`() = runTest {
        val market = FakeMarket { if (it == DataProvider.EODHD) "[{\"date\":\"$today\",\"close\":500}]" else alpha }
        val found = ReservePrices(market, MemoryTextStore()).stock("ABC.DE", settings(DataProvider.EODHD, DataProvider.ALPHAVANTAGE))
        assertEquals("alphavantage", found.getValue(today).source)
        assertEquals(2, market.asked.size)
    }

    @Test fun `apagada o sin clave no se consulta`() = runTest {
        val market = FakeMarket { eodhd }
        val reserves = ReservePrices(market, MemoryTextStore())
        assertTrue(reserves.stock("ABC", ProviderSettings()).isEmpty())
        val off = ProviderSettings(mapOf(DataProvider.EODHD to ProviderSetting(false, 0, secret)))
        assertTrue(reserves.stock("ABC", off).isEmpty())
        assertTrue(market.asked.isEmpty())
    }

    @Test fun `una consulta por simbolo y dia, y el resultado se reutiliza`() = runTest {
        val market = FakeMarket { eodhd }
        val log = MemoryTextStore()
        val first = ReservePrices(market, log).stock("ABC", settings(DataProvider.EODHD))
        assertEquals(first, ReservePrices(market, log).stock("ABC", settings(DataProvider.EODHD)))
        assertEquals(1, market.asked.size)
        ReservePrices(market, log).stock("ABC", settings(DataProvider.EODHD), today.plusDays(1))
        assertEquals(2, market.asked.size)
    }

    @Test fun `limites diarios resisten los fallos de conexion`() = runTest {
        for ((provider, limit) in listOf(DataProvider.EODHD to 20, DataProvider.ALPHAVANTAGE to 25)) {
            val market = FakeMarket { throw IOException("sin red") }
            val failures = mutableListOf<ProviderFailure?>()
            val reserves = ReservePrices(market, MemoryTextStore())
            repeat(limit + 1) { reserves.stock("ABC", settings(provider), failures = failures) }
            assertEquals(limit, market.asked.size)
            assertEquals(List(limit) { ProviderFailure.NETWORK } + ProviderFailure.LIMIT, failures)
        }
    }

    @Test fun `un 402 agota el dia y un 429 no`() = runTest {
        for ((status, calls) in listOf(402 to 1, 429 to 3)) {
            val market = FakeMarket { throw MarketHttpException(status) }
            val reserves = ReservePrices(market, MemoryTextStore())
            listOf("ABC", "DEF", "GHI").forEach { reserves.stock(it, settings(DataProvider.EODHD)) }
            assertEquals(calls, market.asked.size)
        }
    }

    @Test fun `sin poder anotar la consulta no se pregunta y un registro danado empieza de cero`() = runTest {
        val market = FakeMarket { eodhd }
        assertTrue(ReservePrices(market, MemoryTextStore(broken = true)).stock("ABC", settings(DataProvider.EODHD)).isEmpty())
        assertTrue(market.asked.isEmpty())
        for (text in listOf("{\"dia\":", "[]", "", "{\"dia\":\"$today\",\"series\":3}")) {
            assertEquals(1, ReservePrices(market, MemoryTextStore(text)).stock("ABC", settings(DataProvider.EODHD)).size)
        }
    }

    @Test fun `una consulta cortada a mitad cuenta, pero se puede repetir hoy`() = runTest {
        val entered = CompletableDeferred<Unit>()
        val log = MemoryTextStore()
        val held = object : MarketHttp {
            override suspend fun get(url: String): String { entered.complete(Unit); awaitCancellation() }
        }
        val job = launch { ReservePrices(held, log).stock("ABC", settings(DataProvider.EODHD)) }
        entered.await()
        job.cancel()
        job.join()
        assertEquals(1, JSONObject(log.text!!).getJSONObject("consultas").getInt("eodhd"))
        assertEquals(1, ReservePrices(FakeMarket { eodhd }, log).stock("ABC", settings(DataProvider.EODHD)).size)
    }

    @Test fun `con el precio de hoy no se pregunta`() = runTest {
        val market = FakeMarket { eodhd }
        val found = ReservePrices(market, MemoryTextStore()).complete("ABC", ReserveKind.STOCK, today, hundred, settings(DataProvider.EODHD), today) { _, _ -> }
        assertTrue(found.isEmpty() && market.asked.isEmpty())
    }

    @Test fun `al cerrar sesion solo queda la cuenta de consultas`() = runTest {
        val log = MemoryTextStore()
        val reserves = ReservePrices(FakeMarket { eodhd }, log)
        reserves.stock("ABC", settings(DataProvider.EODHD))
        reserves.clear()
        assertFalse("ABC" in log.text!!)
        assertEquals(1, JSONObject(log.text!!).getJSONObject("consultas").getInt("eodhd"))
    }

    @Test fun `el registro en archivo se sustituye`() {
        val file = File.createTempFile("consultas", ".json")
        try {
            PlainTextFile(file).write("uno")
            PlainTextFile(file).write("dos")
            assertEquals("dos", PlainTextFile(file).read())
        } finally { file.delete() }
    }

    @Test fun `los avisos con respuesta correcta se entienden`() {
        assertEquals(ProviderFailure.LIMIT, failureOf("{\"Information\":\"standard API rate limit is 25 requests per day\"}"))
        assertEquals(ProviderFailure.KEY, failureOf("{\"Error Message\":\"the parameter apikey is invalid or missing\"}"))
        assertEquals(ProviderFailure.NO_DATA, failureOf("{\"Error Message\":\"Invalid API call\"}"))
        assertEquals(ProviderFailure.NO_DATA, failureOf("[]"))
        assertEquals(ProviderFailure.REFUSED, failureOf("<WebServiceException>Authorization failed</WebServiceException>"))
    }

    @Test fun `la clave solo viaja a su proveedor y no sale en ningun texto`() = runTest {
        val opened = mutableListOf<URI>()
        val headers = mutableMapOf<String, String>()
        val http = RestrictedMarketHttp { uri ->
            opened += uri
            object : HttpURLConnection(URL(uri.toString())) {
                override fun connect() = Unit
                override fun disconnect() = Unit
                override fun usingProxy() = false
                override fun setRequestProperty(key: String, value: String) { headers[key] = value }
                override fun getResponseCode(): Int = throw IOException("fallo en $uri")
            }
        }
        suspend fun fails(url: String, provider: DataProvider): Throwable =
            runCatching { http.get(url, provider, secret) }.exceptionOrNull()!!

        val texts = listOf(
            fails("https://eodhd.com/api/eod/A?fmt=json", DataProvider.EODHD),
            fails("https://www.alphavantage.co/query?symbol=A", DataProvider.ALPHAVANTAGE),
            fails("https://api.coingecko.com/api/v3/coins/bitcoin", DataProvider.COINGECKO),
        ).map { it.stackTraceToString() }
        assertEquals("fmt=json&api_token=${secret.value}", opened[0].query)
        assertEquals("symbol=A&apikey=${secret.value}", opened[1].query)
        assertNull(opened[2].query)
        assertEquals(secret.value, headers["x-cg-demo-api-key"])
        opened.clear()
        for (url in listOf("https://query1.finance.yahoo.com/a?b=c", "https://eodhd.com.evil.com/a?b=c", "http://eodhd.com/a?b=c")) {
            assertTrue(fails(url, DataProvider.EODHD) is IllegalArgumentException)
        }
        assertTrue(fails("https://query1.finance.yahoo.com/a?b=c", DataProvider.YAHOO) is IllegalArgumentException)
        assertTrue(opened.isEmpty())
        val all = texts + settings(DataProvider.EODHD).toString() + ProvidersState(settings(DataProvider.EODHD)).toString()
        assertFalse(all.any { secret.value in it })
    }
}
