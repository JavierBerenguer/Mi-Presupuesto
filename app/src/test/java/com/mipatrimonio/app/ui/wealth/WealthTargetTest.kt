package com.mipatrimonio.app.ui.wealth

import com.mipatrimonio.app.data.sync.PortfolioMilestone
import com.mipatrimonio.app.data.sync.WealthTarget
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WealthTargetTest {
    private val milestones = listOf(
        PortfolioMilestone(100L, LocalDate.of(2026, 1, 2)), PortfolioMilestone(200L, null),
    )
    private val goal = WealthTarget(true, 150L, "Entrada")

    @Test fun noMuestraUnRestanteQueDesborda() {
        assertNull(targetProgress(goal, Long.MIN_VALUE, milestones))
    }

    @Test fun objetivoHastaAlcanzarloLuegoHitos() {
        val own = requireNotNull(targetProgress(goal, 75L, milestones))
        assertEquals("Entrada", own.label)
        assertEquals(150L, own.amountMinor)
        assertEquals(75L, own.remainingMinor)
        assertEquals(0, own.fraction.compareTo("0.5".toBigDecimal()))
        val next = requireNotNull(targetProgress(goal, 150L, milestones))
        assertEquals(200L, next.amountMinor)
        assertNull(next.label)
        assertNull(targetProgress(goal, 200L, milestones))
    }

    @Test fun apagadoUsaElSiguienteImporteAunqueSeAlcanzaraEnElPasado() {
        val next = requireNotNull(targetProgress(goal.copy(active = false), -10L, milestones))
        assertEquals(100L, next.amountMinor)
        assertEquals(110L, next.remainingMinor)
        assertEquals(0, next.fraction.signum())
        assertNull(targetProgress(null, 0L, emptyList()))
    }
}
