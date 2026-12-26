package com.mipatrimonio.app.ui.common.charts

import org.junit.Assert.assertEquals
import org.junit.Test

class SimpleBarChartTest {
    @Test
    fun signedValuesShareAZeroAxis() {
        val scale = SimpleBarRange(listOf(-25L, 75L), mean = 25L)

        assertEquals(0f, scale.fractionFromTop(75L), 0f)
        assertEquals(0.5f, scale.fractionFromTop(25L), 0f)
        assertEquals(0.75f, scale.fractionFromTop(0L), 0f)
        assertEquals(1f, scale.fractionFromTop(-25L), 0f)
    }

    @Test
    fun rangeHandlesZeroAndBothLongExtremes() {
        assertEquals(1f, SimpleBarRange(listOf(0L), mean = null).fractionFromTop(0L), 0f)
        val scale = SimpleBarRange(listOf(Long.MIN_VALUE, Long.MAX_VALUE), mean = null)

        assertEquals(0f, scale.fractionFromTop(Long.MAX_VALUE), 0f)
        assertEquals(0.5f, scale.fractionFromTop(0L), 0f)
        assertEquals(1f, scale.fractionFromTop(Long.MIN_VALUE), 0f)
    }

    @Test
    fun tapsSelectTheSlotDrawnAtThatPosition() {
        assertEquals(0, barIndexAt(9f, count = 12, width = 120f))
        assertEquals(1, barIndexAt(10f, count = 12, width = 120f))
        assertEquals(10, barIndexAt(100f, count = 12, width = 120f))
        assertEquals(11, barIndexAt(120f, count = 12, width = 120f))
    }
}
