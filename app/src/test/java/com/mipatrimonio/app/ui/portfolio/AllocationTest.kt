package com.mipatrimonio.app.ui.portfolio

import com.mipatrimonio.app.data.sync.PortfolioAllocationRow
import com.mipatrimonio.app.data.sync.PortfolioAllocationStatus
import java.math.BigDecimal
import org.junit.Assert.assertEquals
import org.junit.Test

class AllocationTest {
    private val rows = listOf(row("Renta variable", 600_00L, "80"), row("Renta fija", 400_00L, "20"))

    @Test
    fun `sin aportacion no reparte nada`() {
        assertEquals(listOf(0L, 0L), distributeContribution(rows, 0L))
        assertEquals(listOf(0L, 0L), distributeContribution(rows, -5L))
    }

    @Test
    fun `si no llega para cuadrar va a lo que falta`() {
        assertEquals(listOf(100_00L, 0L), distributeContribution(rows, 100_00L))
        // Sobre 1100 €, a A le faltan 450 y a B 30; C ya se pasa.
        val several = listOf(row("A", 100_00L, "50"), row("B", 300_00L, "30"), row("C", 600_00L, "20"))
        assertEquals(listOf(93_75L, 6_25L, 0L), distributeContribution(several, 100_00L))
    }

    @Test
    fun `lo que sobra se reparte segun los pesos`() {
        val balanced = listOf(row("A", 800_00L, "80"), row("B", 200_00L, "20"))
        assertEquals(listOf(80_00L, 20_00L), distributeContribution(balanced, 100_00L))
        assertEquals(listOf(80_00L, 20_00L), distributeContribution(balanced.map { it.copy(valueMinor = 0L) }, 100_00L))
    }

    @Test
    fun `un grupo con objetivo cero o sin objetivo no recibe y la suma cuadra al centimo`() {
        val odd = listOf(row("A", 0L, "33.33"), row("B", 0L, "33.33"), row("C", 0L, "33.34"), row("D", 10_00L, "0"), row("E", 5_00L, null))
        val shares = distributeContribution(odd, 100_01L)
        assertEquals(100_01L, shares.sum())
        assertEquals(listOf(0L, 0L), shares.takeLast(2))
        assertEquals(listOf(0L), distributeContribution(listOf(row("E", 5_00L, null)), 100_00L))
    }

    @Test
    fun `el porcentaje despues de aportar cuenta la aportacion en el total`() {
        assertEquals(0, BigDecimal("70").compareTo(percentAfter(rows, rows[0], 800_00L, 1_000_00L)))
        val empty = row("A", 0L, "100")
        assertEquals(0, BigDecimal.ZERO.compareTo(percentAfter(listOf(empty), empty, 0L, 0L)))
    }

    @Test
    fun `la aportacion inicial es el ritmo redondeado a cincuenta`() {
        assertEquals(550_00L, defaultContribution(537_00L))
        assertEquals(500_00L, defaultContribution(null))
        assertEquals(500_00L, defaultContribution(20_00L))
        assertEquals(500_00L, defaultContribution(-300_00L))
    }

    @Test
    fun `la escala de las barras sube a la decena siguiente sin pasar de cien`() {
        assertEquals(90f, barScale(rows, BigDecimal("3")), 0f)
        assertEquals(100f, barScale(listOf(row("A", 1L, "99")), BigDecimal("3")), 0f)
        assertEquals(10f, barScale(listOf(row("A", 0L, "0").copy(currentPercent = null)), BigDecimal.ZERO), 0f)
    }

    private fun row(name: String, value: Long, target: String?) = PortfolioAllocationRow(
        name, value, BigDecimal("50"), target?.let(::BigDecimal), BigDecimal.ZERO, PortfolioAllocationStatus.OK, emptyList(),
    )
}
