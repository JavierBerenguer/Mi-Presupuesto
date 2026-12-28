package com.mipatrimonio.app.data.sync

import com.mipatrimonio.app.data.db.SyncMovimientoEntity
import com.mipatrimonio.app.data.db.SyncPrecioEntity
import com.mipatrimonio.app.data.db.SyncProductoEntity
import java.io.File
import java.math.BigDecimal
import java.time.LocalDate
import kotlin.math.abs
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Suma las operaciones a un resumen antiguo de la web y lo compara con el que publica la web con ellas ya hechas.
 * Los casos inventados salen de la web; con OPERACIONES_WEB_REAL se comprueba además un archivo fuera de Git.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OperacionesFrenteWebTest {
    @Test fun `los casos inventados coinciden con la web`() =
        compare(checkNotNull(javaClass.classLoader?.getResource("casos_operaciones_web.json")).readText())

    @Test fun `los datos reales coinciden con la web`() {
        val path = System.getenv("OPERACIONES_WEB_REAL")
        assumeTrue("Sin OPERACIONES_WEB_REAL", !path.isNullOrBlank())
        compare(File(path!!).readText())
    }

    private fun compare(json: String) {
        val root = JSONObject(json)
        val products = root.getJSONArray("productos").rows().map { product(it) }
        val accounts = root.getJSONObject("cuentas").let { json -> json.keys().asSequence().associateWith { json.getString(it) } }
        val problems = mutableListOf<String>()
        root.getJSONArray("casos").rows().forEach { case ->
            val name = case.getString("nombre")
            val before = summary(case.getJSONObject("antes"))
            val expected = summary(case.getJSONObject("despues"))
            val valued = case.getJSONObject("valoraciones").let { dates ->
                dates.keys().asSequence().associateWith { LocalDate.parse(dates.getString(it)) }
            }
            // Un producto que aún no estaba publicado toma el precio del catálogo del móvil.
            val known = before.products.mapTo(mutableSetOf()) { it.id }
            val prices = expected.products.filter { it.id !in known }.mapNotNull { row ->
                row.price?.let { SyncPrecioEntity(row.id, "2026-12-15", it.toPlainString(), "", "2026-12-15T00:00:00Z") }
            }
            val market = PortfolioMarket(products, prices, emptyList(), valuedOn = valued)
            val actual = applyMovements(before, movements(case.getJSONArray("base")), movements(case.getJSONArray("ahora")),
                market, accounts) { date, product -> "$date $product" }
            problems += differences(name, expected, actual)
            expected.portfolios.forEach { part ->
                val mine = actual.portfolios.firstOrNull { it.name.equals(part.name, true) }?.summary
                if (mine == null) problems += "$name · ${part.name}: falta la cartera"
                else problems += differences("$name · ${part.name}", part.summary, mine)
            }
            actual.portfolios.filter { mine -> expected.portfolios.none { it.name.equals(mine.name, true) } }
                .filter { it.summary.total.valueMinor != 0L }.forEach { problems += "$name · ${it.name}: sobra la cartera" }
            if (actual.portfolios.isNotEmpty()) {
                // Las deudas cuentan en el total, pero no son de ninguna cartera.
                val outside = expected.total.valueMinor - expected.portfolios.sumOf { it.summary.total.valueMinor }
                assertEquals(name, actual.total.valueMinor - outside, actual.portfolios.sumOf { it.summary.total.valueMinor })
            }
        }
        assertEquals(problems.joinToString("\n"), 0, problems.size)
    }

    private fun differences(name: String, expected: PortfolioSummary, actual: PortfolioSummary): List<String> = buildList {
        fun money(what: String, web: Long, app: Long, tolerance: Long) {
            if (abs(web - app) > tolerance) add("$name · $what: web $web, app $app")
        }
        // Un céntimo de redondeo por producto en los totales; el precio publicado lleva cuatro decimales.
        val many = expected.products.size.toLong() * 2
        money("valor", expected.total.valueMinor, actual.total.valueMinor, many)
        money("aportado", expected.total.contributedMinor, actual.total.contributedMinor, many)
        money("ganancia", expected.total.gainMinor, actual.total.gainMinor, many)
        money("realizado", expected.total.realizedMinor, actual.total.realizedMinor, many)
        val mine = actual.products.associateBy { it.id }
        val listed = expected.products.mapTo(mutableSetOf()) { it.id }
        actual.products.filter { it.id !in listed && it.valueMinor != 0L }.forEach { add("$name · ${it.id}: sobra") }
        expected.products.forEach { web ->
            val app = mine[web.id]
            if (app == null) { if (web.valueMinor != 0L) add("$name · ${web.id}: falta"); return@forEach }
            money("${web.id} valor", web.valueMinor, app.valueMinor, 2)
            money("${web.id} aportado", web.contributedMinor, app.contributedMinor, 1)
            money("${web.id} ganancia", web.gainMinor, app.gainMinor, 3)
            if ((web.units - app.units).abs() > BigDecimal("0.00001")) add("$name · ${web.id} unidades: web ${web.units}, app ${app.units}")
        }
        val classes = actual.classes.associate { it.name.lowercase() to it.valueMinor }
        expected.classes.forEach { money("clase ${it.name}", it.valueMinor, classes[it.name.lowercase()] ?: 0L, many) }
        val known = expected.classes.mapTo(mutableSetOf()) { it.name.lowercase() }
        actual.classes.filter { it.name.lowercase() !in known }.forEach { money("clase ${it.name}", 0, it.valueMinor, many) }
        if (expected.comparison != null && actual.comparison == null) add("$name · falta la comparación")
        val flows = { summary: PortfolioSummary -> summary.comparison?.flows.orEmpty().sumOf { it.amount }.movePointRight(2).toLong() }
        if (expected.comparison != null && actual.comparison != null) money("flujos", flows(expected), flows(actual), many)
        expected.history?.lastOrNull()?.let { money("último punto", it.investmentMinor, actual.history!!.last().investmentMinor, many) }
    }

    private fun summary(json: JSONObject) = (PortfolioSummaryParser.parse(json.toString()) as PortfolioSummaryResult.Success).summary

    private fun product(row: JSONObject) = SyncProductoEntity(
        row.getString("id"), "p", row.getString("nombre"), row.nullableString("corto"), row.getString("tipo"), "EUR", null, null,
        "2026-01-01T00:00:00Z", row.nullableString("fuente"), row.nullableString("clase"), row.nullableString("entidad"),
    )

    private fun movements(rows: JSONArray) = rows.rows().map { row ->
        SyncMovimientoEntity(
            row.getString("id"), "p", row.getString("producto"), LocalDate.parse(row.getString("fecha")).toEpochDay(), row.getString("tipo"),
            row.getString("unidades"), row.getLong("importe"), if (row.isNull("comision")) null else row.getLong("comision"),
            row.nullableString("cuenta"), row.getString("origen"), null, null, "2026-01-01T00:00:00Z",
            row.nullableString("destino"), row.nullableString("unidadesDestino"),
        )
    }

    private fun JSONArray.rows() = List(length()) { getJSONObject(it) }
}
