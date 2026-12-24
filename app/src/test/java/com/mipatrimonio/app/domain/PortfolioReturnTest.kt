package com.mipatrimonio.app.domain

import com.mipatrimonio.app.domain.calc.PortfolioFlow
import com.mipatrimonio.app.domain.calc.portfolioReturn
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.math.BigDecimal
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PortfolioReturnTest {
    @Test fun `coincide con los casos compartidos con la web`() {
        val fixture = requireNotNull(javaClass.getResource("/casos_rentabilidad_cartera.json"))
        val cases = JSONObject(fixture.readText(Charsets.UTF_8)).getJSONArray("casos")
        for (index in 0 until cases.length()) {
            val case = cases.getJSONObject(index)
            val name = case.getString("nombre")
            val dates = case.getJSONArray("fechas").let { dates ->
                List(dates.length()) { LocalDate.parse(dates.getString(it)) }
            }
            val flows = case.getJSONArray("flujos").let { flows ->
                List(flows.length()) {
                    val row = flows.getJSONArray(it)
                    PortfolioFlow(LocalDate.parse(row.getString(0)), row.get(1).toString().toBigDecimal())
                }
            }
            val result = requireNotNull(portfolioReturn(
                dates, case.getJSONArray("serieComparable").decimals(), flows, case.getInt("desde"),
                mapOf("reference" to case.getJSONArray("indice").decimals()),
            ))
            assertEquals(name, dates.drop(case.getInt("inicio")), result.dates)
            assertRates(name, case.getJSONArray("tuya"), result.rates)
            assertRates(name, case.getJSONArray("referencia"), result.referenceRates.getValue("reference"))
        }
    }

    @Test fun `sin flujos no hay rentabilidad y un indice invalido no descarta los demas`() {
        val date = LocalDate.of(2026, 1, 1)
        val dates = listOf(date, date.plusDays(1))
        val values = listOf(BigDecimal(100), BigDecimal(120))
        assertNull(portfolioReturn(dates, values, emptyList()))
        val result = requireNotNull(portfolioReturn(
            dates, values, listOf(PortfolioFlow(date, BigDecimal(-100))),
            indices = mapOf("mundo" to values, "corto" to listOf(BigDecimal.ONE), "cero" to listOf(BigDecimal.ONE, BigDecimal.ZERO)),
        ))
        assertEquals(setOf("mundo"), result.referenceRates.keys)
        assertEquals(BigDecimal("0.2"), result.rates.last())
        assertEquals(0, result.gain.compareTo(BigDecimal(20)))
    }

    private fun JSONArray.decimals() = List(length()) { get(it).toString().toBigDecimal() }

    private fun assertRates(name: String, expected: JSONArray, actual: List<BigDecimal?>) {
        assertEquals(name, expected.length(), actual.size)
        actual.forEachIndexed { index, rate ->
            if (expected.isNull(index)) assertNull(name, rate)
            else {
                val difference = requireNotNull(rate) - expected.get(index).toString().toBigDecimal()
                assertTrue("$name, punto $index: $rate", difference.abs() <= BigDecimal("0.000000000001"))
            }
        }
    }
}
