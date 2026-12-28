package com.mipatrimonio.app.domain.calc.motor

import org.junit.Assert.assertEquals
import org.junit.Test

class NumerosTest {
    @Test fun conservaElSumandoPequeno() {
        for (datos in listOf(listOf(1e16, 1.0, -1e16), listOf(1.0, 1e16, -1e16)))
            assertEquals(1.0, datos.suma { it }, 0.0)
        assertEquals(0.0, emptyList<Double>().suma { it }, 0.0)
    }

    @Test fun redondeaElBinarioAlPar() {
        assertEquals(2.67, 2.675.redondea(), 0.0)
        assertEquals(0.12, 0.125.redondea(), 0.0)
        assertEquals(-0.38, (-0.375).redondea(), 0.0)
    }
}
