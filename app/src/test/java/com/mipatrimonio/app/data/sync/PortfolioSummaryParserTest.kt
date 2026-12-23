package com.mipatrimonio.app.data.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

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

    private fun parsed(extra: String) = (PortfolioSummaryParser.parse(JSON.dropLast(1) + extra + "}") as PortfolioSummaryResult.Success).summary

    private companion object {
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
