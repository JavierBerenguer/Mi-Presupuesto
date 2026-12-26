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
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate

class PortfolioChartsTest {
    @Test fun `conserva los nueve mayores y coloca las tres categorias especiales al final`() {
        val ranked = (1..11).map { product("País $it", it * 100L) }
        val products = ranked + listOf(
            product("Global", 10_000), product("Sin clasificar", 20_000), product("Otros", 500),
            product("Sin importe", 0), product("Negativo", -100), product("Sin reparto", 30_000).copy(exposure = null),
        )
        val summary = PortfolioSummary(
            "", "EUR", PortfolioTotal(0, 0, 0, BigDecimal.ZERO, null, 0),
            emptyList(), products, emptyList(),
        )
        val groups = aggregateExposure(summary, ExposureAxis.COUNTRY)
        assertEquals((11 downTo 3).map { "País $it" } + listOf("Otros", "Global", "Sin clasificar"), groups.map { it.name })
        assertEquals(listOf(800L, 10_000L, 20_000L), groups.takeLast(3).map { it.valueMinor })
    }

    /** El mismo caso que «Otros» en tests/js/composicion.test.js de la web. */
    @Test fun `otros dice que paises agrupa y cuenta los que apenas pesan`() {
        val countries = (1..11).map { ExposureFraction("País $it", BigDecimal(12 - it).movePointLeft(2)) } +
            ExposureFraction("País 12", BigDecimal("0.0004")) + ExposureFraction("País 13", BigDecimal("0.0002")) +
            ExposureFraction("Otros", BigDecimal("0.04")) + ExposureFraction("Sin clasificar", BigDecimal("0.2994"))
        val sectors = listOf(ExposureFraction("Salud", BigDecimal("0.9")), ExposureFraction("Otros", BigDecimal("0.1")))
        val summary = PortfolioSummary(
            "", "EUR", PortfolioTotal(1_000_000, 0, 0, BigDecimal.ZERO, null, 0), emptyList(),
            listOf(product("Muchos", 1_000_000).copy(exposure = PortfolioExposure(countries, countries, sectors))), emptyList(),
        )
        val other = aggregateExposure(summary, ExposureAxis.COUNTRY).single { it.name == "Otros" }
        assertEquals(
            listOf("País 10" to "2", "País 11" to "1", "Sin detallar" to "4"),
            other.inside.map { it.name to it.percentage.stripTrailingZeros().toPlainString() },
        )
        assertEquals(listOf(20_000L, 10_000L, 40_000L), other.inside.map { it.valueMinor })
        assertEquals(2, other.smaller)
        assertEquals(70_600L, other.valueMinor)
        // Sin nada agrupado no hay desglose, aunque el producto ya traiga su propio «Otros».
        assertEquals(ExposureGroup("Otros", 100_000L), aggregateExposure(summary, ExposureAxis.SECTOR).last())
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

    private fun product(name: String, value: Long): PortfolioProduct {
        val fractions = listOf(ExposureFraction(name, BigDecimal.ONE))
        return PortfolioProduct(
            name, name, "fondo", value, 0, 0, BigDecimal.ZERO, null, BigDecimal.ONE, null, BigDecimal.ZERO,
            exposure = PortfolioExposure(fractions, fractions, fractions),
        )
    }

}
