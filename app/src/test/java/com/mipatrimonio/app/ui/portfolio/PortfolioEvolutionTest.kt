package com.mipatrimonio.app.ui.portfolio

import com.mipatrimonio.app.data.sync.PortfolioHistoryPoint
import com.mipatrimonio.app.domain.usecase.NetWorthPoint
import com.mipatrimonio.app.domain.usecase.Period
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class PortfolioEvolutionTest {
    private val today = LocalDate.of(2026, 12, 23)

    @Test
    fun periodUsesLastAvailableValueAtEachSampleDate() {
        val history = listOf(
            PortfolioHistoryPoint(LocalDate.of(2026, 9, 20), 100_00L),
            PortfolioHistoryPoint(LocalDate.of(2026, 11, 12), 160_00L),
            PortfolioHistoryPoint(LocalDate.of(2026, 12, 20), 140_00L),
        )
        assertEquals(
            listOf(
                NetWorthPoint(LocalDate.of(2026, 10, 31), 100_00L),
                NetWorthPoint(LocalDate.of(2026, 11, 30), 160_00L),
                NetWorthPoint(today, 140_00L),
            ),
            buildPortfolioEvolution(history, Period.TRES_MESES, today),
        )
        assertEquals(4, buildPortfolioEvolution(history, Period.TODO, today).size)
    }

    @Test
    fun unavailableHistoryIsEmpty() {
        assertTrue(buildPortfolioEvolution(null, Period.ANIO, today).isEmpty())
        assertTrue(buildPortfolioEvolution(emptyList(), Period.MES, today).isEmpty())
    }

    @Test
    fun singlePointDoesNotCreateValuesBeforeHistory() {
        val history = listOf(PortfolioHistoryPoint(today, 120_00L))
        assertEquals(listOf(NetWorthPoint(today, 120_00L)), buildPortfolioEvolution(history, Period.ANIO, today))
    }
}
