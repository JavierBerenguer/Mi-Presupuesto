package com.mipatrimonio.app.ui.home

import org.junit.Assert.assertEquals
import org.junit.Test

class MonthBarFractionTest {
    @Test
    fun largestAmountFillsTrackAndOtherAmountIsProportional() {
        assertEquals(1f, monthBarFraction(200, 200), 0f)
        assertEquals(0.5f, monthBarFraction(100, 200), 0f)
    }

    @Test
    fun emptyMonthAndOutOfBoundsValuesAreSafe() {
        assertEquals(0f, monthBarFraction(0, 0), 0f)
        assertEquals(0f, monthBarFraction(-1, 200), 0f)
        assertEquals(1f, monthBarFraction(Long.MAX_VALUE, Long.MAX_VALUE), 0f)
    }
}
