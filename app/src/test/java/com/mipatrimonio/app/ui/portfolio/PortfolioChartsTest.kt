package com.mipatrimonio.app.ui.portfolio

import com.mipatrimonio.app.data.sync.ExposureFraction
import com.mipatrimonio.app.data.sync.PortfolioComparison
import com.mipatrimonio.app.data.sync.PortfolioExposure
import com.mipatrimonio.app.data.sync.PortfolioIndex
import com.mipatrimonio.app.data.sync.PortfolioProduct
import com.mipatrimonio.app.data.sync.PortfolioSummary
import com.mipatrimonio.app.data.sync.PortfolioTotal
import com.mipatrimonio.app.domain.calc.PortfolioFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate

class PortfolioChartsTest {
    @Test fun `salen todos de mayor a menor y las categorias especiales al final`() {
        val ranked = (1..14).map { product("País $it", it * 100L) }
        val products = ranked + listOf(
            product("Global", 10_000), product("Sin clasificar", 20_000), product("Otros", 500),
            product("Sin importe", 0), product("Negativo", -100), product("Sin reparto", 30_000).copy(exposure = null),
        )
        val groups = aggregateExposure(summaryOf(products), ExposureAxis.COUNTRY)
        assertEquals((14 downTo 1).map { "País $it" } + listOf("Sin detallar", "Global", "Sin clasificar"), groups.map { it.name })
        assertEquals(listOf(500L, 10_000L, 20_000L), groups.takeLast(3).map { it.valueMinor })
        assertTrue(groups.all { it.inside.isEmpty() })
    }

    /** El mismo caso que «agrupar…» en tests/js/composicion.test.js de la web. */
    @Test fun `agrupar junta en otros lo que pesa menos del uno por ciento`() {
        val countries = (1..11).map { ExposureFraction("País $it", BigDecimal(13 - it).movePointLeft(2)) } +
            ExposureFraction("País 12", BigDecimal("0.0099")) + ExposureFraction("País 13", BigDecimal("0.00002")) +
            ExposureFraction("Otros", BigDecimal("0.04")) + ExposureFraction("Sin clasificar", BigDecimal("0.18008"))
        val sectors = listOf(ExposureFraction("Salud", BigDecimal("0.99")), ExposureFraction("Otros", BigDecimal("0.01")))
        val summary = summaryOf(listOf(product("Muchos", 1_000_000).copy(exposure = PortfolioExposure(countries, countries, sectors))))
        val groups = aggregateExposure(summary, ExposureAxis.COUNTRY, groupSmall = true)
        assertEquals((1..11).map { "País $it" } + listOf("Otros", "Sin detallar", "Sin clasificar"), groups.map { it.name })
        val other = groups.single { it.name == "Otros" }
        assertEquals(listOf(ExposureGroup("País 12", 9_900), ExposureGroup("País 13", 20)), other.inside)
        assertEquals(9_920L, other.valueMinor)
        assertEquals(aggregateExposure(summary, ExposureAxis.COUNTRY).sumOf { it.valueMinor }, groups.sumOf { it.valueMinor })
        // Un 1 % justo se queda fuera del grupo.
        assertEquals(
            listOf(ExposureGroup("Salud", 990_000), ExposureGroup("Sin detallar", 10_000)),
            aggregateExposure(summary, ExposureAxis.SECTOR, groupSmall = true),
        )
    }

    @Test fun `acumula fracciones de centimo antes de redondear`() {
        val fractions = listOf(ExposureFraction("A", BigDecimal("0.5")), ExposureFraction("B", BigDecimal("0.5")))
        val first = product("Primero", 1).copy(exposure = PortfolioExposure(fractions, fractions, fractions))
        val summary = PortfolioSummary(
            "", "EUR", PortfolioTotal(2, 0, 0, BigDecimal.ZERO, null, 0),
            emptyList(), listOf(first, first.copy(id = "Segundo")), emptyList(),
        )
        assertEquals(listOf(ExposureGroup("A", 1), ExposureGroup("B", 1)), aggregateExposure(summary, ExposureAxis.REGION))
    }

    @Test fun `el mes son treinta dias desde el ultimo dato como en la web`() {
        val month = requireNotNull(buildPortfolioComparison(comparableSummary(), PortfolioPeriod.MES))
        assertEquals(LocalDate.parse("2026-11-01"), month.dates.first())
        assertEquals(BigDecimal("0.4"), month.rates.last())
        assertEquals(BigDecimal("0.25"), month.referenceRates.getValue("mundo").last())
    }

    @Test fun `maximo conserva la base comparable y suma la variacion del precio de cabecera`() {
        val summary = comparableSummary()
        val full = requireNotNull(buildPortfolioComparison(summary, PortfolioPeriod.TODO))
        assertEquals(LocalDate.parse("2026-10-30"), full.dates.first())
        assertEquals(0, full.gain.compareTo(BigDecimal(90)))
        assertEquals(BigDecimal("1.8"), full.rates.last())
    }

    private fun comparableSummary(): PortfolioSummary {
        val dates = listOf("2026-10-30", "2026-11-01", "2026-11-30", "2026-12-01").map { LocalDate.parse(it) }
        val comparison = PortfolioComparison(
            dates,
            BigDecimal(150),
            listOf(50, 100, 110, 130).map { BigDecimal(it) },
            listOf(PortfolioFlow(dates.first(), BigDecimal(-50))),
            listOf(PortfolioIndex("mundo", "MSCI World", listOf(50, 100, 120, 125).map { BigDecimal(it) })),
        )
        return PortfolioSummary(
            "", "EUR", PortfolioTotal(16_000, 0, 0, BigDecimal.ZERO, null, 0),
            emptyList(), emptyList(), emptyList(), comparison = comparison,
        )
    }

    private fun summaryOf(products: List<PortfolioProduct>) = PortfolioSummary(
        "", "EUR", PortfolioTotal(products.sumOf { it.valueMinor }, 0, 0, BigDecimal.ZERO, null, 0),
        emptyList(), products, emptyList(),
    )

    private fun product(name: String, value: Long): PortfolioProduct {
        val fractions = listOf(ExposureFraction(name, BigDecimal.ONE))
        return PortfolioProduct(
            name, name, "fondo", value, 0, 0, BigDecimal.ZERO, null, BigDecimal.ONE, null, BigDecimal.ZERO,
            exposure = PortfolioExposure(fractions, fractions, fractions),
        )
    }

}
