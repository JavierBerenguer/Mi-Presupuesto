package com.mipatrimonio.app.domain.calc

import com.mipatrimonio.app.domain.model.Category
import com.mipatrimonio.app.domain.model.InvestmentKind
import com.mipatrimonio.app.domain.model.Transaction
import com.mipatrimonio.app.domain.model.TransactionSource
import com.mipatrimonio.app.domain.model.TransactionType
import java.time.LocalDate

data class InvestmentAmounts(
    val investedMinor: Long = 0L,
    val withdrawnMinor: Long = 0L,
    val returnsMinor: Long = 0L,
)

object InvestmentStats {
    /** [productNames]: nombre del producto por id de operación; pasa a ser la descripción. */
    fun budgetTransactions(
        flows: List<InvestmentCashFlow>,
        categories: List<Category>,
        productNames: Map<String, String> = emptyMap(),
    ): List<Transaction> {
        val categoryByKind = categories.mapNotNull { category ->
            category.investmentKind?.let { it to category.id }
        }.toMap()
        return flows.map { flow ->
            Transaction(
                id = "inversion:${flow.id}",
                type = when (flow.kind) {
                    InvestmentKind.COMPRA, InvestmentKind.COMISION -> TransactionType.GASTO
                    InvestmentKind.VENTA, InvestmentKind.DIVIDENDO -> TransactionType.INGRESO
                },
                amountMinor = flow.amountMinor,
                currency = "EUR",
                date = flow.date,
                accountId = flow.accountId,
                categoryId = categoryByKind[flow.kind],
                description = productNames[flow.id].orEmpty(),
                merchant = "",
                notes = "",
                source = TransactionSource.RECURRENTE,
                createdAt = 0L,
                updatedAt = 0L,
                investmentKind = flow.kind,
            )
        }
    }

    fun statTransactions(flows: List<InvestmentCashFlow>, categories: List<Category>): List<Transaction> =
        budgetTransactions(
            flows.filter { it.kind == InvestmentKind.DIVIDENDO || it.kind == InvestmentKind.COMISION }, categories,
        )

    fun netInvestedMinor(
        flows: List<InvestmentCashFlow>,
        range: ClosedRange<LocalDate>,
        accountIds: Set<String>,
    ): Long = breakdownMinor(flows, range, accountIds).let {
        Math.subtractExact(it.investedMinor, it.withdrawnMinor)
    }

    fun breakdownMinor(
        flows: List<InvestmentCashFlow>,
        range: ClosedRange<LocalDate>,
        accountIds: Set<String>,
    ): InvestmentAmounts = flows.asSequence()
        .filter { it.date in range && it.accountId in accountIds }
        .fold(InvestmentAmounts()) { totals, flow ->
            when (flow.kind) {
                InvestmentKind.COMPRA -> totals.copy(investedMinor = Math.addExact(totals.investedMinor, flow.amountMinor))
                InvestmentKind.VENTA -> totals.copy(withdrawnMinor = Math.addExact(totals.withdrawnMinor, flow.amountMinor))
                InvestmentKind.DIVIDENDO -> totals.copy(returnsMinor = Math.addExact(totals.returnsMinor, flow.amountMinor))
                InvestmentKind.COMISION -> totals
            }
        }
}
