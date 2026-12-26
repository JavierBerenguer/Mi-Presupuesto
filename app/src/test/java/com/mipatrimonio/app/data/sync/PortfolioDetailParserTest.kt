package com.mipatrimonio.app.data.sync

import com.mipatrimonio.app.domain.model.Currencies
import com.mipatrimonio.app.domain.model.MoneyMath
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.YearMonth

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PortfolioDetailParserTest {
    @Test
    fun `lee todos los bloques publicados y conserva importes y tasas`() {
        val root = approvedSummary()
        val published = root.getJSONObject("detalle")
        val detail = requireNotNull(parse(root).detail)

        assertEquals(LocalDate.parse(published.getString("fecha")), detail.date)
        assertEquals(published.getJSONObject("nombres").length(), detail.names.size)
        assertEquals(published.minor("patrimonio"), detail.netWorthMinor)
        val month = published.getJSONArray("mes").getJSONObject(0)
        val firstMonth = requireNotNull(detail.months).first()
        assertEquals(YearMonth.parse(month.getString("mes")), firstMonth.month)
        assertEquals(month.minor("ahorro"), firstMonth.savingsMinor)
        assertEquals(month.minor("mercado"), firstMonth.marketMinor)
        assertEquals(month.get("rentabilidad").toString().toBigDecimal(), firstMonth.returnRate)
        assertEquals(month.getJSONArray("componentes").length(), firstMonth.components.size)

        val fund = requireNotNull(detail.fund)
        assertEquals(published.getJSONObject("fondo").minor("liquidez"), fund.liquidityMinor)
        assertEquals(EmergencyFundMode.AMOUNT, fund.goal?.mode)
        assertNull(fund.goal?.months)
        assertEquals(published.getJSONArray("hitos").length(), requireNotNull(detail.milestones).size)
        assertEquals(published.getJSONObject("proyeccion").minor("valor"), requireNotNull(detail.projection).valueMinor)

        val contributions = requireNotNull(detail.contributions)
        assertEquals(published.getJSONObject("aportaciones").getJSONArray("meses").length(), contributions.months.size)
        assertTrue(contributions.entries.any { it.valueMinor == null })
        val annual = requireNotNull(detail.annualReturns)
        assertEquals(published.getJSONObject("anual").getJSONArray("anos").length(), annual.years.size)
        assertTrue(annual.products.isNotEmpty())
        assertTrue(requireNotNull(detail.indexComparison).risks.isNotEmpty())
        assertEquals(published.getJSONObject("dividendos").minor("total"), requireNotNull(detail.dividends).totalMinor)
        assertEquals(published.getJSONObject("comisiones").minor("anual"), requireNotNull(detail.fees).annualMinor)
        assertEquals(published.getJSONObject("reparto").minor("total"), requireNotNull(detail.allocation).totalMinor)
    }

    @Test
    fun `un resumen antiguo y una version desconocida conservan el resumen base`() {
        val root = approvedSummary()
        val original = parse(root)
        val detail = root.getJSONObject("detalle")
        root.remove("detalle")
        assertEquals(original.copy(detail = null), parse(root))

        detail.put("version", 2)
        root.put("detalle", detail)
        assertEquals(original.copy(detail = null), parse(root))
        detail.put("version", 1.5)
        assertEquals(original.copy(detail = null), parse(root))
    }

    @Test
    fun `un bloque incompleto o de tipo incorrecto deja los demas intactos`() {
        val root = approvedSummary()
        val original = parse(root)
        val detail = root.getJSONObject("detalle")
        detail.getJSONObject("proyeccion").remove("aportado")
        detail.put("fondo", JSONArray())
        detail.getJSONArray("mes").getJSONObject(0).put("mes", "2026-13")

        assertEquals(
            original.copy(detail = original.detail?.copy(projection = null, fund = null, months = null)),
            parse(root),
        )
    }

    @Test
    fun `el fondo acepta un objetivo en meses y la ausencia explicita de objetivo`() {
        val root = approvedSummary()
        val fund = root.getJSONObject("detalle").getJSONObject("fondo")
        fund.put(
            "objetivo",
            JSONObject("""{"importe":8300,"modo":"meses","meses":6,"gastoMensual":1383.33}"""),
        )
        val withGoal = requireNotNull(parse(root).detail?.fund)
        assertEquals(EmergencyFundMode.MONTHS, withGoal.goal?.mode)
        assertEquals(830_000L, withGoal.goal?.amountMinor)
        assertEquals("6".toBigDecimal(), withGoal.goal?.months)
        assertEquals(138_333L, withGoal.goal?.monthlyExpenseMinor)

        fund.put("objetivo", JSONObject.NULL)
        assertEquals(withGoal.copy(goal = null), parse(root).detail?.fund)
    }

    @Test
    fun `descarta series de longitudes desiguales en los bloques que las contienen`() {
        val root = approvedSummary()
        val original = parse(root)
        val detail = root.getJSONObject("detalle")
        detail.getJSONObject("aportaciones").getJSONArray("productos").getJSONObject(0).put("importes", JSONArray())
        detail.getJSONObject("anual").getJSONArray("productos").getJSONObject(0).put("desde", JSONArray())

        assertEquals(original.copy(detail = original.detail?.copy(contributions = null, annualReturns = null)), parse(root))
    }

    @Test
    fun `distingue tasas y fechas nulas de bloques que faltan`() {
        val root = approvedSummary()
        val detail = root.getJSONObject("detalle")
        detail.put("fecha", JSONObject.NULL)
        detail.getJSONArray("mes").getJSONObject(0).put("rentabilidad", JSONObject.NULL)
        detail.getJSONArray("hitos").getJSONObject(0).put("fecha", JSONObject.NULL)
        detail.getJSONObject("proyeccion").put("ritmoMensual", JSONObject.NULL)
        detail.getJSONObject("anual").apply {
            getJSONArray("cartera").put(0, JSONObject.NULL)
            getJSONArray("productos").getJSONObject(0).getJSONArray("desde").put(0, JSONObject.NULL)
        }
        detail.getJSONObject("indexado").apply {
            put("tuTir", JSONObject.NULL)
            getJSONArray("riesgo").getJSONObject(0).put("hasta", JSONObject.NULL)
            getJSONArray("referencias").put(
                JSONObject("""{"id":"indice","nombre":"Índice","detalle":null,"tir":0.0123,"aviso":null}"""),
            )
        }
        detail.getJSONObject("reparto").getJSONArray("filas").getJSONObject(0).put("desviacion", JSONObject.NULL)

        val parsed = requireNotNull(parse(root).detail)
        assertNull(parsed.date)
        assertNull(requireNotNull(parsed.months).first().returnRate)
        assertNull(requireNotNull(parsed.milestones).first().date)
        assertNull(requireNotNull(parsed.projection).monthlyPaceMinor)
        val annual = requireNotNull(parsed.annualReturns)
        assertNull(annual.portfolio.first())
        assertNull(annual.products.first().since.first())
        val indexed = requireNotNull(parsed.indexComparison)
        assertNull(indexed.irr)
        assertNull(indexed.risks.first().until)
        assertEquals("0.0123".toBigDecimal(), indexed.references.last().irr)
        assertNull(indexed.references.last().warning)
        assertNull(requireNotNull(parsed.allocation).rows.first().deviationPoints)
    }

    @Test
    fun `lee la ficha de cada producto`() {
        val root = approvedSummary()
        val published = root.getJSONObject("detalle").getJSONObject("fichas")
        val first = published.getJSONArray("productos").getJSONObject(0)
        first.put("dentro", JSONObject("""{"fecha":"2026-10-01","fuente":"Gestora","empresas":1400,"principales":[["Uno",4.25]]}"""))
        first.put("alquiler", JSONObject("""{"cobrado":120,"gastos":20,"cobrado12":60.5,"gastos12":10}"""))
        val summary = parse(root)
        val profiles = requireNotNull(summary.detail?.profiles)

        assertEquals(published.getJSONArray("productos").length(), profiles.size)
        val profile = profiles.getValue(first.getString("id"))
        val curve = first.getJSONObject("serie")
        assertEquals(curve.getJSONArray("valor").length(), profile.curve.size)
        assertEquals(LocalDate.parse(published.getJSONArray("fechas").getString(curve.getInt("inicio"))), profile.curve.first().date)
        assertEquals(summary.products.first { it.id == first.getString("id") }.valueMinor, profile.curve.last().valueMinor)
        assertEquals(first.minor("realizado"), profile.realizedMinor)
        assertEquals("Entidad", profile.facts.first().first)
        assertEquals("0.0587".toBigDecimal(), profile.windows[PriceWindow.MONTH])
        assertNull(profile.windows[PriceWindow.YEAR])
        assertEquals(PortfolioRent(12_000L, 2_000L, 6_050L, 1_000L), profile.rent)
        assertEquals(
            PortfolioInside(LocalDate.parse("2026-10-01"), "Gestora", 1400, listOf(ExposureHolding("Uno", "4.25".toBigDecimal()))),
            profile.inside,
        )
    }

    @Test
    fun `una ficha incorrecta se omite y las demas quedan`() {
        val root = approvedSummary()
        val original = requireNotNull(parse(root).detail?.profiles)
        val products = root.getJSONObject("detalle").getJSONObject("fichas").getJSONArray("productos")
        val broken = products.getJSONObject(0)
        broken.getJSONObject("serie").getJSONArray("valor").put(1)

        assertEquals(original - broken.getString("id"), parse(root).detail?.profiles)
        root.getJSONObject("detalle").remove("fichas")
        assertNull(parse(root).detail?.profiles)
    }

    private fun JSONObject.minor(key: String) =
        MoneyMath.toMinor(get(key).toString().toBigDecimal(), Currencies.EUR)

    private fun approvedSummary(): JSONObject = JSONObject(
        requireNotNull(javaClass.classLoader?.getResourceAsStream("aprobacion/aprobados/web_resumen_cartera.aprobado.json"))
            .bufferedReader(Charsets.UTF_8).use { it.readText() },
    )

    private fun parse(root: JSONObject): PortfolioSummary =
        (PortfolioSummaryParser.parse(root.toString()) as PortfolioSummaryResult.Success).summary
}
