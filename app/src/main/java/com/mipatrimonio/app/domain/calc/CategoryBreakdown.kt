package com.mipatrimonio.app.domain.calc

import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.Category
import com.mipatrimonio.app.domain.model.MovementStatus
import com.mipatrimonio.app.domain.model.Transaction
import com.mipatrimonio.app.domain.model.TransactionType
import com.mipatrimonio.app.domain.model.categorySiblingOrder
import com.mipatrimonio.app.domain.model.movementStatus
import java.time.LocalDate
import java.time.YearMonth

fun prepareStatisticsTransactions(
    transactions: List<Transaction>,
    accounts: List<Account>,
    investmentCashFlows: List<InvestmentCashFlow>,
    categories: List<Category>,
): List<Transaction> = AccountShare.weightedTransactions(
    transactions + InvestmentStats.statTransactions(investmentCashFlows, categories), accounts,
)

data class CategoryMonthlyAmounts(
    val directIncomeMinor: Long,
    val directExpenseMinor: Long,
    val incomeMinor: Long,
    val expenseMinor: Long,
) {
    fun directMinor(type: TransactionType): Long = when (type) {
        TransactionType.INGRESO -> directIncomeMinor
        TransactionType.GASTO -> directExpenseMinor
    }

    fun totalMinor(type: TransactionType): Long = when (type) {
        TransactionType.INGRESO -> incomeMinor
        TransactionType.GASTO -> expenseMinor
    }
}

data class CategoryBreakdownNode(
    val category: Category?,
    val children: List<CategoryBreakdownNode>,
    val months: List<CategoryMonthlyAmounts>,
    /** Los de todos los meses de [months], del más reciente al más antiguo. */
    val transactions: List<Transaction>,
)

data class CategoryBreakdownResult(
    val roots: List<CategoryBreakdownNode>,
    val months: List<YearMonth>,
    val totals: List<PeriodTotals>,
) {
    fun find(categoryId: String?): CategoryBreakdownNode? = findNode(roots, categoryId)

    private fun findNode(
        nodes: List<CategoryBreakdownNode>,
        categoryId: String?,
    ): CategoryBreakdownNode? {
        for (node in nodes) {
            if (node.category?.id == categoryId) return node
            findNode(node.children, categoryId)?.let { return it }
        }
        return null
    }
}

object CategoryBreakdown {
    fun calculate(
        transactions: List<Transaction>,
        categories: List<Category>,
        baseCurrency: String,
        month: YearMonth,
        today: LocalDate,
    ): CategoryBreakdownResult {
        val months = (11 downTo 0).map { month.minusMonths(it.toLong()) }
        val range = months.first().atDay(1)..month.atEndOfMonth()
        val categoriesById = categories.associateBy(Category::id)
        val eligible = TransactionGroups.netForStatistics(transactions)
            .filter { it.date in range && movementStatus(it.date, today) == MovementStatus.EJECUTADO }
        val (included, excluded) = eligible.partition { it.currency == baseCurrency }
        val directByCategory = included.groupBy { transaction ->
            transaction.categoryId?.takeIf { it.isNotBlank() && it in categoriesById }
        }.mapValues { (_, entries) -> entries.groupBy { YearMonth.from(it.date) } }
        val excludedByMonth = excluded.groupingBy { YearMonth.from(it.date) }.eachCount()

        val categoriesInOrder = categoriesById.values.sortedWith(categorySiblingOrder)
        val childrenByParent = categoriesInOrder.groupBy { category ->
            category.parentId?.takeIf { it != category.id && it in categoriesById }
        }
        val visited = mutableSetOf<String>()

        fun buildNode(category: Category?): CategoryBreakdownNode {
            val id = category?.id
            val children = if (id == null) emptyList() else {
                visited.add(id)
                childrenByParent[id].orEmpty().filterNot { it.id in visited }.map(::buildNode)
            }
            val direct = directByCategory[id].orEmpty()
            val amounts = months.mapIndexed { index, currentMonth ->
                val entries = direct[currentMonth].orEmpty()
                val income = entries.sumForType(TransactionType.INGRESO)
                val expense = entries.sumForType(TransactionType.GASTO)
                CategoryMonthlyAmounts(
                    directIncomeMinor = income,
                    directExpenseMinor = expense,
                    incomeMinor = children.fold(income) { sum, child ->
                        Math.addExact(sum, child.months[index].incomeMinor)
                    },
                    expenseMinor = children.fold(expense) { sum, child ->
                        Math.addExact(sum, child.months[index].expenseMinor)
                    },
                )
            }
            val entries = (direct.values.flatten().filter { it.amountMinor != 0L } +
                children.flatMap(CategoryBreakdownNode::transactions))
                .sortedWith(compareByDescending(Transaction::date).thenByDescending(Transaction::createdAt))
            return CategoryBreakdownNode(category, children, amounts, entries)
        }

        val roots = buildList {
            childrenByParent[null].orEmpty().forEach { add(buildNode(it)) }
            for (category in categoriesInOrder) {
                if (category.id !in visited) add(buildNode(category))
            }
            add(buildNode(null))
        }
        val totals = months.mapIndexed { index, currentMonth ->
            PeriodTotals(
                incomeMinor = roots.fold(0L) { sum, node -> Math.addExact(sum, node.months[index].incomeMinor) },
                expenseMinor = roots.fold(0L) { sum, node -> Math.addExact(sum, node.months[index].expenseMinor) },
                excludedCount = excludedByMonth[currentMonth] ?: 0,
            )
        }
        return CategoryBreakdownResult(roots, months, totals)
    }

    private fun List<Transaction>.sumForType(type: TransactionType): Long =
        asSequence().filter { it.type == type }.fold(0L) { total, transaction ->
            Math.addExact(total, transaction.amountMinor)
        }
}
