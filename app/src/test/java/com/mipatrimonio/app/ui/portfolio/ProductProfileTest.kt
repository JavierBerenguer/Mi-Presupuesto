package com.mipatrimonio.app.ui.portfolio

import com.mipatrimonio.app.data.sync.ExposureFraction
import com.mipatrimonio.app.data.sync.PortfolioCurvePoint
import com.mipatrimonio.app.data.sync.PortfolioExposure
import com.mipatrimonio.app.data.sync.PortfolioProduct
import com.mipatrimonio.app.data.sync.PortfolioProfile
import com.mipatrimonio.app.domain.model.MoneyMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate

class ProductProfileTest {
    @Test
    fun `la ganancia total suma lo cobrado a la ganancia al dia`() {
        val (gain, rate) = requireNotNull(totalGain(product(gain = 100_00L), profile(realized = 50_00L, soldCost = 500_00L)))
        assertEquals(150_00L, gain)
        assertEquals(0, BigDecimal("0.1").compareTo(rate))
    }

    @Test
    fun `sin nada cobrado o sin saber el coste no hay ganancia total`() {
        assertNull(totalGain(product(gain = 100_00L), profile(realized = 0L)))
        val (gain, rate) = requireNotNull(totalGain(product(gain = 0L, contributed = 0L), profile(realized = 50_00L, soldCost = 200_00L)))
        assertEquals(50_00L, gain)
        assertEquals(0, BigDecimal("0.25").compareTo(rate))
        assertNull(totalGain(product(gain = 0L, contributed = 0L), profile(realized = 50_00L)))
    }

    @Test
    fun `el periodo se cuenta desde el ultimo dato de la curva`() {
        val curve = listOf("2025-12-24", "2025-12-31", "2026-07-01", "2026-09-30", "2026-12-23")
            .map { PortfolioCurvePoint(LocalDate.parse(it), 1L, null, null) }
        assertEquals(2, curveSince(curve, PortfolioPeriod.TRES_MESES).size)
        assertEquals(4, curveSince(curve, PortfolioPeriod.ANIO_ACTUAL).size)
        assertEquals(5, curveSince(curve, PortfolioPeriod.TODO).size)
        assertEquals(emptyList<PortfolioCurvePoint>(), curveSince(emptyList(), PortfolioPeriod.TODO))
    }

    @Test
    fun `sin saber lo que lleva dentro no se ensena la tarjeta`() {
        fun with(name: String) = listOf(ExposureFraction(name, BigDecimal.ONE)).let { product(0L).copy(exposure = PortfolioExposure(it, it, it)) }
        assertFalse(hasInside(product(0L), profile(0L)))
        assertFalse(hasInside(with("Sin clasificar"), profile(0L)))
        assertTrue(hasInside(with("España"), profile(0L)))
    }

    @Test
    fun `los precios de centimos conservan sus decimales`() {
        assertEquals("0.0123 €", priceText(BigDecimal("0.0123")))
        assertEquals(MoneyMath.format(1_384_60L, "EUR"), priceText(BigDecimal("1384.6")))
    }

    private fun product(gain: Long, contributed: Long = 1_000_00L) = PortfolioProduct(
        "p", "Fondo", "Fondo", 1_100_00L, contributed, gain, BigDecimal.ZERO, null, BigDecimal.ONE, null, BigDecimal.ONE,
    )

    private fun profile(realized: Long, soldCost: Long = 0L) = PortfolioProfile(
        null, null, emptyList(), null, null, null, null, null, realized, soldCost, null, emptyMap(), emptyList(), null,
    )
}
