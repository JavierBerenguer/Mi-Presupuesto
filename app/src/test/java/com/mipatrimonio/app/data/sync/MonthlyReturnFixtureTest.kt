package com.mipatrimonio.app.data.sync

import com.mipatrimonio.app.data.db.SyncMovimientoEntity
import com.mipatrimonio.app.data.db.SyncProductoEntity
import com.mipatrimonio.app.data.db.SyncValoracionEntity
import com.mipatrimonio.app.domain.model.MoneyMath
import java.time.LocalDate
import java.time.YearMonth
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MonthlyReturnFixtureTest {
    private val today = LocalDate.of(2026, 12, 30)
    private val product = SyncProductoEntity("p", "local", "F", null, "private_equity", "EUR", null, null, "")

    private fun purchase(id: Int, date: String, units: String) = SyncMovimientoEntity(
        id.toString(), "local", "p", LocalDate.parse(date).toEpochDay(), "compra", units,
        10000, null, null, "manual", null, null, "",
    )

    private fun JSONObject.minor(key: String) =
        if (isNull(key)) null else MoneyMath.toMinor(get(key).toString().toBigDecimal(), "EUR")

    @Test fun previaComunConLaWeb() {
        val source = requireNotNull(javaClass.getResourceAsStream("/casos_rendimientos.json"))
        val cases = JSONArray(source.bufferedReader().use { it.readText() })
        assertTrue(cases.length() > 0)
        for (i in 0 until cases.length()) {
            val case = cases.getJSONObject(i)
            val name = case.getString("id")
            val purchases = case.getJSONArray("compras")
            val trades = List(purchases.length()) { index ->
                val row = purchases.getJSONObject(index)
                purchase(index, row.getString("fecha"), row.get("unidades").toString())
            }
            val values = case.getJSONObject("valores")
            val valuations = values.keys().asSequence().map { date ->
                SyncValoracionEntity(date, "local", "p", date, values.minor(date))
            }.toList()
            val extra = JSONObject().put("rendimientos", case.getJSONObject("rendimientos"))
            val rules = MonthlyReturnRules(product.copy(extra = extra.toString()), trades, valuations, today)
            val input = case.getJSONArray("escrito")
            val result = rules.evaluate(YearMonth.parse(input.getString(0)), input.getString(1), input.getString(2))
            val expected = case.getJSONObject("esperado")
            assertEquals(name, expected.minor("valor"), result.total)
            assertEquals(name, expected.minor("estimado"), result.estimate)
            assertEquals(name, if (expected.isNull("vecino")) null else expected.getString("vecino"), result.neighbor?.toString())
            val dates = expected.getJSONArray("sustituye")
            assertEquals(name, List(dates.length()) { dates.getString(it) }.sorted(), result.replaced.map { it.fecha }.sorted())
            if (expected.isNull("valor")) assertTrue(name, result.error.orEmpty().contains("Escribe el total"))
            else assertNull(name, result.error)
        }
    }

    @Test fun muestraEstimacionSoloFueraDelMargen() {
        val rules = MonthlyReturnRules(
            product, listOf(purchase(1, "2026-02-04", "1")),
            listOf(SyncValoracionEntity("v", "local", "p", "2026-05-31", 10000)), today,
        )
        val month = YearMonth.of(2026, 6)
        assertNull(rules.evaluate(month, "1", "101.07").estimate)
        assertEquals(10100L, rules.evaluate(month, "1", "101.08").estimate)
    }
}
