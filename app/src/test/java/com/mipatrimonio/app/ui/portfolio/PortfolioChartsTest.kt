package com.mipatrimonio.app.ui.portfolio

import com.mipatrimonio.app.data.sync.ExposureFraction
import com.mipatrimonio.app.data.sync.PortfolioComparison
import com.mipatrimonio.app.data.sync.PortfolioComparisonPoint
import com.mipatrimonio.app.data.sync.PortfolioExposure
import com.mipatrimonio.app.data.sync.PortfolioProduct
import com.mipatrimonio.app.data.sync.PortfolioSummary
import com.mipatrimonio.app.data.sync.PortfolioTotal
import com.mipatrimonio.app.domain.usecase.Period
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

    @Test fun `acumula fracciones de centimo antes de redondear`() {
        val fractions = listOf(ExposureFraction("A", BigDecimal("0.5")), ExposureFraction("B", BigDecimal("0.5")))
        val first = product("Primero", 1).copy(exposure = PortfolioExposure(fractions, fractions, fractions))
        val summary = PortfolioSummary(
            "", "EUR", PortfolioTotal(2, 0, 0, BigDecimal.ZERO, null, 0),
            emptyList(), listOf(first, first.copy(id = "Segundo")), emptyList(),
        )
        assertEquals(listOf(ExposureGroup("A", 1), ExposureGroup("B", 1)), aggregateExposure(summary, ExposureAxis.REGION))
    }

    @Test fun `rebasa ambos indices al primer dato comun del periodo y excluye fechas futuras`() {
        val comparison = PortfolioComparison("MSCI World", listOf(
            point("2026-01-30", null, "100"),
            point("2026-01-31", "100", "100"),
            point("2026-02-01", "110", null),
            point("2026-02-02", "120", "125"),
            point("2026-02-03", "108", "150"),
            point("2026-02-04", "90", "200"),
        ))
        val today = LocalDate.parse("2026-02-03")
        val month = buildPortfolioComparison(comparison, Period.MES, today)
        assertEquals(listOf(
            ComparisonReturn(LocalDate.parse("2026-01-31"), BigDecimal.ZERO, BigDecimal.ZERO),
            ComparisonReturn(LocalDate.parse("2026-02-02"), BigDecimal("0.2"), BigDecimal("0.25")),
            ComparisonReturn(today, BigDecimal("0.08"), BigDecimal("0.5")),
        ), month)
        val all = buildPortfolioComparison(comparison, Period.TODO, today)
        assertEquals(LocalDate.parse("2026-01-31"), all.first().date)
        assertEquals(BigDecimal("0.5"), all.last().reference)
    }

    @Test fun `el mes son treinta dias desde el ultimo dato como en la web`() {
        val comparison = PortfolioComparison("MSCI World", listOf(
            point("2026-10-30", "50", "50"), point("2026-11-01", "100", "100"),
            point("2026-11-30", "110", "120"), point("2026-12-01", "130", "125"),
        ))
        val month = buildPortfolioComparison(comparison, Period.MES, LocalDate.parse("2026-12-05"))
        assertEquals(LocalDate.parse("2026-11-01"), month.first().date)
        assertEquals(BigDecimal("0.3"), month.last().portfolio)
        assertEquals(LocalDate.parse("2026-10-30"), buildPortfolioComparison(comparison, Period.TODO, LocalDate.parse("2026-12-05")).first().date)
    }

    @Test fun `periodo sin coincidencias suficientes o base cero no dibuja curvas`() {
        val comparison = PortfolioComparison("MSCI World", listOf(
            point("2026-01-31", "100", null),
            point("2026-02-01", null, "100"),
            point("2026-02-02", "110", "110"),
        ))
        val today = LocalDate.parse("2026-02-02")
        assertEquals(emptyList<ComparisonReturn>(), buildPortfolioComparison(comparison, Period.MES, today))
        val zeroBase = comparison.copy(points = listOf(point("2026-02-01", "0", "100"), comparison.points.last()))
        assertEquals(emptyList<ComparisonReturn>(), buildPortfolioComparison(zeroBase, Period.MES, today))
    }

    private fun product(name: String, value: Long): PortfolioProduct {
        val fractions = listOf(ExposureFraction(name, BigDecimal.ONE))
        return PortfolioProduct(
            name, name, "fondo", value, 0, 0, BigDecimal.ZERO, null, BigDecimal.ONE, null, BigDecimal.ZERO,
            exposure = PortfolioExposure(fractions, fractions, fractions),
        )
    }

    private fun point(date: String, portfolio: String?, reference: String?) =
        PortfolioComparisonPoint(LocalDate.parse(date), portfolio?.toBigDecimal(), reference?.toBigDecimal())
}
