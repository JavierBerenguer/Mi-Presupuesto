package com.mipatrimonio.app.data.sync

import com.mipatrimonio.app.domain.model.MoneyMath
import com.mipatrimonio.app.ui.home.toInvestmentSummary
import com.mipatrimonio.app.ui.portfolio.ExposureAxis
import com.mipatrimonio.app.ui.portfolio.PortfolioPeriod
import com.mipatrimonio.app.ui.portfolio.aggregateExposure
import com.mipatrimonio.app.ui.portfolio.buildPortfolioComparison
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
class PortfolioSummaryParserTest {
    @Test fun `excluye cuentas virtuales convierte centimos y recalcula pesos`() {
        val result = PortfolioSummaryParser.parse(JSON) as PortfolioSummaryResult.Success
        assertEquals(12_345L, result.summary.total.valueMinor)
        assertEquals(listOf("p1"), result.summary.products.map { it.id })
        assertEquals("1", result.summary.products.single().weight.stripTrailingZeros().toPlainString())
        assertEquals(12_345L, result.summary.classes.single().valueMinor)
        assertEquals(123L, result.summary.products.single().priceMinor)
    }

    @Test fun `version desconocida e incompleto devuelven error`() {
        assertTrue(PortfolioSummaryParser.parse("{\"version\":2}") is PortfolioSummaryResult.Error)
        assertTrue(PortfolioSummaryParser.parse("{\"version\":1}") is PortfolioSummaryResult.Error)
    }

    @Test fun `parsea serie presente`() {
        val json = JSON.dropLast(1) + ",\"serie\":{\"fechas\":[\"2026-01-01\",\"2026-01-02\"],\"inversion\":[12.5,\"13.75\"]}}"
        val result = PortfolioSummaryParser.parse(json) as PortfolioSummaryResult.Success

        assertEquals(listOf(1_250L, 1_375L), result.summary.history?.map { it.investmentMinor })
    }

    @Test fun `serie ausente vacia o con longitudes distintas se trata como ausente`() {
        val absent = (PortfolioSummaryParser.parse(JSON) as PortfolioSummaryResult.Success).summary
        val empty = (PortfolioSummaryParser.parse(JSON.dropLast(1) + ",\"serie\":{\"fechas\":[],\"inversion\":[]}}") as PortfolioSummaryResult.Success).summary
        val unequal = (PortfolioSummaryParser.parse(JSON.dropLast(1) + ",\"serie\":{\"fechas\":[\"2026-01-01\"],\"inversion\":[]}}") as PortfolioSummaryResult.Success).summary

        assertEquals(null, absent.history)
        assertEquals(null, empty.history)
        assertEquals(null, unequal.history)
    }

    @Test fun `carteras reparten el producto y toman las fechas generales`() {
        val summary = parsed(PORTFOLIOS)
        assertEquals(listOf("Trade Republic", "Neverless"), summary.portfolios.map { it.name })
        val first = summary.portfolios[0].summary
        assertEquals(10_000L, first.total.valueMinor)
        assertEquals(9_000L, first.total.contributedMinor)
        assertEquals(10_000L, first.products.single().valueMinor)
        assertEquals("8", first.products.single().units.toPlainString())
        assertEquals("Fondo", first.products.single().name)
        assertEquals("1", first.products.single().weight.stripTrailingZeros().toPlainString())
        assertEquals(listOf(10_000L), first.history?.map { it.investmentMinor })
        val second = summary.portfolios[1].summary
        assertEquals(0L, second.total.contributedMinor)
        assertTrue(second.products.single().hasUnknownContributed)
        assertEquals(listOf(2_345L), second.history?.map { it.investmentMinor })
        assertEquals(12_345L, summary.total.valueMinor)
        assertEquals("1.234", first.products.single().price?.toPlainString())
    }

