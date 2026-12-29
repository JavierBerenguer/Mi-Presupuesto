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

    @Test fun coincideConLaWeb() {
        val cases = JSONArray(checkNotNull(javaClass.classLoader?.getResource("casos_cartera_local.json")).readText()).rows()
        assertTrue(cases.any { case ->
            val ids = case.getJSONObject("resumen").rows("carteras").flatMap { part ->
                part.rows("productos").map { it.getString("id") }.toSet()
            }
            ids.distinct().size < ids.size
        })
        comprobar(cases)
    }

    /** Con datos propios, solo en local: CARTERA_WEB_REAL apunta a la salida de generar_cartera_local.py. */
    @Test fun coincideConLaWebConDatosReales() {
        val path = System.getenv("CARTERA_WEB_REAL")
        assumeTrue(path != null)
        comprobar(JSONArray(File(path!!).readText()).rows())
    }

    private fun localPortfolioSummary(
        market: PortfolioMarket, rows: List<SyncMovimientoEntity>, points: List<SyncValoracionEntity>,
        institutions: Map<String, String?>, warning: (LocalDate, String) -> String, time: Instant,
    ): PortfolioSummary {
        val accounts = institutions.map { (id, name) ->
            com.mipatrimonio.app.domain.calc.motor.Producto("cuenta_app:$id", id, "efectivo",
                entidad = name.orEmpty(), cuentaApp = true, cuentaAppId = id)
        }
        val input = LocalEngineInput(market, rows, points, emptyList(), null)
        return (input.summary(LocalDate.ofInstant(time, java.time.ZoneOffset.UTC), time, EngineAccounts(accounts), warning)
            as PortfolioSummaryResult.Success).summary
    }

    private fun comprobar(cases: List<JSONObject>) {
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
                accounts.keys().asSequence().associateWith { accounts.getString(it) }, { _, _ -> error(name) },
                Instant.parse(case.getString("fecha") + "T12:00:00Z"))
            val web = case.getJSONObject("resumen")
            val total = web.getJSONObject("total")
            val tolerance = web.rows("productos").size.toLong()
            compare(name, total, "valor", actual.total.valueMinor, tolerance)
            compare(name, total, "aportado", actual.total.contributedMinor, tolerance)
            compare(name, total, "ganancia", actual.total.gainMinor, tolerance)
            compare(name, total, "realizado", actual.total.realizedMinor, tolerance)
            compareProducts(name, web, actual)
            val groups = web.rows("porClase").filter { it.getString("valor").toBigDecimal().signum() != 0 }
            val classes = actual.classes.filter { it.valueMinor != 0L }.associateBy { it.name }
            assertEquals(name, groups.map { it.getString("clase") }.toSet(), classes.keys)
            for (group in groups) {
                val key = group.getString("clase")
                compare("$name $key", group, "valor", classes.getValue(key).valueMinor, tolerance)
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
        assertTrue("$date Ejemplo" in summary(emptyList()).warnings)
        val annotated = localPortfolioSummary(
            PortfolioMarket(listOf(product.copy(tipo = "ACCION", fuente = "manual")), emptyList(), listOf(
                SyncCierreEntity("p", date.toString(), "10"),
            )), listOf(op.copy(unidades = "inv")), listOf(
                SyncValoracionEntity("v", LOCAL_PROFILE, "p", date.toString(), 13000L, null),
            ), emptyMap(), { _, _ -> error("Falta el cierre") }, now,
        )
        assertEquals("Ejemplo", annotated.products.single().name)
        assertEquals("Renta variable", annotated.classes.single().name)
        assertEquals(13000L, annotated.total.valueMinor)
        val result = summary(listOf(SyncCierreEntity("p", date.minusDays(1).toString(), "10")))
        assertTrue("$date Ejemplo" !in result.warnings)
        assertEquals(12000L, result.total.valueMinor)
        assertEquals(10050L, result.total.contributedMinor)
        assertEquals("Renta variable", result.classes.single().name)
        assertEquals(12000L, result.classes.single().valueMinor)
        assertEquals(now, result.localPricesAt)
        assertEquals(mapOf("p" to date), result.localMarketDates)
        assertEquals(0, result.pendingOperations)
        assertTrue(!result.history.isNullOrEmpty())
        assertTrue(result.detail != null)
    }

    @Test fun dosComprasDelMismoDiaSalenPorIdSeaCualSeaElOrdenDeLasFilas() {
        val product = SyncProductoEntity("p", LOCAL_PROFILE, "Ejemplo", null, "accion", "EUR", null, null, now.toString(), "yahoo")
        fun op(id: String, day: Int, type: String, amount: Long) = SyncMovimientoEntity(
            id, LOCAL_PROFILE, "p", LocalDate.of(2026, 12, day).toEpochDay(), type, "1", amount, null,
            null, "movil", null, null, now.toString(),
        )
        val rows = listOf(op("a", 1, "compra", 1000), op("b", 1, "compra", 3000), op("c", 2, "venta", 2500))
        for (order in listOf(rows, rows.reversed())) {
            val total = localPortfolioSummary(
                PortfolioMarket(listOf(product), emptyList(), emptyList()), order, emptyList(), emptyMap(), { _, _ -> "" }, now,
            ).total
            assertEquals(3000L, total.contributedMinor)
            assertEquals(1500L, total.realizedMinor)
        }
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
