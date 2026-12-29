package com.mipatrimonio.app.data.importer.investments

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.db.SyncCierreEntity
import com.mipatrimonio.app.data.prices.MarketHttp
import com.mipatrimonio.app.data.prices.MarketHttpException
import com.mipatrimonio.app.data.prices.PriceProviderRepository
import com.mipatrimonio.app.data.prices.ProductSearch
import com.mipatrimonio.app.data.prices.ReservePrices
import com.mipatrimonio.app.data.sync.MemoryTextStore
import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LocalImportMarketTest {
    private lateinit var db: AppDatabase
    private val etf = mapOf("id" to "p", "tipo" to "etf", "fuente" to "yahoo", "codigo" to "ABC", "moneda" to "EUR")
    private val body = """{"chart":{"result":[{"meta":{"dataGranularity":"1d"},"timestamp":[1797552000],"indicators":{"quote":[{"close":[12]}]}}]}}"""

    @Before fun setup() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
    }

    @After fun close() = db.close()

    private fun market(http: MarketHttp): LocalImportMarket {
        val providers = PriceProviderRepository({ error("Acceso a la nube") }, MemoryTextStore(),
            ReservePrices(http, MemoryTextStore()), http, localOnly = { true })
        return LocalImportMarket(db.syncDao(), ProductSearch(providers, http), providers, http)
    }

    @Test fun completaLoGuardadoQueEmpiezaTarde() = runTest {
        db.syncDao().upsertCierres(listOf(SyncCierreEntity("p", "2026-12-20", "50"), SyncCierreEntity("otro", "2026-12-19", "1")))
        val prices = market { body }.serie(etf)
        assertEquals(setOf("2026-12-18", "2026-12-20"), prices.keys)
        assertEquals(0, prices.getValue("2026-12-18").compareTo(12.toBigDecimal()))
    }

    @Test fun unFalloDeRedNoEsQueNoHayaPrecioYSePuedeRepetir() = runTest {
        var status: Int? = null
        var online = false
        val market = market { if (online) body else throw status?.let(::MarketHttpException) ?: IOException() }
        for (failure in listOf(null, 429, 503)) {
            status = failure
            assertTrue("$failure", runCatching { market.serie(etf) }.exceptionOrNull() is ImportPricesException)
            assertTrue("$failure", runCatching { market.cambio("USD") }.exceptionOrNull() is ImportPricesException)
        }
        online = true
        assertEquals(setOf("2026-12-18"), market.serie(etf).keys)
        assertTrue(market { throw MarketHttpException(404) }.serie(etf).isEmpty())
    }

    @Test fun siFallaLaFuentePrincipalNoBastaConLaOtra() = runTest {
        val fund = etf + mapOf("tipo" to "fondo", "fuente" to "morningstar", "codigo" to "0P0000ABCD")
        fun http(status: Int) = MarketHttp { url -> if ("yahoo" in url) body else throw MarketHttpException(status) }
        assertTrue(runCatching { market(http(503)).serie(fund) }.exceptionOrNull() is ImportPricesException)
        assertEquals(1, market(http(404)).serie(fund).size)
    }

    @Test fun sinElCambioDelRespaldoNoSeDaPorBuenoNingunPrecio() = runTest {
        val product = etf + mapOf("respaldo" to "XYZ", "respaldoMoneda" to "USD")
        fun http(rate: Boolean) = MarketHttp { url ->
            if ("/chart/ABC" in url || "/chart/XYZ" in url || rate) body else throw MarketHttpException(404)
        }
        assertTrue(market(http(rate = false)).serie(product).isEmpty())
        assertEquals(1, market(http(rate = true)).serie(product).size)
    }
}
