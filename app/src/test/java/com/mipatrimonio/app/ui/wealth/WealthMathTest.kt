package com.mipatrimonio.app.ui.wealth

import com.mipatrimonio.app.data.sync.EmergencyFund
import com.mipatrimonio.app.data.sync.EmergencyFundGoal
import com.mipatrimonio.app.data.sync.EmergencyFundMode
import com.mipatrimonio.app.data.sync.PortfolioMonth
import com.mipatrimonio.app.data.sync.PortfolioMonthComponent
import com.mipatrimonio.app.data.sync.PortfolioProjection
import java.math.BigDecimal
import java.time.YearMonth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WealthMathTest {
    private val month = PortfolioMonth(
        YearMonth.of(2026, 12), 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, null, emptyList(),
    )
    private val projection = PortfolioProjection(1_000_000L, 500_000L, null)

    @Test
    fun `el mes a cero conserva invertido y las filas activas ocultan los ceros`() {
        assertEquals(0L, month.changeMinor)
        assertEquals(listOf(MonthlyMovement.PURCHASES to 0L), monthlyMovements(month))
        assertEquals(
            listOf(MonthlyMovement.SALES to 10L, MonthlyMovement.RETURNS to 5L),
            monthlyMovements(month.copy(salesMinor = 10L, returnsMinor = 5L)),
        )
    }

    @Test
    fun `el cambio excluye el alta y los componentes se ordenan por variacion absoluta`() {
        val account = PortfolioMonthComponent("a", 900L, 950L, 50L, 0L, 0L, 0L, 0L)
        val outside = PortfolioMonthComponent("fuera_cuentas", 0L, -100L, 0L, -100L, 0L, 0L, 0L)
        val untouched = PortfolioMonthComponent("vacio", 0L, 0L, 0L, 0L, 0L, 0L, 0L)
        val selected = month.copy(
            endMinor = 950L, savingsMinor = 50L, marketMinor = -100L, newMinor = 1_000L,
            components = listOf(untouched, account, outside),
        )
        assertEquals(-50L, selected.changeMinor)
        assertEquals(listOf(outside, account), orderedComponents(selected))
    }

    @Test
    fun `el fondo en meses usa gasto publicado y conserva el progreso por encima de cien`() {
        val goal = EmergencyFundGoal(830_000L, EmergencyFundMode.MONTHS, BigDecimal("6"), 138_333L)
        val fund = EmergencyFund(858_000L, emptyList(), goal)
        assertEquals(BigDecimal("6.2"), fundCoverage(fund, 100_000L))
        assertEquals(BigDecimal("103"), fundProgress(fund)?.movePointRight(2)?.setScale(0, java.math.RoundingMode.HALF_UP))
    }

    @Test
    fun `el fondo de importe fijo conserva el progreso y sin objetivo usa el gasto de Inicio`() {
        val fixed = EmergencyFundGoal(1_000_000L, EmergencyFundMode.AMOUNT, null, null)
        val fund = EmergencyFund(750_000L, emptyList(), fixed)
        assertEquals(BigDecimal("0.75"), fundProgress(fund))
        assertNull(fundCoverage(fund, 150_000L))
        val withoutGoal = fund.copy(goal = null)
        assertNull(fundProgress(withoutGoal))
        assertNull(fundCoverage(withoutGoal, null))
        assertNull(fundCoverage(withoutGoal, 0L))
        assertEquals(BigDecimal("5.0"), fundCoverage(withoutGoal, 150_000L))
    }

    @Test
    fun `la aportacion por defecto redondea a cincuenta euros dentro del rango`() {
        assertEquals(10, initialMonthlySteps(null))
        assertEquals(10, initialMonthlySteps(0L))
        assertEquals(11, initialMonthlySteps(52_500L))
        assertEquals(0, initialMonthlySteps(-25_000L))
        assertEquals(60, initialMonthlySteps(700_000L))
    }

    @Test
    fun `a cuarenta anos sin rentabilidad ni aportacion se mantiene el saldo`() {
        val points = projectWealth(projection, 40, BigDecimal.ZERO, 0L)
        assertEquals(481, points.size)
        assertEquals(ProjectionPoint(1_000_000L, 500_000L), points.last())
    }

    @Test
    fun `la proyeccion coincide con el cierre del caso fijado en la web`() {
        val points = projectWealth(projection, 15, BigDecimal("0.07"), 50_000L)
        assertEquals(ProjectionPoint(1_000_000L, 500_000L), points.first())
        assertEquals(ProjectionPoint(18_697_100L, 9_500_000L), points.last())
        assertEquals(9_197_100L, points.last().marketMinor)
    }

    @Test
    fun `se proyecta con precision y se redondean los empates negativos hacia arriba`() {
        val negative = PortfolioProjection(-150L, 0L, null)
        assertEquals(-100L, projectWealth(negative, 1, BigDecimal.ZERO, 0L).last().valueMinor)
    }
}
