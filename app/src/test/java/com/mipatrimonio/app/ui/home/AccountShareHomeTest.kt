package com.mipatrimonio.app.ui.home

import com.mipatrimonio.app.domain.calc.BalanceCalculator
import com.mipatrimonio.app.domain.calc.LiquidityMovement
import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.AccountType
import com.mipatrimonio.app.domain.model.Transaction
import com.mipatrimonio.app.domain.model.TransactionSource
import com.mipatrimonio.app.domain.model.TransactionType
import com.mipatrimonio.app.domain.usecase.Period
import java.math.BigDecimal
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

class AccountShareHomeTest {
    @Test fun `inicio pondera estadisticas tasa ahorro y colchon sin alterar saldo real`() {
        val today = LocalDate.of(2026, 3, 15)
        val personal = account("personal", 100_000, 10_000)
        val joint = account("joint", 60_000, 5_000)
        val transactions = listOf(
            transaction("joint-expense", "joint", TransactionType.GASTO, 8_000, today),
            transaction("personal-expense", "personal", TransactionType.GASTO, 8_000, today),
            transaction("income", "personal", TransactionType.INGRESO, 20_000, today),
            transaction("previous", "joint", TransactionType.GASTO, 10_000, LocalDate.of(2026, 2, 10)),
        )

        val state = buildHomeState(
            "EUR", listOf(personal, joint), transactions, emptyList(), emptyList(), emptyList(),
            today, Period.MES,
            liquidityMovements = listOf(LiquidityMovement("rumbo", "joint", today, 10_000)),
        )

        assertEquals(20_000L, state.monthTotals.incomeMinor)
        assertEquals(12_000L, state.monthTotals.expenseMinor)
        assertEquals(BigDecimal("40.0"), state.savingRatePercent)
        assertEquals(5_000L, state.liquidityCushion?.averageLivingExpenseMinor)
        assertEquals(138_000L, state.displayedCashMinor)
        assertEquals(138_000L, state.netWorthSeries.last().totalMinor)
        assertEquals(42_000L, BalanceCalculator.balance(joint, transactions, emptyList(), today))
        assertEquals(8_000L, transactions.first().amountMinor)
    }

    private fun account(id: String, initial: Long, share: Int) = Account(
        id, id, AccountType.CORRIENTE, "EUR", initial, false, 1, shareBasisPoints = share,
    )

    private fun transaction(id: String, accountId: String, type: TransactionType, amount: Long, date: LocalDate) = Transaction(
        id, type, amount, "EUR", date, accountId, null, "", "", "", TransactionSource.MANUAL, 1, 1,
    )
}
