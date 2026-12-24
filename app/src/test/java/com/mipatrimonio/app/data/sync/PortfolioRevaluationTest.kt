package com.mipatrimonio.app.data.sync

import com.mipatrimonio.app.data.db.SyncPrecioEntity
import com.mipatrimonio.app.data.db.SyncProductoEntity
import com.mipatrimonio.app.ui.portfolio.ExposureAxis
import com.mipatrimonio.app.ui.portfolio.ExposureGroup
import com.mipatrimonio.app.ui.portfolio.aggregateExposure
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

    private fun revalue(base: PortfolioSummary, prices: List<SyncPrecioEntity>, zone: ZoneId): PortfolioSummary =
        revaluePortfolio(base, prices, base.products.map { product ->
            SyncProductoEntity(product.id, "perfil", product.name, null, product.type, "EUR", null,
                null, "2026-12-22T09:00:00Z", "yahoo")
        }, zone)

    @Test fun `sin precios y con fecha anterior mantiene el resumen exacto`() {
        assertSame(summary, revalue(summary, emptyList(), zone))
        assertSame(summary, revalue(summary, listOf(price(at = "2026-12-22T08:59:59Z")), zone))
        val illegible = summary.copy(pricesUpdated = "ilegible")
        assertSame(illegible, revalue(illegible, listOf(price()), zone))
        val newer = summary.copy(pricesUpdated = "2026-12-23T00:00:00Z")
        assertSame(newer, revalue(newer, listOf(price()), zone))
    }

    @Test fun `precio vigente revaloriza total producto clase peso e historico`() {
        val result = revalue(summary, listOf(price()), zone)
        assertEquals(12_00L, result.total.valueMinor)
        assertEquals(4_00L, result.total.gainMinor)
        assertEquals(0, BigDecimal("0.5000").compareTo(result.total.returnRate))
        assertEquals(0, BigDecimal("0.12").compareTo(requireNotNull(result.total.irr)))
        assertEquals(12_00L, result.products.single().valueMinor)
        assertEquals(6_00L, result.products.single().priceMinor)
        assertEquals(12_00L, result.classes.single().valueMinor)
        assertEquals(12_00L, result.history?.last()?.investmentMinor)
        assertEquals(LocalDate.of(2026, 12, 22), result.localMarketDates["p1"])
    }

    @Test fun `un precio nuevo revaloriza solo las carteras que tienen el producto`() {
        val part = summary.products.single().copy(units = BigDecimal("0.5"), valueMinor = 2_50, contributedMinor = 2_00, gainMinor = 50)
        val holder = summary.copy(
            total = summary.total.copy(valueMinor = 2_50, contributedMinor = 2_00, gainMinor = 50),
            classes = listOf(PortfolioClass("Renta variable", 2_50, BigDecimal.ONE)), products = listOf(part),
            history = listOf(PortfolioHistoryPoint(LocalDate.of(2026, 12, 21), 2_50)),
        )
        val other = holder.copy(products = listOf(part.copy(id = "p2")))
        val result = revalue(summary.copy(portfolios = listOf(Portfolio("A", holder), Portfolio("B", other))), listOf(price()), zone)
        assertEquals(12_00L, result.total.valueMinor)
        val updated = result.portfolios[0].summary
        assertEquals(3_00L, updated.total.valueMinor)
        assertEquals(1_00L, updated.total.gainMinor)
        assertEquals(3_00L, updated.classes.single().valueMinor)
        assertEquals(3_00L, updated.history?.last()?.investmentMinor)
        assertSame(other, result.portfolios[1].summary)
    }

    @Test fun `las partes de un producto siguen sumando el total`() {
        val product = summary.products.single()
        val parts = listOf("0.7", "1.3").map { units ->
            val value = BigDecimal(units).multiply(BigDecimal(5_00)).toLong()
            Portfolio(units, summary.copy(
                total = summary.total.copy(valueMinor = value), history = null,
                products = listOf(product.copy(units = BigDecimal(units), valueMinor = value)),
            ))
        }
        val result = revalue(summary.copy(portfolios = parts), listOf(price(value = "6.55")), zone)
        assertEquals(13_10L, result.total.valueMinor)
        assertEquals(13_10.0, result.portfolios.sumOf { it.summary.total.valueMinor }.toDouble(), 1.0)
        assertEquals("6.55", result.portfolios[0].summary.products.single().price?.toPlainString())
    }

    @Test fun `reparto recoge precios moviles en el total y en la cartera concreta`() {
        val fractions = listOf(ExposureFraction("Europa", BigDecimal("0.75")), ExposureFraction("Asia", BigDecimal("0.25")))
        val product = summary.products.single().copy(exposure = PortfolioExposure(fractions, fractions, fractions))
        val part = summary.copy(
            total = summary.total.copy(valueMinor = 5_00),
            products = listOf(product.copy(units = BigDecimal.ONE, valueMinor = 5_00)),
        )
        val comparison = PortfolioComparison(
            listOf(LocalDate.of(2026, 12, 21)), listOf(BigDecimal(10)),
            listOf(BigDecimal(8)), emptyList(), emptyList(),
        )
        val base = summary.copy(products = listOf(product), portfolios = listOf(Portfolio("A", part)), comparison = comparison)
        val updated = revalue(base, listOf(price()), zone)
        assertEquals(listOf(ExposureGroup("Europa", 9_00), ExposureGroup("Asia", 3_00)),
            aggregateExposure(updated, ExposureAxis.REGION))
        assertEquals(listOf(ExposureGroup("Europa", 4_50), ExposureGroup("Asia", 1_50)),
            aggregateExposure(updated.portfolios.single().summary, ExposureAxis.REGION))
        assertSame(comparison, updated.comparison)
    }

    @Test fun `historico ausente sigue ausente tras revalorizar`() {
        val result = revalue(summary.copy(history = null), listOf(price()), zone)
        assertEquals(12_00L, result.total.valueMinor)
        assertEquals(null, result.history)
    }

    @Test fun `historico descarta puntos publicados desde la descarga`() {
        val base = summary.copy(history = listOf(
            PortfolioHistoryPoint(LocalDate.of(2026, 12, 21), 9_00L),
            PortfolioHistoryPoint(LocalDate.of(2026, 12, 22), 10_00L),
            PortfolioHistoryPoint(LocalDate.of(2026, 12, 23), 11_00L),
        ))
        val result = revalue(base, listOf(price()), zone)
        assertEquals(listOf(LocalDate.of(2026, 12, 21), LocalDate.of(2026, 12, 22)), result.history?.map { it.date })
        assertEquals(12_00L, result.history?.last()?.investmentMinor)
    }

    @Test fun `producto editado ilegible ausente o manual no usa precio local`() {
        val catalog = listOf(SyncProductoEntity("p1", "perfil", "Acción", null, "accion", "EUR", null,
            null, "2026-12-22T11:00:00Z", "yahoo"))
        assertSame(summary, revaluePortfolio(summary, listOf(price()), catalog, zone))
        assertSame(summary, revaluePortfolio(summary, listOf(price()), catalog.map { it.copy(updatedAt = "ilegible") }, zone))
        assertSame(summary, revaluePortfolio(summary, listOf(price()), emptyList(), zone))
        assertSame(summary, revaluePortfolio(summary, listOf(price()), catalog.map { it.copy(updatedAt = "2026-12-22T09:00:00Z", fuente = "manual") }, zone))
    }

    @Test fun `orden de productos publicado se conserva aunque cambien sus valores`() {
        val first = summary.products.single().copy(id = "menor", valueMinor = 2_00, units = BigDecimal.ONE)
        val second = summary.products.single().copy(id = "mayor", valueMinor = 8_00, units = BigDecimal.ONE)
        val base = summary.copy(products = listOf(first, second))
        val result = revalue(base, listOf(price(product = "menor", value = "20")), zone)
        assertEquals(listOf("menor", "mayor"), result.products.map { it.id })
    }

    @Test fun `zona explicita y clase nueva respetan aportado cero y productos intactos`() {
        val other = summary.products.single().copy(id = "manual", units = BigDecimal.ZERO, valueMinor = 0, weight = BigDecimal.ZERO)
        val base = summary.copy(
            generated = "2026-12-22T10:00:00+02:00", pricesUpdated = null,
            total = summary.total.copy(contributedMinor = 0, returnRate = BigDecimal("0.7")),
            products = listOf(summary.products.single().copy(contributedMinor = 0, returnRate = BigDecimal("0.3")), other),
        )
        val result = revalue(base, listOf(price(type = " Criptoactivos "), price(product = "manual")), zone)
        assertEquals(0, BigDecimal("0.7").compareTo(result.total.returnRate))
        assertEquals(0, BigDecimal("0.3").compareTo(result.products.first { it.id == "p1" }.returnRate))
        assertEquals(other, result.products.first { it.id == "manual" }.copy(weight = other.weight))
        assertEquals(2_00L, result.classes.first { it.name == "Criptoactivos" }.valueMinor)
        assertEquals(Instant.parse("2026-12-22T10:00:01Z"), result.localPricesAt)
        assertEquals(true, result.products.first { it.id == "p1" }.hasUnknownContributed)
        assertEquals(2_00L, result.total.gainMinor)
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
        val result = revalue(base, listOf(price()), zone)
        assertEquals(17_00L, result.total.valueMinor)
        assertEquals(result.total.valueMinor, result.products.sumOf { it.valueMinor })
        assertEquals(result.total.valueMinor, result.classes.sumOf { it.valueMinor })
        assertEquals(0, BigDecimal.ONE.compareTo(result.products.map { it.weight }.reduce(BigDecimal::add)))
    }
}
