package com.mipatrimonio.app.domain

import com.mipatrimonio.app.domain.calc.AccountBalance
import com.mipatrimonio.app.domain.calc.AccountShare
import com.mipatrimonio.app.domain.calc.BudgetCalculator
import com.mipatrimonio.app.domain.calc.LiquidityBalanceCalculator
import com.mipatrimonio.app.domain.calc.LiquidityMovement
import com.mipatrimonio.app.domain.calc.NetWorthCalculator
import com.mipatrimonio.app.domain.calc.StatsCalculator
import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.AccountType
import com.mipatrimonio.app.domain.model.Budget
import com.mipatrimonio.app.domain.model.BudgetCategoryRule
import com.mipatrimonio.app.domain.model.BudgetPeriod
import com.mipatrimonio.app.domain.model.Transaction
import com.mipatrimonio.app.domain.model.TransactionSource
import com.mipatrimonio.app.domain.model.TransactionType
import com.mipatrimonio.app.domain.usecase.HistoryCalculator
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

class AccountShareTest {
    @Test fun `aplica porcentaje exacto y redondeo simetrico`() {
        assertEquals(1_001L, AccountShare.applyShare(1_001, 10_000))
        assertEquals(501L, AccountShare.applyShare(1_001, 5_000))
        assertEquals(-501L, AccountShare.applyShare(-1_001, 5_000))
        assertEquals(0L, AccountShare.applyShare(99_999, 0))
        assertEquals(3_333L, AccountShare.applyShare(10_000, 3_333))
    }

    @Test fun `patrimonio actual e historico ponderan cada cuenta antes de sumar`() {
        val personal = account("personal", 100_000, 10_000)
        val joint = account("joint", 60_000, 5_000)
        assertEquals(
            130_000L,
            NetWorthCalculator.compute("EUR", listOf(AccountBalance(personal, 100_000), AccountBalance(joint, 60_000))).cashMinor,
        )
        assertEquals(
            100_000L,
            NetWorthCalculator.compute("EUR", listOf(AccountBalance(personal, 100_000), AccountBalance(joint.copy(shareBasisPoints = 0), 60_000))).cashMinor,
        )
        val date = LocalDate.of(2026, 1, 31)
        val income = transaction("income", "joint", TransactionType.INGRESO, 20_000, date)
        assertEquals(
            140_000L,
            HistoryCalculator.netWorthSeries("EUR", listOf(personal, joint), listOf(income), emptyList(), listOf(date), date).single().totalMinor,
        )
        assertEquals(
            5_000L,
            LiquidityBalanceCalculator.total(listOf(LiquidityMovement("l", "joint", date, 10_000)), mapOf("joint" to 5_000), date),
        )
    }

    @Test fun `estadisticas y presupuesto ponderan cada apunte y conservan cien por cien`() {
        val today = LocalDate.of(2026, 1, 31)
        val joint = account("joint", 0, 5_000)
        val personal = account("personal", 0, 10_000)
        val transactions = listOf(
            transaction("joint-expense", "joint", TransactionType.GASTO, 8_000, today, "food"),
            transaction("personal-expense", "personal", TransactionType.GASTO, 8_000, today, "food"),
            transaction("income", "personal", TransactionType.INGRESO, 20_000, today),
        )
        val weighted = AccountShare.weightedTransactions(transactions, listOf(joint, personal))
        val totals = StatsCalculator.totals(weighted, "EUR", today..today, today)
        assertEquals(20_000L, totals.incomeMinor)
        assertEquals(12_000L, totals.expenseMinor)
        assertEquals(12_000L, StatsCalculator.expenseByCategory(weighted, emptyList(), "EUR", today..today, today).single().amountMinor)
        val budget = Budget(
            "b", "Comida", 50_000, "EUR", BudgetPeriod.MENSUAL, today.withDayOfMonth(1), null, 90,
            listOf(BudgetCategoryRule("food", true)), false,
        )
        assertEquals(12_000L, BudgetCalculator.status(budget, weighted, emptyList(), today, today).spentMinor)
        assertEquals(listOf(4_000L, 8_000L), BudgetCalculator.matchingTransactions(budget, weighted, emptyList(), today..today, today).map { it.amountMinor })
    }

    private fun account(id: String, initial: Long, share: Int) = Account(
        id, id, AccountType.CORRIENTE, "EUR", initial, false, 1, shareBasisPoints = share,
    )

    private fun transaction(
        id: String,
        accountId: String,
        type: TransactionType,
        amount: Long,
        date: LocalDate,
        categoryId: String? = null,
    ) = Transaction(
        id, type, amount, "EUR", date, accountId, categoryId, "", "", "",
        TransactionSource.MANUAL, 1, 1,
    )
}
