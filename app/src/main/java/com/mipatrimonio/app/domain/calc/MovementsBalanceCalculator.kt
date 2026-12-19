package com.mipatrimonio.app.domain.calc

import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.Transaction
import com.mipatrimonio.app.domain.model.TransactionType
import com.mipatrimonio.app.domain.model.Transfer
import com.mipatrimonio.app.domain.model.MovementStatus
import com.mipatrimonio.app.domain.model.movementStatus
import java.time.LocalDate
import java.time.YearMonth

object MovementsBalanceCalculator {
    fun calculate(
        includedAccounts: List<Account>,
        transactions: List<Transaction>,
        transfers: List<Transfer>,
        selectedMonth: YearMonth,
        baseCurrency: String,
        today: LocalDate,
        liquidityMovements: List<LiquidityMovement> = emptyList(),
    ): Long {
        if (includedAccounts.isEmpty()) return 0L
        val includedById = includedAccounts.associateBy(Account::id)
        val cutoff = minOf(selectedMonth.atEndOfMonth(), today)
        var total = includedAccounts
            .filter { it.currency == baseCurrency }
            .fold(0L) { sum, account -> Math.addExact(sum, account.initialBalanceMinor) }
        total = addTransactionEffect(total, transactions, includedById, baseCurrency) {
            movementStatus(it.date, cutoff) == MovementStatus.EJECUTADO
        }
        total = addTransferEffect(total, transfers, includedById, baseCurrency) {
            movementStatus(it.date, cutoff) == MovementStatus.EJECUTADO
        }
        return addLiquidityEffect(total, liquidityMovements, includedById.keys) {
            movementStatus(it.date, cutoff) == MovementStatus.EJECUTADO
        }
    }

    private fun addTransactionEffect(
        initial: Long,
        transactions: List<Transaction>,
        includedById: Map<String, Account>,
        baseCurrency: String,
        include: (Transaction) -> Boolean,
    ): Long = transactions.fold(initial) { total, transaction ->
        val account = includedById[transaction.accountId]
        if (account?.currency != baseCurrency || transaction.currency != baseCurrency || !include(transaction)) total
        else when (transaction.type) {
            TransactionType.INGRESO -> Math.addExact(total, transaction.amountMinor)
            TransactionType.GASTO -> Math.subtractExact(total, transaction.amountMinor)
        }
    }

    private fun addTransferEffect(
        initial: Long,
        transfers: List<Transfer>,
        includedById: Map<String, Account>,
        baseCurrency: String,
        include: (Transfer) -> Boolean,
    ): Long = transfers.fold(initial) { total, transfer ->
        if (!include(transfer)) return@fold total
        var result = total
        if (includedById[transfer.fromAccountId]?.currency == baseCurrency) {
            result = Math.subtractExact(result, transfer.fromAmountMinor)
        }
        if (includedById[transfer.toAccountId]?.currency == baseCurrency) {
            result = Math.addExact(result, transfer.toAmountMinor)
        }
        result
    }

}