    @Test fun `carteras ausentes o ilegibles no impiden ver el total`() {
        assertEquals(emptyList<Portfolio>(), parsed("").portfolios)
        val unknownProduct = PORTFOLIOS.replace("\"id\":\"p1\",\"unidades\":2", "\"id\":\"otro\",\"unidades\":2")
        listOf(",\"carteras\":7", ",\"carteras\":[{}]", unknownProduct).forEach {
            assertEquals(emptyList<Portfolio>(), parsed(it).portfolios)
            assertEquals(12_345L, parsed(it).total.valueMinor)
        }
    }

    @Test fun `resumen antiguo conserva productos y serie sin reparto ni comparacion`() {
        val summary = parsed(PORTFOLIOS)
        assertNull(summary.comparison)
        assertNull(summary.products.single().exposure)
        assertEquals(2, summary.history?.size)
    }

    @Test fun `carteras conservan sus propios flujos y serie comparable con los indices compartidos`() {
        val root = enrichedSummary()
        val summary = parse(root)
        val first = summary.portfolios[0].summary
        val second = summary.portfolios[1].summary
        assertEquals(10_000L, aggregateExposure(first, ExposureAxis.REGION).single().valueMinor)
        assertEquals(2_345L, aggregateExposure(second, ExposureAxis.REGION).single().valueMinor)
        assertEquals("Europa", aggregateExposure(first, ExposureAxis.REGION).single().name)
        assertEquals(listOf("MSCI World", "S&P 500"), summary.comparison?.indices?.map { it.name })
        assertEquals(listOf("0", "120"), summary.comparison?.comparableValues?.map { it.toPlainString() })
        assertEquals(listOf("0", "100"), first.comparison?.comparableValues?.map { it.toPlainString() })
        assertEquals(BigDecimal("-90"), first.comparison?.flows?.single()?.amount)
        assertEquals(summary.comparison?.indices, first.comparison?.indices)
        assertNull(second.comparison)
    }

    @Test fun `con fechas desordenadas no hay comparacion y un indice invalido se omite`() {
        val root = enrichedSummary()
        root.getJSONObject("comparacion").getJSONArray("referencias").getJSONObject(1).put("indice", JSONArray("[100,0]"))
        assertEquals(listOf("MSCI World"), parse(root).comparison?.indices?.map { it.name })
        root.getJSONObject("serie").put("fechas", JSONArray("""["2026-01-02","2026-01-01"]"""))
        assertNull(parse(root).comparison)
    }

    @Test fun `reparto mal formado se omite y deja visible el resto del resumen`() {
        for (invalid in listOf(
            "[]", "{}", EXPOSURE.replace("[[\"España\",1]]", "[[\"España\",0.9]]"),
            EXPOSURE.replace("[[\"España\",1]]", "[[\"España\",-0.1],[\"Italia\",1.1]]"),
            EXPOSURE.replace("[[\"España\",1]]", "[[\"España\",\"1\"]]"),
        )) {
            val root = enrichedSummary()
            val product = root.getJSONArray("productos").getJSONObject(0)
            product.put("reparto", JSONObject("""{"reparto":$invalid}""").get("reparto"))
            val summary = parse(root)
            assertNull(invalid, summary.products.single().exposure)
            assertEquals(12_345L, summary.total.valueMinor)
            assertEquals(2, summary.portfolios.size)
            assertEquals("MSCI World", summary.comparison?.indices?.first()?.name)
        }
    }

    @Test fun `comparacion mal formada se omite y deja visibles el historico y el reparto`() {
        for (invalid in listOf(
            "[]", "{}", """{"nombre":"MSCI World","tuya":[100],"referencia":[null,100]}""",
            """{"nombre":"MSCI World","tuya":[null,"error"],"referencia":[null,100]}""",
            """{"nombre":4,"tuya":[null,100],"referencia":[null,100]}""",
        )) {
            val root = enrichedSummary()
            root.put("comparacion", JSONObject("""{"comparacion":$invalid}""").get("comparacion"))
            val summary = parse(root)
            assertEquals(invalid, emptyList<PortfolioIndex>(), summary.comparison?.indices)
            assertEquals(2, summary.history?.size)
            assertEquals("Europa", aggregateExposure(summary, ExposureAxis.REGION).single().name)
        }
        val root = enrichedSummary()
        root.getJSONObject("serie").put("fechas", JSONArray("""["2026-01-02","2026-01-02"]"""))
        assertNull(parse(root).comparison)
    }

