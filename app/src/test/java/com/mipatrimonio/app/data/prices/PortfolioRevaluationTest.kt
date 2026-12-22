package com.mipatrimonio.app.data.prices

import com.mipatrimonio.app.data.db.SyncPrecioEntity
import com.mipatrimonio.app.data.sync.PortfolioClass
import com.mipatrimonio.app.data.sync.PortfolioHistoryPoint
import com.mipatrimonio.app.data.sync.PortfolioProduct
import com.mipatrimonio.app.data.sync.PortfolioSummary
import com.mipatrimonio.app.data.sync.PortfolioTotal
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class PortfolioRevaluationTest {
    private val zone = ZoneId.of("Europe/Madrid")
    private val summary = PortfolioSummary(
        "2026-12-22T10:00:00", "EUR",
        PortfolioTotal(10_00, 8_00, 2_00, BigDecimal("0.25"), BigDecimal("0.12"), 0),
        listOf(PortfolioClass("Renta variable", 10_00, BigDecimal.ONE)),
        listOf(PortfolioProduct("p1", "Acción", "accion", 10_00, 8_00, 2_00, BigDecimal("0.25"), BigDecimal("0.12"), BigDecimal("2"), 5_00, BigDecimal.ONE)),
        emptyList(), history = listOf(PortfolioHistoryPoint(LocalDate.of(2026, 12, 21), 10_00)),
        pricesUpdated = "2026-12-22T10:00:00",
    )

    private fun price(at: String = "2026-12-22T10:00:01Z", value: String = "6", product: String = "p1", type: String = "Renta variable") =
        SyncPrecioEntity(product, "2026-12-22", value, type, at)

    @Test fun `sin precios y con fecha anterior mantiene el resumen exacto`() {
        assertSame(summary, revaluePortfolio(summary, emptyList(), zone))
        assertSame(summary, revaluePortfolio(summary, listOf(price(at = "2026-12-22T08:59:59Z")), zone))
        val illegible = summary.copy(pricesUpdated = "ilegible")
        assertSame(illegible, revaluePortfolio(illegible, listOf(price()), zone))
        val newer = summary.copy(pricesUpdated = "2026-12-23T00:00:00Z")
        assertSame(newer, revaluePortfolio(newer, listOf(price()), zone))
    }

    @Test fun `precio vigente revaloriza total producto clase peso e historico`() {
        val result = revaluePortfolio(summary, listOf(price()), zone)
        assertEquals(12_00, result.total.valueMinor)
        assertEquals(4_00, result.total.gainMinor)
        assertEquals(BigDecimal("0.5000"), result.total.returnRate)
        assertEquals(BigDecimal("0.12"), result.total.irr)
        assertEquals(12_00, result.products.single().valueMinor)
        assertEquals(6_00L, result.products.single().priceMinor)
        assertEquals(12_00, result.classes.single().valueMinor)
        assertEquals(12_00L, result.history?.last()?.investmentMinor)
        assertEquals(LocalDate.of(2026, 12, 22), result.localMarketDates["p1"])
    }

    @Test fun `historico ausente sigue ausente tras revalorizar`() {
        val result = revaluePortfolio(summary.copy(history = null), listOf(price()), zone)
        assertEquals(12_00, result.total.valueMinor)
        assertEquals(null, result.history)
    }

    @Test fun `orden de productos publicado se conserva aunque cambien sus valores`() {
        val first = summary.products.single().copy(id = "menor", valueMinor = 2_00, units = BigDecimal.ONE)
        val second = summary.products.single().copy(id = "mayor", valueMinor = 8_00, units = BigDecimal.ONE)
        val base = summary.copy(products = listOf(first, second))
        val result = revaluePortfolio(base, listOf(price(product = "menor", value = "20")), zone)
        assertEquals(listOf("menor", "mayor"), result.products.map { it.id })
    }

    @Test fun `zona explicita y clase nueva respetan aportado cero y productos intactos`() {
        val other = summary.products.single().copy(id = "manual", units = BigDecimal.ZERO, valueMinor = 0, weight = BigDecimal.ZERO)
        val base = summary.copy(
            generated = "2026-12-22T10:00:00+02:00", pricesUpdated = null,
            total = summary.total.copy(contributedMinor = 0, returnRate = BigDecimal("0.7")),
            products = listOf(summary.products.single().copy(contributedMinor = 0, returnRate = BigDecimal("0.3")), other),
        )
        val result = revaluePortfolio(base, listOf(price(type = " Criptoactivos "), price(product = "manual")), zone)
        assertEquals(BigDecimal("0.7"), result.total.returnRate)
        assertEquals(BigDecimal("0.3"), result.products.first { it.id == "p1" }.returnRate)
        assertEquals(other, result.products.first { it.id == "manual" }.copy(weight = other.weight))
        assertEquals(2_00, result.classes.first { it.name == "Criptoactivos" }.valueMinor)
        assertEquals(Instant.parse("2026-12-22T10:00:01Z"), result.localPricesAt)
    }

    @Test fun `productos clases y total conservan el cuadre`() {
        val second = summary.products.single().copy(
            id = "p2", valueMinor = 5_00, units = BigDecimal.ONE, priceMinor = 5_00,
        )
        val base = summary.copy(
            total = summary.total.copy(valueMinor = 15_00),
            products = summary.products + second,
            classes = summary.classes + PortfolioClass("Fondos", 5_00, BigDecimal("0.3333333333")),
        )
        val result = revaluePortfolio(base, listOf(price()), zone)
        assertEquals(17_00, result.total.valueMinor)
        assertEquals(result.total.valueMinor, result.products.sumOf { it.valueMinor })
        assertEquals(result.total.valueMinor, result.classes.sumOf { it.valueMinor })
        assertEquals(BigDecimal.ONE.setScale(10), result.products.map { it.weight }.reduce(BigDecimal::add))
    }
}
