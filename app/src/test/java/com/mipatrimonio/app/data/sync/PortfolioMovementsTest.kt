package com.mipatrimonio.app.data.sync

import com.mipatrimonio.app.data.db.SyncCierreEntity
import com.mipatrimonio.app.data.db.SyncMovimientoEntity
import com.mipatrimonio.app.data.db.SyncPrecioEntity
import com.mipatrimonio.app.data.db.SyncProductoEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.math.BigDecimal.ZERO
import java.time.LocalDate
import java.time.ZoneOffset

class PortfolioMovementsTest {
    private val date = LocalDate.parse("2026-03-10")
    private val generated = "2026-03-10T12:00:00Z"
    private val product = SyncProductoEntity("p", "profile", "Fondo", null, "fondo", "EUR", null, null,
        "2026-01-01T00:00:00Z", "mercado", entidad = "Uno")
    private val buy = SyncMovimientoEntity("a", "profile", "p", date.toEpochDay(), "compra", "10",
        10100, 100, "1", "movil", null, null, generated)
    private val empty = PortfolioSummary(generated, "EUR", PortfolioTotal(0, 0, 0, ZERO, null, 0),
        emptyList(), emptyList(), emptyList(), history = (2L downTo 0).map { PortfolioHistoryPoint(date.minusDays(it), 0) },
        comparison = PortfolioComparison(listOf(date), ZERO, listOf(ZERO), emptyList(), emptyList()))
    private val published = apply(empty, listOf(buy)).copy(pendingOperations = 0)

    private fun apply(
        summary: PortfolioSummary, rows: List<SyncMovimientoEntity>, base: List<SyncMovimientoEntity> = emptyList(),
        item: SyncProductoEntity = product, closes: List<SyncCierreEntity> = emptyList(),
        prices: List<SyncPrecioEntity> = emptyList(),
    ) = applyMovements(summary, base, rows, PortfolioMarket(listOf(item), prices, closes),
        mapOf("1" to "UNO", "2" to "Dos")) { day, name -> "$day $name" }

    @Test fun purchaseAndLocalPrices() {
        assertEquals(-100L, published.total.valueMinor - buy.importeMinor)
        assertEquals("Fondos", published.classes.single().name)
        assertTrue(published.portfolios.isEmpty())
        val price = SyncPrecioEntity("p", "2026-03-10", "12", "Fondos", "2026-03-11T00:00:00Z")
        val edited = apply(published, listOf(buy, buy.copy(id = "b", fecha = date.minusDays(1).toEpochDay())), listOf(buy))
        assertEquals(listOf(0L, 10000L, 20000L), edited.history!!.map { it.investmentMinor })
        assertEquals(-20200L, edited.comparison!!.flows.sumOf { it.amount }.movePointRight(2).longValueExact())
        fun refresh(row: SyncPrecioEntity) = revaluePortfolio(edited, listOf(row), listOf(product), ZoneOffset.UTC)
        assertEquals(24000L, refresh(price).total.valueMinor)
        assertEquals(edited, refresh(price.copy(descargadoAt = "2026-03-09T00:00:00Z")))
    }

    @Test fun purchaseAfterPriceDownloadKeepsItsOwnDate() {
        val later = buy.copy(id = "later", fecha = date.plusDays(2).toEpochDay())
        val result = apply(published, listOf(buy, later), listOf(buy))
        val price = SyncPrecioEntity("p", "2026-03-11", "11", "Fondos", "2026-03-11T00:00:00Z")
        val history = revaluePortfolio(result, listOf(price), listOf(product), ZoneOffset.UTC).history!!
        assertEquals(PortfolioHistoryPoint(date.plusDays(2), 22000L), history.last())
        assertEquals(PortfolioHistoryPoint(date, 10000L), history.dropLast(1).last())
    }

    @Test fun editsDeletionAndPublication() {
        val edited = buy.copy(unidades = "6", importeMinor = 6100, fecha = date.minusDays(1).toEpochDay())
        val result = apply(published, listOf(edited), listOf(buy))
        assertEquals(6000L, result.total.valueMinor)
        assertEquals(6100L, result.total.contributedMinor)
        assertEquals(1, result.pendingOperations)
        assertEquals(0L, apply(published, emptyList(), listOf(buy)).total.valueMinor)
        assertEquals(published, apply(published, listOf(buy), listOf(buy)))
        assertEquals(published, apply(published, listOf(buy)))
        assertEquals(empty, apply(empty, listOf(buy.copy(deletedAt = generated))))
        assertEquals(empty, apply(empty, listOf(buy), item = product.copy(deletedAt = generated)))
    }

    @Test fun salesDividendAndFee() {
        val sale = buy.copy(id = "b", tipo = "venta", importeMinor = 5000, unidades = "4", comisionMinor = null)
        val rows = listOf(buy, sale, sale.copy(id = "c", tipo = "dividendo", importeMinor = 200),
            sale.copy(id = "d", tipo = "comision", importeMinor = 50))
        val partial = apply(published, rows, listOf(buy))
        assertEquals(6000L, partial.total.valueMinor)
        assertEquals(6060L, partial.total.contributedMinor)
        assertEquals(1110L, partial.total.realizedMinor)
        assertEquals(5150L, partial.comparison!!.flows.last().amount.movePointRight(2).longValueExact())
        val sold = apply(published, listOf(buy, sale.copy(unidades = "10")), listOf(buy))
        assertEquals(0L, sold.products.single().valueMinor)
        assertEquals(0L, sold.total.contributedMinor)
        for (type in listOf("efectivo", "deuda")) {
            val cash = apply(empty, rows, item = product.copy(tipo = type))
            assertEquals(200L, cash.total.realizedMinor)
            assertTrue(cash.products.isEmpty())
        }
    }