    @Test fun `los repartos publicados coinciden con los casos comunes de la web`() {
        val fixture = exposureFixture()
        val cases = fixture.getJSONArray("casos")
        val products = JSONArray()
        val axes = ExposureAxis.entries.zip(listOf("regiones", "paises", "sectores"))
        for (i in 0 until cases.length()) {
            val case = cases.getJSONObject(i)
            val source = case.getJSONObject("producto")
            val product = JSONObject(JSON).getJSONArray("productos").getJSONObject(0)
                .put("id", source.getString("id"))
                .put("tipo", source.getString("tipoClave"))
                .put("valor", source.get("valor"))
                .put("reparto", case.get("reparto"))
            products.put(product)
            val individual = parse(JSONObject(JSON).put("productos", JSONArray().put(product)))
            for ((axis, key) in axes) {
                val fractions = case.optJSONObject("reparto")?.getJSONArray(key) ?: JSONArray()
                val expected = (0 until fractions.length()).associate { index ->
                    val row = fractions.getJSONArray(index)
                    row.getString(0) to MoneyMath.toMinor(
                        source.get("valor").toString().toBigDecimal() * row.get(1).toString().toBigDecimal(), "EUR",
                    )
                }
                assertAmounts(expected, individual, axis)
            }
        }
        val summary = parse(JSONObject(JSON).put("productos", products))
        for ((axis, key) in axes) {
            val totals = fixture.getJSONObject("total").getJSONObject(key)
            val expected = totals.keys().asSequence().associateWith { MoneyMath.toMinor(totals.get(it).toString().toBigDecimal(), "EUR") }
            assertAmounts(expected, summary, axis)
        }
    }

    @Test fun `el resumen de la web da los mismos euros y porcentajes que la web`() {
        val case = JSONObject(requireNotNull(javaClass.getResource("/resumen_web.json")).readText())
        val summary = parse(case.getJSONObject("resumen"))
        assertEquals(summary, applyMovements(summary, emptyList(), emptyList(),
            PortfolioMarket(emptyList(), emptyList(), emptyList()), emptyMap()) { _, _ -> error("Sin operaciones") })
        val expected = case.getJSONObject("esperado")
        val shown = mapOf("Todas" to summary) + summary.portfolios.associate { it.name to it.summary }
        assertEquals(expected.keys().asSequence().toSet(), shown.keys)
        shown.forEach { (name, portfolio) ->
            val result = requireNotNull(buildPortfolioComparison(portfolio, PortfolioPeriod.TODO))
            val real = listOf(result.gain, result.rates.last(), result.referenceRates.getValue("mundo").last())
            real.forEachIndexed { index, value ->
                assertEquals("$name $index", expected.getJSONArray(name).getDouble(index), requireNotNull(value).toDouble(), 1e-9)
            }
            assertEquals(MoneyMath.toMinor(result.gain, "EUR") to result.rates.last(), portfolio.toInvestmentSummary().let { it.gainMinor to it.returnRate })
        }
    }

    @Test fun `la comparacion guardada de version anterior se ignora`() {
        val root = JSONObject(JSON.dropLast(1) + PORTFOLIOS + "}")
            .put("comparacion", JSONObject("""{"nombre":"MSCI World","tuya":[null,125.5],"referencia":[null,100]}"""))
        assertNull(parse(root).comparison)
    }

    private fun exposureFixture() =
        JSONObject(requireNotNull(javaClass.getResource("/casos_exposicion.json")).readText(Charsets.UTF_8))

