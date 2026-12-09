package com.mipatrimonio.app.domain.usecase

import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.AccountBalanceRecord
import com.mipatrimonio.app.domain.calc.BalanceCalculator
import com.mipatrimonio.app.domain.calc.AccountShare
import com.mipatrimonio.app.domain.model.MovementStatus
import com.mipatrimonio.app.domain.model.Transaction
import com.mipatrimonio.app.domain.model.Transfer
import com.mipatrimonio.app.domain.model.movementStatus
import java.time.LocalDate
import java.time.YearMonth

data class NetWorthPoint(val date: LocalDate, val totalMinor: Long)

object HistoryCalculator {
    fun netWorthSeries(
        baseCurrency: String,
        accounts: List<Account>,
        transactions: List<Transaction>,
        transfers: List<Transfer>,
        dates: List<LocalDate>,
        today: LocalDate,
        balanceRecords: List<AccountBalanceRecord> = emptyList(),
    ): List<NetWorthPoint> {
        val included = accounts.filter { !it.archived && it.currency == baseCurrency }
        return dates.filter { movementStatus(it, today) == MovementStatus.EJECUTADO }.map { date ->
            val total = included.fold(0L) { value, account ->
                val balance = BalanceCalculator.balance(
                    account, transactions, transfers, date, balanceRecords = balanceRecords,
                )
                Math.addExact(value, AccountShare.applyShare(balance, account.shareBasisPoints))
            }
            NetWorthPoint(date, total)
        }
    }

    fun sampleDates(period: Period, today: LocalDate, firstActivity: LocalDate?): List<LocalDate> {
        if (period == Period.MES) return (1..today.dayOfMonth).map { today.withDayOfMonth(it) }
        val months = period.barMonths(today, firstActivity)
        return (months - 1 downTo 0).map { back ->
            val end = YearMonth.from(today).minusMonths(back.toLong()).atEndOfMonth()
            if (end > today) today else end
        }
    }
}
