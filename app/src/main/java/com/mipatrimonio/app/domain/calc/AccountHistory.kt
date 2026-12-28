package com.mipatrimonio.app.domain.calc

import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.AccountBalanceRecord
import com.mipatrimonio.app.domain.model.Transaction
import com.mipatrimonio.app.domain.model.Transfer
import java.time.LocalDate
import java.time.YearMonth

/** Saldo de una cuenta la víspera de su primer apunte y al cierre de cada mes acabado. */
fun accountHistoryValues(
    account: Account,
    transactions: List<Transaction>,
    transfers: List<Transfer>,
    liquidityMovements: List<LiquidityMovement>,
    balanceRecords: List<AccountBalanceRecord>,
    currentDate: LocalDate,
): List<Pair<LocalDate, Long>> {
    if (!account.useInApp) return emptyList()
    val activityDates = mutableListOf<LocalDate>()
    transactions.forEach {
        if (it.accountId == account.id) activityDates.add(it.date)
    }
    transfers.forEach {
        if (it.fromAccountId == account.id || it.toAccountId == account.id) activityDates.add(it.date)
    }
    liquidityMovements.forEach {
        if (it.accountId == account.id) activityDates.add(it.date)
    }
    val firstActivityDate = activityDates.minOrNull() ?: return emptyList()
    val firstMonth = YearMonth.from(firstActivityDate)
    val lastClosedMonth = YearMonth.from(currentDate).minusMonths(1)
    val history = mutableListOf<Pair<LocalDate, Long>>()
    val includedDates = mutableSetOf<LocalDate>()
    val openingDate = firstActivityDate.minusDays(1)
    if (openingDate.isBefore(currentDate)) {
        val openingBalance = BalanceCalculator.balance(
            account, transactions, transfers, openingDate, liquidityMovements, balanceRecords,
        )
        history += openingDate to openingBalance
        includedDates.add(openingDate)
    }
    var month = firstMonth
    while (!month.isAfter(lastClosedMonth)) {
        val date = month.atEndOfMonth()
        if (includedDates.add(date)) {
            val balance = BalanceCalculator.balance(
                account, transactions, transfers, date, liquidityMovements, balanceRecords,
            )
            history += date to balance
        }
        month = month.plusMonths(1)
    }
    return history
}