    private fun assertAmounts(expected: Map<String, Long>, summary: PortfolioSummary, axis: ExposureAxis) {
        // Lo que la web publica como «Otros» se enseña como «Sin detallar».
        val named = expected.mapKeys { (name, _) -> if (name == "Otros") "Sin detallar" else name }
        val actual = aggregateExposure(summary, axis).associate { it.name to it.valueMinor }
        assertEquals(named.keys, actual.keys)
        named.forEach { (name, minor) -> assertTrue(name, kotlin.math.abs(minor - actual.getValue(name)) <= 1L) }
    }

    private fun enrichedSummary(): JSONObject {
        val root = JSONObject(JSON.dropLast(1) + PORTFOLIOS + "}")
        root.getJSONArray("productos").getJSONObject(0).put("reparto", JSONObject(EXPOSURE))
        root.getJSONArray("carteras").getJSONObject(0)
            .put("flujos", JSONArray("""[["2026-01-02",-90]]"""))
            .put("serieComparable", JSONArray("[0,100]"))
        root.getJSONObject("total").put("flujos", JSONArray("""[["2026-01-02",-100]]"""))
            .put("serieComparable", JSONArray("[0,120]"))
        return root.put("comparacion", JSONObject("""
                {"version":2,"referencias":[
                    {"id":"mundo","nombre":"MSCI World","indice":[100,110]},
                    {"id":"sp500","nombre":"S&P 500","indice":[100,115]},
                    {"id":"6040","nombre":"60/40","indice":[100]}
                ]}
            """.trimIndent()))
    }

    private fun parse(root: JSONObject) = (PortfolioSummaryParser.parse(root.toString()) as PortfolioSummaryResult.Success).summary

    private fun parsed(extra: String) = (PortfolioSummaryParser.parse(JSON.dropLast(1) + extra + "}") as PortfolioSummaryResult.Success).summary

    private companion object {
        const val EXPOSURE = """{"regiones":[["Europa",1]],"paises":[["España",1]],"sectores":[["Salud",1]]}"""
        const val PORTFOLIOS = """,
            "serie":{"fechas":["2026-01-01","2026-01-02"],"inversion":[90,123.45]},
            "carteras":[
              {"nombre":"Trade Republic","valor":100,"aportado":90,"ganancia":10,"rentabilidad":0.1111,"tir":0.1,"realizado":2,
               "porClase":[{"clase":"fondo","valor":100}],"serie":{"inversion":[0,100]},
               "productos":[{"id":"p1","unidades":8,"valor":100,"aportado":90,"ganancia":10}]},
              {"nombre":"Neverless","valor":23.45,"aportado":null,"ganancia":null,"rentabilidad":null,"tir":null,"realizado":0,
               "porClase":[{"clase":"fondo","valor":23.45}],"serie":{"fechas":["2026-01-02"],"inversion":[23.45]},
               "productos":[{"id":"p1","unidades":2,"valor":23.45,"aportado":null,"ganancia":null}]}]"""
        val JSON = """
            {"version":1,"generado":"2026-10-27T10:00:00Z","moneda":"EUR",
             "total":{"valor":173.45,"aportado":100,"ganancia":23.45,"rentabilidad":0.2345,"tir":0.12,"realizado":2},
             "porClase":[{"clase":"fondo","valor":123.45,"peso":0.71},{"clase":"efectivo","valor":50,"peso":0.29}],
             "productos":[
               {"id":"p1","nombre":"Fondo","tipo":"fondo","valor":123.45,"aportado":100,"ganancia":23.45,"rentabilidad":0.2345,"tir":0.12,"unidades":10,"precio":1.234,"peso":0.71},
               {"id":"cuenta_app:a1","nombre":"Cuenta","tipo":"efectivo","valor":50,"aportado":0,"ganancia":0,"rentabilidad":0,"tir":null,"unidades":0,"precio":null,"peso":0.29}
             ],"avisos":[]}
        """.trimIndent()
    }
}
