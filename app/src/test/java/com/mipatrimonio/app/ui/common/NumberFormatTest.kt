package com.mipatrimonio.app.ui.common

import com.mipatrimonio.app.ui.components.withVariationSign
import com.mipatrimonio.app.ui.portfolio.variationPercent
import java.math.BigDecimal
import org.junit.Assert.assertEquals
import org.junit.Test

class NumberFormatTest {
    @Test
    fun `los decimales llevan punto y no sobran ceros`() {
        assertEquals("16.42", formatDecimal(BigDecimal("16.4200")))
        assertEquals("80", formatDecimal(BigDecimal("80.00")))
        assertEquals("0.00012345", formatDecimal(BigDecimal("0.00012345"), maxDecimals = 8))
    }

    @Test
    fun `los importes del eje se abrevian`() {
        assertEquals("45 mil", compactAmount(4_500_000L, "EUR"))
        assertEquals("2.5 mil", compactAmount(250_000L, "EUR"))
        assertEquals("1.2 M", compactAmount(120_000_000L, "EUR"))
        assertEquals("-500", compactAmount(-50_000L, "EUR"))
    }

    @Test
    fun `la variacion lleva flecha y un solo signo`() {
        assertEquals("▲ +5 €", withVariationSign(5L, "5 €"))
        assertEquals("▲ +5 €", withVariationSign(5L, "+5 €"))
        assertEquals("▼ −5 €", withVariationSign(-5L, "-5 €"))
        assertEquals("▼ −5 €", withVariationSign(-5L, "−5 €"))
        assertEquals("0 €", withVariationSign(0L, "0 €"))
    }

    @Test
    fun `un porcentaje que se redondea a cero no lleva signo ni flecha`() {
        assertEquals("0 %", variationPercent(BigDecimal("0.00004")))
        assertEquals("0 %", variationPercent(BigDecimal("-0.00004")))
        assertEquals("▲ +16.42 %", variationPercent(BigDecimal("0.1642")))
        assertEquals("▼ −3.38 %", variationPercent(BigDecimal("-0.03375")))
    }
}
