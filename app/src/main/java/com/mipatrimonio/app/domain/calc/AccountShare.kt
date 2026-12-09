package com.mipatrimonio.app.domain.calc

import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.Transaction
import java.math.BigDecimal
import java.math.RoundingMode

object AccountShare {
    const val FULL = 10_000

    fun applyShare(amountMinor: Long, shareBasisPoints: Int): Long {
        require(shareBasisPoints in 0..FULL) { "El porcentaje de patrimonio debe estar entre 0 y 100" }
        if (shareBasisPoints == FULL) return amountMinor
        return BigDecimal.valueOf(amountMinor)
            .multiply(BigDecimal.valueOf(shareBasisPoints.toLong()))
            .divide(BigDecimal.valueOf(FULL.toLong()), 0, RoundingMode.HALF_UP)
            .longValueExact()
    }

    fun weightedTransactions(transactions: List<Transaction>, accounts: List<Account>): List<Transaction> {
        val shares = accounts.associate { it.id to it.shareBasisPoints }
        return transactions.map { transaction ->
            val share = shares[transaction.accountId] ?: FULL
            if (share == FULL) transaction else transaction.copy(amountMinor = applyShare(transaction.amountMinor, share))
        }
    }

}
