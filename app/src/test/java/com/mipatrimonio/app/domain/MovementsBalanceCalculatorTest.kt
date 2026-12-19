package com.mipatrimonio.app.domain

import com.mipatrimonio.app.domain.calc.BalanceCalculator
import com.mipatrimonio.app.domain.calc.LiquidityMovement
import com.mipatrimonio.app.domain.calc.MovementsBalanceCalculator
import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.AccountType
import com.mipatrimonio.app.domain.model.Transaction
import com.mipatrimonio.app.domain.model.TransactionSource
import com.mipatrimonio.app.domain.model.TransactionType
import com.mipatrimonio.app.domain.model.Transfer
import java.time.LocalDate
import java.time.YearMonth
import org.junit.Assert.assertEquals
import org.junit.Test

class MovementsBalanceCalculatorTest {
    private val today = LocalDate.of(2026, 3, 15)
    private val included = account("included", 1_000)
    private val other = account("other", 2_000)

    @Test fun `saldo actual acumula hasta fin de mes y transferencias de frontera`() {
        val selectedMonth = YearMonth.of(2026, 2)
        val transactions = listOf(
            tx("before", TransactionType.INGRESO, 100, LocalDate.of(2026, 1, 1)),
            tx("expense", TransactionType.GASTO, 40, LocalDate.of(2026, 2, 2)),
            tx("after", TransactionType.INGRESO, 999, LocalDate.of(2026, 3, 1)),
        )
        val transfers = listOf(
            transfer("out", "included", "other", 300, 300, LocalDate.of(2026, 2, 3)),
            transfer("in", "other", "included", 50, 50, LocalDate.of(2026, 2, 28)),
        )
        assertEquals(810L, calculate(transactions, transfers, selectedMonth = selectedMonth))
    }

    @Test fun `mes en curso y futuro cortan en hoy tambien para liquidez`() {
        val transactions = listOf(
            tx("past", TransactionType.INGRESO, 100, today.minusDays(1)),
            tx("future", TransactionType.INGRESO, 900, today.plusDays(1)),
        )
        val transfers = listOf(
            transfer("past", "included", "other", 20, 20, today),
            transfer("future", "included", "other", 500, 500, today.plusDays(1)),
        )
        val liquidity = listOf(
            LiquidityMovement("past", "included", today, 30),
            LiquidityMovement("future", "included", today.plusDays(1), 700),
        )

        assertEquals(1_110L, calculate(transactions, transfers, liquidityMovements = liquidity))
        assertEquals(
            1_110L,
            calculate(
                transactions,
                transfers,
                selectedMonth = YearMonth.from(today).plusMonths(1),
                liquidityMovements = liquidity,
            ),
        )
    }

    @Test fun `transferencia entre dos incluidas tiene efecto neto cero`() {
        val internal = transfer("internal", "included", "other", 250, 250, today)
        assertEquals(3_000L, calculate(emptyList(), listOf(internal), listOf(included, other)))
    }

    @Test fun `ninguna cuenta devuelve cero y archivada explicita conserva saldo`() {
        assertEquals(0L, calculate(emptyList(), accounts = emptyList()))
        assertEquals(1_000L, calculate(emptyList(), accounts = listOf(included.copy(archived = true))))
    }

    @Test fun `excluye cuentas y apuntes de otra divisa pero usa el importe destino de transferencias`() {
        val usd = account("usd", 8_000, "USD")
        val transactions = listOf(
            tx("wrong-account", TransactionType.INGRESO, 900, today, "usd", "USD"),
            tx("wrong-tx", TransactionType.INGRESO, 700, today, currency = "USD"),
        )
        val transfers = listOf(transfer("foreign-in", "usd", "included", 5_000, 200, today))
        assertEquals(1_200L, calculate(transactions, transfers, listOf(included, usd)))
    }

    @Test fun `coincide con BalanceCalculator para apuntes transferencias y futuros`() {
        val transactions = listOf(
            tx("income", TransactionType.INGRESO, 500, today),
            tx("future", TransactionType.GASTO, 900, today.plusDays(1)),
        )
        val transfers = listOf(transfer("out", "included", "other", 70, 70, today))
        assertEquals(
            BalanceCalculator.balance(included, transactions, transfers, today),
            calculate(transactions, transfers),
        )
    }

    private fun calculate(
        transactions: List<Transaction>,
        transfers: List<Transfer> = emptyList(),
        accounts: List<Account> = listOf(included),
        selectedMonth: YearMonth = YearMonth.from(today),
        liquidityMovements: List<LiquidityMovement> = emptyList(),
    ) = MovementsBalanceCalculator.calculate(
        accounts, transactions, transfers, selectedMonth, "EUR", today, liquidityMovements,
    )

    private fun account(id: String, initial: Long, currency: String = "EUR") =
        Account(id, id, AccountType.CORRIENTE, currency, initial, false, 1)

    private fun tx(
        id: String,
        type: TransactionType,
        amount: Long,
        date: LocalDate,
        accountId: String = "included",
        currency: String = "EUR",
    ) = Transaction(id, type, amount, currency, date, accountId, null, "", "", "", TransactionSource.MANUAL, 1, 1)

    private fun transfer(id: String, from: String, to: String, fromAmount: Long, toAmount: Long, date: LocalDate) =
        Transfer(id, from, to, fromAmount, toAmount, date, "", 1)
}