    @Test fun estimatedUnitsDoNotModifyOperation() {
        val row = buy.copy(unidades = "0")
        assertEquals(listOf("$date Fondo"), apply(empty, listOf(row)).warnings)
        val close = SyncCierreEntity("p", date.minusDays(5).toString(), "10")
        val result = apply(empty, listOf(row), closes = listOf(close))
        assertEquals(0, result.products.single().units.compareTo(BigDecimal.TEN))
        assertEquals("0", row.unidades)
        assertEquals(published, apply(published, listOf(buy), listOf(row)))
    }

    @Test fun brokerSplitAndAccountEdit() {
        val start = published.copy(portfolios = listOf(Portfolio("Uno", published)))
        val second = buy.copy(id = "b", cuentaId = "2")
        val both = apply(start, listOf(buy, second), listOf(buy))
        assertEquals(listOf("Uno", "Dos"), both.portfolios.map { it.name })
        assertEquals(both.total.valueMinor, both.portfolios.sumOf { it.summary.total.valueMinor })
        val moved = apply(start, listOf(buy.copy(cuentaId = "2")), listOf(buy))
        assertEquals(listOf(0L, 10000L), moved.portfolios.map { it.summary.total.valueMinor })
        assertEquals(start.total, moved.total)
        val manual = apply(start, listOf(buy, second.copy(unidades = "0")), listOf(buy), product.copy(fuente = null))
        assertEquals(20000L, manual.portfolios.single().summary.total.valueMinor)
    }

    @Test fun roundingAndRevaluationAcrossBrokers() {
        val start = empty.copy(portfolios = listOf(Portfolio("Uno", empty)))
        val price = SyncPrecioEntity("p", "2026-03-10", "0.335", "Fondos", "2026-03-09T00:00:00Z")
        val small = buy.copy(unidades = "1", importeMinor = 34, comisionMinor = null)
        val both = apply(start, listOf(small, small.copy(id = "b", cuentaId = "2")), prices = listOf(price))
        assertEquals(67L, both.total.valueMinor)
        val newer = price.copy(precioEur = "0.355", descargadoAt = "2026-03-11T00:00:00Z")
        val refreshed = revaluePortfolio(both, listOf(newer), listOf(product), ZoneOffset.UTC)
        assertEquals(71L, refreshed.total.valueMinor)
        for (result in listOf(both, refreshed)) {
            assertEquals(result.total.valueMinor, result.portfolios.sumOf { it.summary.total.valueMinor })
            assertEquals(result.total.gainMinor, result.portfolios.sumOf { it.summary.total.gainMinor })
            assertEquals(result.total.valueMinor, result.portfolios.sumOf { it.summary.history!!.last().investmentMinor })
        }
    }

    @Test fun profileAndFundWithoutPublishedPrice() {
        val profile = PortfolioProfile(null, null, emptyList(), null, null, null, null, date,
            500, 300, null, emptyMap(), emptyList(), null)
        val detail = PortfolioDetail(date, emptyMap(), null, null, null, null, null, null, null, null, null, null, null,
            mapOf("p" to profile))
        val fund = published.products.single().copy(price = null, priceMinor = null)
        val sale = buy.copy(id = "sale", tipo = "venta", importeMinor = 6000, unidades = "5", comisionMinor = null)
        val result = apply(published.copy(detail = detail, products = listOf(fund)), listOf(buy, sale), listOf(buy))
        val updated = result.detail!!.profiles!!.getValue("p")
        assertEquals(5000L, result.total.valueMinor)
        assertEquals(1450L, updated.realizedMinor)
        assertEquals(5350L, updated.soldCostMinor)
        assertEquals(0, updated.averagePrice!!.compareTo(BigDecimal("10.10")))
    }

    @Test fun transferUsesOriginalCostAndSeparateProductInstitutions() {
        val start = published.copy(portfolios = listOf(Portfolio("Uno", published)))
        val destination = product.copy(id = "q", entidad = "Dos")
        val move = buy.copy(id = "t", tipo = "traspaso", destinoId = "q", unidadesDestino = "2",
            importeMinor = 10000, comisionMinor = null)
        val result = applyMovements(start, listOf(buy), listOf(buy, move),
            PortfolioMarket(listOf(product, destination), emptyList(), emptyList()), emptyMap()) { _, _ -> error("Cierre") }
        assertEquals(listOf(0L, 10100L), result.portfolios.map { it.summary.total.contributedMinor })
        assertEquals(10000L, result.total.valueMinor)
        assertEquals(start.comparison, result.comparison)
    }

    @Test fun manualTradeOverridesPriceFromDataDate() {
        val detail = PortfolioDetail(date, emptyMap(), null, null, null, null, null, null, null, null, null, null, null)
        val second = buy.copy(id = "b", importeMinor = 14100)
        val start = published.copy(detail = detail)
        val item = product.copy(fuente = "manual")
        assertEquals(24000L, apply(start, listOf(buy, second), listOf(buy), item).total.valueMinor)
        val past = second.copy(fecha = date.minusDays(1).toEpochDay())
        assertEquals(20000L, apply(start, listOf(buy, past), listOf(buy), item).total.valueMinor)
    }
}
