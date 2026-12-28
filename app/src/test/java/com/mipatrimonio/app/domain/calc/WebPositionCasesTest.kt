package com.mipatrimonio.app.domain.calc

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.math.BigDecimal
import java.math.RoundingMode.HALF_EVEN
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WebPositionCasesTest {
    @Test fun reproduceTodosLosCasosDeLaWeb() {
        val cases = JSONArray(requireNotNull(javaClass.getResource("/casos_posiciones.json")).readText())
        require(cases.length() > 0)
        repeat(cases.length()) { index ->
            val case = cases.getJSONObject(index)
            val ids = case.getJSONArray("productos")
            val movements = case.getJSONArray("movimientos")
            val result = calculatePositions(
                List(ids.length()) { ids.getString(it) }.toSet(),
                List(movements.length()) { movements.getJSONObject(it).movement() },
            )
            val expected = case.getJSONObject("esperado")
            assertEquals(expected.keys().asSequence().toSet(), result.keys)
            for ((id, position) in result) {
                val label = case.getString("nombre") + " / " + id
                val p = expected.getJSONObject(id)
                fun checkDecimal(key: String, actual: BigDecimal, scale: Int = 2) {
                    assertEquals("$label / $key", p.getString(key).toBigDecimal().setScale(scale), actual.setScale(scale, HALF_EVEN))
                }
                checkDecimal("unidades", position.unidades, 6)
                checkDecimal("aportado", position.aportado)
                checkDecimal("realizado", position.realizado)
                checkDecimal("costeVendido", position.costeVendido)
                val flows = p.getJSONArray("flujos")
                assertEquals(label, flows.length(), position.flujos.size)
                position.flujos.forEachIndexed { i, (date, amount) ->
                    val flow = flows.getJSONArray(i)
                    assertEquals(label, flow.getString(0), date.toString())
                    assertEquals(label, flow.getString(1).toBigDecimal().setScale(2), amount.setScale(2, HALF_EVEN))
                }
            }
        }
    }

    private fun JSONObject.movement() = PositionMovement(
        id = getString("id"),
        producto = getString("producto"),
        fecha = LocalDate.parse(getString("fecha")),
        tipo = getString("tipo"),
        importe = optString("importe", "0").toBigDecimal(),
        unidades = optString("unidades", "0").toBigDecimal(),
        comision = optString("comision", "0").toBigDecimal(),
        destino = optString("destino").takeIf { it.isNotEmpty() },
        unidadesDestino = optString("unidadesDestino", "0").toBigDecimal(),
    )
}
