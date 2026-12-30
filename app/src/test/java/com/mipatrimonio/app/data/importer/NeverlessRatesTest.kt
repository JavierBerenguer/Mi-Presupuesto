package com.mipatrimonio.app.data.importer

import com.mipatrimonio.app.data.prices.MarketHttp
import com.mipatrimonio.app.data.sync.SessionStore
import com.mipatrimonio.app.data.sync.SyncAuthClient
import com.mipatrimonio.app.data.sync.SyncHttpResponse
import com.mipatrimonio.app.data.sync.SyncTransport
import java.io.IOException
import java.math.BigDecimal
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class NeverlessRatesTest {
    private suspend fun ratesFromCloud(
        client: SyncAuthClient, dates: Collection<LocalDate>, market: MarketHttp,
    ): Map<LocalDate, BigDecimal> =
        neverlessRates(cloudRates(client, dates), dates, market).values

    private val date = LocalDate.of(2026, 12, 14)

    @Test fun `sin intereses no consulta la nube ni el mercado`() = runTest {
        val auth = client { throw AssertionError() }
        assertTrue(ratesFromCloud(auth, emptyList(), MarketHttp { throw AssertionError() }).isEmpty())
    }

    @Test fun `usa el ultimo cambio de la nube hasta el sexto dia sin adelantar el siguiente`() = runTest {
        val auth = client { path ->
            assertTrue(path.contains("moneda=eq.USD"))
            assertTrue(path.contains("fecha=gte.2026-12-08&fecha=lte.2026-12-21"))
            """[{"fecha":"2026-12-14","tipo":"0.918765432109876543"},{"fecha":"2026-12-21","tipo":"0.93"}]"""
        }
        val dates = listOf(date, date.plusDays(6), date.plusDays(7))
        val rates = ratesFromCloud(auth, dates, MarketHttp { throw IOException() })
        assertEquals(BigDecimal("0.918765432109876543"), rates.neverlessRateOn(date.plusDays(6)))
        assertEquals(BigDecimal("0.93"), rates.neverlessRateOn(date.plusDays(7)))
    }

    @Test fun `el fin de semana descarga el viernes si solo hay un cambio mas antiguo`() = runTest {
        val auth = client { """[{"fecha":"2026-12-17","tipo":"0.92"}]""" }
        val friday = date.plusDays(4)
        val time = friday.atTime(12, 0).atZone(ZoneId.systemDefault()).toEpochSecond()
        for (day in listOf(friday.plusDays(1), friday.plusDays(2))) {
            val rates = ratesFromCloud(auth, listOf(day), MarketHttp {
                """{"chart":{"result":[{"timestamp":[$time],"indicators":{"quote":[{"close":[0.95]}]}}]}}"""
            })
            assertEquals(BigDecimal("0.95"), rates.neverlessRateOn(day))
        }
    }

    @Test fun `el fin de semana basta el cambio del dia o del viernes`() = runTest {
        val saturday = date.plusDays(5)
        val sunday = date.plusDays(6)
        val noDownload = MarketHttp { throw AssertionError() }
        val friday = client { """[{"fecha":"2026-12-18","tipo":"0.93"}]""" }
        val rates = ratesFromCloud(friday, listOf(saturday, sunday), noDownload)
        assertEquals(BigDecimal("0.93"), rates.neverlessRateOn(saturday))
        assertEquals(BigDecimal("0.93"), rates.neverlessRateOn(sunday))
        val withSaturday = rates + (saturday to BigDecimal("0.96"))
        assertEquals(BigDecimal("0.96"), withSaturday.neverlessRateOn(saturday))
        assertEquals(BigDecimal("0.96"), withSaturday.neverlessRateOn(sunday))
        val exact = client { """[{"fecha":"2026-12-20","tipo":"0.94"}]""" }
        assertEquals(BigDecimal("0.94"), ratesFromCloud(exact, listOf(sunday), noDownload).neverlessRateOn(sunday))
    }

    @Test fun `agrupa huecos contiguos y limita la descarga al periodo necesario`() = runTest {
        val auth = client { """[{"fecha":"2026-12-14","tipo":"0.92"}]""" }
        val urls = mutableListOf<String>()
        val missing = date.plusDays(7)
        val market = MarketHttp { url ->
            urls += url
            val time = missing.atTime(12, 0).atZone(ZoneId.systemDefault()).toEpochSecond()
            """{"chart":{"result":[{"timestamp":[$time],"indicators":{"quote":[{"close":[0.95]}]}}]}}"""
        }
        val rates = ratesFromCloud(auth, listOf(date, missing, missing, missing.plusDays(1)), market)
        val url = urls.single()
        assertTrue(url.contains("USDEUR%3DX", ignoreCase = true))
        assertTrue(url.contains("period1=${date.plusDays(1).atStartOfDay(ZoneOffset.UTC).toEpochSecond()}"))
        assertTrue(url.contains("period2=${missing.plusDays(2).atStartOfDay(ZoneOffset.UTC).toEpochSecond()}"))
        assertEquals(BigDecimal("0.95"), rates.neverlessRateOn(missing.plusDays(1)))
        assertEquals(BigDecimal("0.92"), rates.neverlessRateOn(date))
    }

    @Test fun `sin fuente no sustituye un cambio ausente por uno futuro o antiguo`() = runTest {
        val auth = client { """[{"fecha":"2026-12-14","tipo":"1"},{"fecha":"2026-12-22","tipo":"2"}]""" }
        val missing = date.plusDays(7)
        val rates = ratesFromCloud(auth, listOf(date, missing, date.plusDays(8)), MarketHttp { throw IOException() })
        assertNull(rates.neverlessRateOn(missing))
        assertEquals(BigDecimal.ONE, rates.neverlessRateOn(date))
    }

    @Test fun `un festivo entre semana usa el anterior solo tras intentar la descarga`() = runTest {
        val auth = client { """[{"fecha":"2026-12-14","tipo":"0.92"}]""" }
        var requests = 0
        val holiday = date.plusDays(1)
        val rates = ratesFromCloud(auth, listOf(holiday), MarketHttp {
            requests++
            throw IOException()
        })
        assertEquals(1, requests)
        assertEquals(BigDecimal("0.92"), rates.neverlessRateOn(holiday))
    }

    private fun client(rows: (String) -> String) = SyncAuthClient(
        SyncTransport { request ->
            val path = request.pathAndQuery
            when {
                path.startsWith("/auth/") -> SyncHttpResponse(200, """{"access_token":"a","refresh_token":"b"}""")
                path.contains("offset=0") -> SyncHttpResponse(200, rows(path))
                else -> SyncHttpResponse(200, "[]")
            }
        },
        object : SessionStore {
            override suspend fun readRefreshToken() = "b"
            override suspend fun writeRefreshToken(token: String) = Unit
            override suspend fun clear() = Unit
        },
        now = { 0L },
    )
}
