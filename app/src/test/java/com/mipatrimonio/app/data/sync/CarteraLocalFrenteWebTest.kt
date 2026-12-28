package com.mipatrimonio.app.data.sync

import com.mipatrimonio.app.data.db.SyncCierreEntity
import com.mipatrimonio.app.data.db.SyncMovimientoEntity
import com.mipatrimonio.app.data.db.SyncPrecioEntity
import com.mipatrimonio.app.data.db.SyncProductoEntity
import com.mipatrimonio.app.data.db.SyncValoracionEntity
import com.mipatrimonio.app.domain.model.MoneyMath
import java.io.File
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import kotlin.math.abs
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CarteraLocalFrenteWebTest {
    private val now = Instant.parse("2026-12-15T12:00:00Z")

    @Test fun coincideConLaWeb() =
        comprobar(checkNotNull(javaClass.classLoader?.getResource("casos_cartera_local.json")).readText())

    /** Con datos propios, solo en local: CARTERA_WEB_REAL apunta a la salida de generar_cartera_local.py. */
    @Test fun coincideConLaWebConDatosReales() {
        val path = System.getenv("CARTERA_WEB_REAL")
        assumeTrue(path != null)
        comprobar(File(path!!).readText())
    }

    private fun comprobar(json: String) {
        val cases = JSONArray(json).rows()
        assertTrue(cases.isNotEmpty())
        for (case in cases) {
            val name = case.getString("nombre")
            val accounts = case.getJSONObject("cuentas")
            val prices = case.getJSONObject("precios")
            val market = PortfolioMarket(case.rows("productos").map(::product), prices.keys().asSequence().map { id ->
                val row = prices.getJSONObject(id)
                SyncPrecioEntity(id, row.getString("fecha"), row.getString("precioEur"), "", now.toString())
            }.toList(), emptyList())
            val points = case.rows("valoraciones").map { row ->
                SyncValoracionEntity(row.getString("id"), LOCAL_PROFILE, row.getString("producto"),
                    row.getString("fecha"), row.getLong("valor"), row.text("aportado")?.toLong())
            }
            val actual = localPortfolioSummary(market, case.rows("movimientos").map(::movement), points,
                accounts.keys().asSequence().associateWith { accounts.getString(it) }, { _, _ -> error(name) }, now)
            val web = case.getJSONObject("resumen")
            val total = web.getJSONObject("total")
            val tolerance = web.rows("productos").size.toLong()
            compare(name, total, "valor", actual.total.valueMinor, tolerance)
            compare(name, total, "aportado", actual.total.contributedMinor, tolerance)
            compare(name, total, "ganancia", actual.total.gainMinor, tolerance)
            compare(name, total, "realizado", actual.total.realizedMinor, tolerance)
            compareProducts(name, web, actual)
            val groups = web.optJSONArray("clases") ?: web.optJSONArray("porClase")
            groups?.rows()?.forEach { group ->
                val value = actual.classes.singleOrNull { it.name == group.getString("clase") }?.valueMinor ?: 0L
                compare(name, group, "valor", value, tolerance)
            }
            val parts = web.optJSONArray("carteras")?.rows().orEmpty()
            assertEquals(name, parts.map { it.getString("nombre") }.toSet(), actual.portfolios.map { it.name }.toSet())
            for (part in parts) {
                val broker = part.getString("nombre")
                compareProducts("$name $broker", part, actual.portfolios.single { it.name == broker }.summary)
            }
        }
    }

    @Test fun compraSinUnidadesUsaCierreOAvisa() {
        val product = SyncProductoEntity("p", LOCAL_PROFILE, "Ejemplo", null, "accion", "EUR", null, null, now.toString(), "yahoo")
        val date = LocalDate.of(2026, 12, 14)
        val op = SyncMovimientoEntity("m", LOCAL_PROFILE, "p", date.toEpochDay(), "compra", "0", 10050, 50,
            null, "notificacion", null, null, now.toString())
        val price = SyncPrecioEntity("p", date.toString(), "12", "", now.toString())
        fun summary(closes: List<SyncCierreEntity>) = localPortfolioSummary(
            PortfolioMarket(listOf(product), listOf(price), closes), listOf(op), emptyList(), emptyMap(),
            { day, name -> "$day $name" }, now,
        )
        assertEquals(listOf("$date Ejemplo"), summary(emptyList()).warnings)
        val result = summary(listOf(SyncCierreEntity("p", date.minusDays(1).toString(), "10")))
        assertTrue(result.warnings.isEmpty())
        assertEquals(12000L, result.total.valueMinor)
        assertEquals(10050L, result.total.contributedMinor)
        assertEquals("Renta variable", result.classes.single().name)
        assertEquals(12000L, result.classes.single().valueMinor)
        assertEquals(now, result.localPricesAt)
        assertEquals(mapOf("p" to date), result.localMarketDates)
        assertEquals(0, result.pendingOperations)
        assertTrue(listOf(result.comparison, result.history, result.detail, result.total.irr).all { it == null })
    }

    private fun compareProducts(name: String, web: JSONObject, actual: PortfolioSummary) {
        val rows = web.rows("productos").associateBy { it.getString("id") }
        val products = actual.products.associateBy { it.id }
        for ((id, row) in rows) {
            val item = checkNotNull(products[id]) { "$name $id" }
            compare("$name $id", row, "valor", item.valueMinor)
            compare("$name $id", row, "aportado", item.contributedMinor)
            compare("$name $id", row, "ganancia", item.gainMinor)
            assertTrue("$name $id", (item.units - row.getString("unidades").toBigDecimal()).abs() <= BigDecimal("0.000001"))
        }
        for (id in products.keys - rows.keys) {
            assertEquals("$name $id", 0L, products.getValue(id).valueMinor)
            assertEquals("$name $id", 0L, products.getValue(id).contributedMinor)
        }
    }

    private fun compare(name: String, row: JSONObject, field: String, actual: Long, tolerance: Long = 1L) {
        val expected = MoneyMath.toMinor(row.text(field)?.toBigDecimal() ?: BigDecimal.ZERO, "EUR")
        assertTrue("$name $field web $expected, app $actual", abs(expected - actual) <= tolerance)
    }

    private fun product(row: JSONObject): SyncProductoEntity {
        val extra = row.getJSONObject("extra")
        return SyncProductoEntity(row.getString("id"), LOCAL_PROFILE, row.getString("nombre"), row.text("corto"),
            row.getString("tipo"), row.getString("moneda"), null, null, now.toString(), row.text("fuente"),
            extra.text("clase"), extra.text("entidad"), row.text("codigo"), extra.toString())
    }

    private fun movement(row: JSONObject) = SyncMovimientoEntity(
        row.getString("id"), LOCAL_PROFILE, row.getString("producto"), LocalDate.parse(row.getString("fecha")).toEpochDay(),
        row.getString("tipo"), row.getString("unidades"), row.getLong("importe"), row.text("comision")?.toLong(),
        row.text("cuenta"), row.getString("origen"), null, null, now.toString(), row.text("destino"), row.text("unidadesDestino"),
    )

    private fun JSONObject.text(key: String) = if (isNull(key)) null else getString(key)
    private fun JSONArray.rows() = List(length()) { getJSONObject(it) }
    private fun JSONObject.rows(key: String) = getJSONArray(key).rows()
}
