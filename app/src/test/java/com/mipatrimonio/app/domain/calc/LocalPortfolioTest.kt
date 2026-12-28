package com.mipatrimonio.app.domain.calc

import java.math.BigDecimal
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

class LocalPortfolioTest {
    private val date = LocalDate.of(2026, 12, 1)
    private val asset = LocalAsset(true, "Banco", BigDecimal("12"), emptyList())
    private val buy = PositionMovement("1", "p", date, "compra", BigDecimal("100"), BigDecimal.TEN)

    @Test fun dosBrokersConCostesDistintosYUnDividendoEnOtraCuenta() {
        val other = buy.copy(id = "2", importe = BigDecimal("90"))
        val dividend = buy.copy(id = "3", tipo = "dividendo", importe = BigDecimal.ONE)
        val result = calculateLocalPortfolio(mapOf("p" to asset), listOf(buy, other, dividend),
            mapOf("2" to "Caja", "3" to "Cuenta"))
        assertEquals(BigDecimal("240"), result.holdings.single().value)
        assertEquals(setOf("Caja", "Banco"), result.brokers.keys)
        assertEquals(BigDecimal("90"), result.brokers.getValue("Caja").single().contributed)
        assertEquals(BigDecimal.ONE, result.brokers.getValue("Banco").single().realized)
    }

    @Test fun compraAntesDeVentaConToleranciaEnElSaldoDelBroker() {
        val other = buy.copy(id = "2")
        fun brokers(sold: String) = calculateLocalPortfolio(
            mapOf("p" to asset),
            listOf(buy.copy(id = "0", tipo = "venta", unidades = BigDecimal(sold)), buy, other),
            mapOf("2" to "Caja"),
        ).brokers.keys
        assertEquals(setOf("Caja", "Banco"), brokers("10.000000001"))
        assertEquals(emptySet<String>(), brokers("10.000000002"))
    }

    @Test fun sinPosicionSigueEnElCatalogo() {
        val result = calculateLocalPortfolio(mapOf("p" to asset), emptyList(), emptyMap())
        assertEquals(BigDecimal.ZERO, result.holdings.single().value)
        assertEquals(null, result.holdings.single().price)
    }

    @Test fun precioDeCompraSinComisionYVentaTotal() {
        val assets = mapOf("p" to asset.copy(price = null))
        val first = buy.copy(comision = BigDecimal.ONE)
        val sold = buy.copy(id = "2", fecha = date.plusDays(1), tipo = "venta", importe = BigDecimal("120"))
        val held = calculateLocalPortfolio(assets, listOf(first), emptyMap()).holdings.single()
        assertEquals(BigDecimal("99.0"), held.value)
        val closed = calculateLocalPortfolio(assets, listOf(first, sold), emptyMap()).holdings.single()
        assertEquals(BigDecimal.ZERO, closed.value)
        assertEquals(BigDecimal("20"), closed.realized)
    }

    @Test fun elValorDelDiaIncluyeTodasLasCompras() {
        val point = LocalValuation(date, BigDecimal("304"), null)
        val manual = LocalAsset(false, "Caja", null, listOf(point))
        val result = calculateLocalPortfolio(mapOf("p" to manual), listOf(buy, buy.copy(id = "2")), emptyMap())
        assertEquals(BigDecimal("304.0"), result.holdings.single().value)
        assertEquals(BigDecimal("200"), result.holdings.single().contributed)
    }
}
