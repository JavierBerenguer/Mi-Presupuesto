package com.mipatrimonio.app.ui.portfolio

import com.mipatrimonio.app.data.sync.PortfolioHistoryPoint
import com.mipatrimonio.app.domain.usecase.NetWorthPoint
import com.mipatrimonio.app.ui.home.EvolutionSeries
import com.mipatrimonio.app.ui.home.buildEvolutionSeries
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class PortfolioEvolutionTest {
    private val today = LocalDate.of(2026, 12, 23)

    @Test
    fun `la compra se refleja desde el cargo y el patrimonio solo pierde la comision hasta actualizar el precio`() {
        val history = listOf(
            PortfolioHistoryPoint(today.minusDays(3), 100_00L),
            PortfolioHistoryPoint(today.minusDays(2), 149_00L),
            PortfolioHistoryPoint(today, 152_00L),
        )
        val liquidity = (3L downTo 0L).map { days ->
            NetWorthPoint(today.minusDays(days), if (days == 3L) 200_00L else 150_00L)
        }
        val portfolio = buildPortfolioEvolution(history, PortfolioPeriod.TODO, today)
        assertEquals(listOf(100_00L, 149_00L, 149_00L, 152_00L), portfolio.map { it.totalMinor })
        assertEquals(portfolio, buildEvolutionSeries(liquidity, history, EvolutionSeries.INVESTMENT))
        val netWorth = buildEvolutionSeries(liquidity, history, EvolutionSeries.TOTAL)
        assertEquals(listOf(300_00L, 299_00L, 299_00L, 302_00L), netWorth.map { it.totalMinor })
    }

    @Test
    fun `cada periodo empieza el mismo dia que en la web`() {
        val last = LocalDate.of(2026, 1, 3)
        val history = (0L..400L).map { PortfolioHistoryPoint(last.minusDays(it), 100_00L + it) }
        val starts = PortfolioPeriod.entries.associateWith { buildPortfolioEvolution(history, it, today).first().date }
        assertEquals(
            mapOf(
                PortfolioPeriod.SEMANA to LocalDate.of(2025, 12, 27),
                PortfolioPeriod.MES to LocalDate.of(2025, 12, 4),
                PortfolioPeriod.TRES_MESES to LocalDate.of(2025, 10, 4),
                PortfolioPeriod.SEIS_MESES to LocalDate.of(2025, 7, 5),
                PortfolioPeriod.ANIO_ACTUAL to LocalDate.of(2025, 12, 31),
                PortfolioPeriod.ANIO to LocalDate.of(2025, 1, 3),
                PortfolioPeriod.TODO to LocalDate.of(2024, 11, 29),
            ),
            starts,
        )
        assertEquals(8, buildPortfolioEvolution(history, PortfolioPeriod.SEMANA, today).size)
    }

    @Test
    fun `con precios del movil la semana cuenta desde la ultima publicacion y rellena los dias que faltan`() {
        val published = LocalDate.of(2026, 12, 10)
        val history = (0L..20L).map { PortfolioHistoryPoint(published.minusDays(it), 100_00L) } +
            PortfolioHistoryPoint(today, 120_00L)
        val week = buildPortfolioEvolution(history, PortfolioPeriod.SEMANA, today, published)
        assertEquals((0L..20L).map { LocalDate.of(2026, 12, 3).plusDays(it) }, week.map { it.date })
        assertEquals(listOf(100_00L, 120_00L), week.takeLast(2).map { it.totalMinor })
    }

    @Test
    fun `la curva empieza en la primera compra`() {
        val history = listOf(0L, 0L, 50_00L, 0L).mapIndexed { day, value ->
            PortfolioHistoryPoint(LocalDate.of(2026, 12, 1 + day), value)
        }
        assertEquals(
            listOf(NetWorthPoint(LocalDate.of(2026, 12, 3), 50_00L), NetWorthPoint(LocalDate.of(2026, 12, 4), 0L)),
            buildPortfolioEvolution(history, PortfolioPeriod.TODO, today),
        )
    }

    @Test
    fun unavailableHistoryIsEmpty() {
        assertTrue(buildPortfolioEvolution(null, PortfolioPeriod.ANIO, today).isEmpty())
        assertTrue(buildPortfolioEvolution(emptyList(), PortfolioPeriod.MES, today).isEmpty())
    }

    @Test
    fun singlePointDoesNotCreateValuesBeforeHistory() {
        val history = listOf(PortfolioHistoryPoint(today, 120_00L))
        assertEquals(listOf(NetWorthPoint(today, 120_00L)), buildPortfolioEvolution(history, PortfolioPeriod.ANIO, today))
    }
}
