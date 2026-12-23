package com.mipatrimonio.app.domain

import com.mipatrimonio.app.domain.TestData.account
import com.mipatrimonio.app.domain.TestData.transfer
import com.mipatrimonio.app.domain.calc.AccountBalance
import com.mipatrimonio.app.domain.calc.NetWorthCalculator
import com.mipatrimonio.app.domain.usecase.HistoryCalculator
import com.mipatrimonio.app.domain.usecase.SnapshotBuilder
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

class NetWorthArchivedTest {
    private val today = LocalDate.of(2026, 3, 20)

    @Test fun `archivadas con saldo positivo negativo o cero no cuentan ni avisan divisa`() {
        val netWorth = NetWorthCalculator.compute("EUR", listOf(
            AccountBalance(account("active", initial = 40_00), 40_00),
            AccountBalance(account("positive", initial = 20_00, archived = true), 20_00),
            AccountBalance(account("negative", initial = -30_00, archived = true), -30_00),
            AccountBalance(account("zero", archived = true), 0L),
            AccountBalance(account("dollars", initial = 50_00, currency = "USD", archived = true), 50_00),
        ))
        assertEquals(40_00L, netWorth.cashMinor)
        assertEquals(40_00L, netWorth.cashByType.values.single())
        assertEquals(emptySet<String>(), netWorth.excludedCurrencies)
    }

    @Test fun `transferencia hacia archivada reduce patrimonio e historico`() {
        val accounts = listOf(account("active", initial = 100_00), account("old", archived = true))
        val moves = listOf(transfer("active", "old", 25_00, date = today))
        val snapshot = SnapshotBuilder.build("EUR", accounts, emptyList(), moves, today)
        val series = HistoryCalculator.netWorthSeries("EUR", accounts, emptyList(), moves, listOf(today), today)
        assertEquals(75_00L, snapshot.netWorth.cashMinor)
        assertEquals(75_00L, series.single().totalMinor)
    }
}
