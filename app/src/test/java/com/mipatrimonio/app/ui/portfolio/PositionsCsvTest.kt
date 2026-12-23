package com.mipatrimonio.app.ui.portfolio

import com.mipatrimonio.app.data.sync.Portfolio
import com.mipatrimonio.app.data.sync.PortfolioProduct
import com.mipatrimonio.app.data.sync.PortfolioSummary
import com.mipatrimonio.app.data.sync.PortfolioTotal
import java.math.BigDecimal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PositionsCsvTest {
    private val fund = product("p1", "Fondo \"A\"", 15_00, 10_00, "2", "0.5", "0.75")
    private val coin = product("p2", "=SUMA(A1)", 5_00, 0, "0.25", "0", "0.25")
    private val part = summary(listOf(fund.copy(valueMinor = 7_50, contributedMinor = 5_00, gainMinor = 2_50, units = BigDecimal("1"), weight = BigDecimal.ONE)))
    private val whole = summary(listOf(coin, fund)).copy(portfolios = listOf(Portfolio("TR", part), Portfolio("Otra", summary(listOf(fund, coin)))))

    @Test fun `todas ordena por valor con coma decimal y sin formulas`() {
        val csv = positionsCsv(whole, null)
        assertTrue(csv.startsWith("\uFEFF\"Producto\";\"Tipo\";\"Cartera\";\"Unidades\";\"Inversión (EUR)\""))
        val rows = csv.split("\r\n").drop(1)
        assertEquals("\"Fondo \"\"A\"\"\";\"fondo\";\"TR y Otra\";2;10;5;15;7,5;5;50;75", rows[0])
        assertEquals("\"'=SUMA(A1)\";\"fondo\";\"Otra\";0,25;;;5;7,5;;;25", rows[1])
        assertEquals(2, rows.size)
    }

    @Test fun `una cartera exporta solo su parte`() {
        val rows = positionsCsv(whole, "TR").split("\r\n").drop(1)
        assertEquals(listOf("\"Fondo \"\"A\"\"\";\"fondo\";\"TR\";1;5;5;7,5;7,5;2,5;50;100"), rows)
    }

    private fun product(id: String, name: String, value: Long, contributed: Long, units: String, rate: String, weight: String) = PortfolioProduct(
        id, name, "fondo", value, contributed, if (contributed == 0L) 0L else value - contributed, BigDecimal(rate), null, BigDecimal(units), 7_50, BigDecimal(weight),
    )
    private fun summary(products: List<PortfolioProduct>) =
        PortfolioSummary("hoy", "EUR", PortfolioTotal(20_00, 10_00, 5_00, BigDecimal.ZERO, null, 0), emptyList(), products, emptyList())
}
