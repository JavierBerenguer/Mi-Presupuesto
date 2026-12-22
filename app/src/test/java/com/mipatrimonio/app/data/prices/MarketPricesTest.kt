package com.mipatrimonio.app.data.prices

import java.math.BigDecimal
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MarketPricesTest {
    private val friday = LocalDate.parse("2026-12-18")

    @Test fun `Yahoo ignora cierre nulo y granularidad mensual`() {
        val body = """{"chart":{"result":[{"meta":{"dataGranularity":"1d"},"timestamp":[1797552000,1797638400],"indicators":{"quote":[{"close":[12.5,null]}]}}]}}"""
        assertEquals(mapOf(friday to BigDecimal("12.5")), parseYahoo(body, ZoneOffset.UTC))
        assertTrue(parseYahoo(body.replace("\"1d\"", "\"1mo\""), ZoneOffset.UTC).isEmpty())
    }

    @Test fun `lector rechaza HTML y JSON inesperado`() {
        assertThrows(Exception::class.java) { parseYahoo("<html>error</html>") }
        assertThrows(Exception::class.java) { parseCoinGecko("{}") }
    }

    @Test fun `Morningstar mueve el domingo al viernes sin pisar el viernes`() {
        val sundayMillis = LocalDate.parse("2026-12-20").atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val fridayMillis = friday.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        assertEquals(BigDecimal("10"), parseMorningstar("[[$sundayMillis,10]]")[friday])
        assertEquals(BigDecimal("11"), parseMorningstar("[[$fridayMillis,11],[$sundayMillis,10]]")[friday])
    }

    @Test fun `CoinGecko usa UTC y descarta importes invalidos`() {
        val millis = friday.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        assertEquals(mapOf(friday to BigDecimal("42")), parseCoinGecko("""{"prices":[[$millis,42],[$millis,0]]}"""))
    }

    @Test fun `combina VL con umbral exacto y huecos`() {
        val next = friday.plusDays(3)
        fun combine(morningstar: Map<LocalDate, BigDecimal>, yahoo: Map<LocalDate, BigDecimal>) =
            combineSeries(PriceSource.MORNINGSTAR, morningstar, listOf(SeriesKey(PriceSource.YAHOO, "0PABC.F") to yahoo))
        assertEquals(SourcedPrice(BigDecimal("1.2345"), "yahoo"), combine(mapOf(friday to BigDecimal("1.234")), mapOf(friday to BigDecimal("1.2345")))[friday])
        assertEquals(SourcedPrice(BigDecimal("1.234"), "morningstar"), combine(mapOf(friday to BigDecimal("1.234")), mapOf(friday to BigDecimal("1.235"), next to BigDecimal("2")))[friday])
        assertEquals(SourcedPrice(BigDecimal("2"), "yahoo"), combine(emptyMap(), mapOf(next to BigDecimal("2")))[next])
    }

    @Test fun `alternativas respetan orden y solo rellenan huecos del principal`() {
        val next = friday.plusDays(3)
        val later = next.plusDays(1)
        val combined = combineSeries(
            PriceSource.YAHOO, mapOf(friday to BigDecimal("10")),
            listOf(
                SeriesKey(PriceSource.YAHOO, "FIRST") to mapOf(friday to BigDecimal("20"), next to BigDecimal("21")),
                SeriesKey(PriceSource.YAHOO, "SECOND") to mapOf(next to BigDecimal("30"), later to BigDecimal("31")),
            ),
        )
        assertEquals(BigDecimal("10"), combined[friday]?.price)
        assertEquals(BigDecimal("21"), combined[next]?.price)
        assertEquals(BigDecimal("31"), combined[later]?.price)

        val morningstar = combineSeries(
            PriceSource.MORNINGSTAR, mapOf(friday to BigDecimal("10")),
            listOf(
                SeriesKey(PriceSource.YAHOO, "FIRST") to emptyMap(),
                SeriesKey(PriceSource.YAHOO, "SECOND") to mapOf(friday to BigDecimal("10.0001")),
            ),
        )
        assertEquals(SourcedPrice(BigDecimal("10.0001"), "yahoo"), morningstar[friday])
    }

    @Test fun `respaldo prevalece si difiere mas del tres por ciento`() {
        val product = MarketProduct("id", PriceSource.YAHOO, "A", "USD", "B", "EUR")
        val rates = mapOf("USD" to mapOf(friday to BigDecimal("0.9")))
        val principal = mapOf(friday to SourcedPrice(BigDecimal("100"), "yahoo"))
        assertEquals(BigDecimal("120"), acceptedQuotes(principal, mapOf(friday to BigDecimal("120")), product, rates).lastOrNull()?.price)
        assertEquals("EUR", acceptedQuotes(principal, mapOf(friday to BigDecimal("120")), product, rates).lastOrNull()?.currency)
        assertEquals(BigDecimal("100"), acceptedQuotes(principal, mapOf(friday to BigDecimal("120")), product, emptyMap()).lastOrNull()?.price)
    }

    @Test fun `salto aislado se descarta y peniques se guardan en GBP`() {
        val product = MarketProduct("id", PriceSource.YAHOO, "A", "GBp", "B", "GBX")
        val next = friday.plusDays(3)
        val quote = acceptedQuotes(
            mapOf(friday to SourcedPrice(BigDecimal("100"), "yahoo"), next to SourcedPrice(BigDecimal("150"), "yahoo")),
            mapOf(friday to BigDecimal("100")), product,
            mapOf("GBP" to mapOf(friday to BigDecimal("1.2"), next to BigDecimal("1.2"))),
        ).lastOrNull()
        assertEquals(friday, quote?.date)
        assertEquals(BigDecimal("1.00"), quote?.price)
        assertEquals("GBP", quote?.currency)
        assertTrue(acceptedQuotes(emptyMap(), emptyMap(), product, emptyMap()).isEmpty())
    }
}
