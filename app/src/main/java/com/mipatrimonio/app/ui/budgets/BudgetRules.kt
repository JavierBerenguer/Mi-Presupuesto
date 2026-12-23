package com.mipatrimonio.app.ui.budgets

import androidx.compose.ui.state.ToggleableState
import com.mipatrimonio.app.domain.calc.BudgetStatus
import com.mipatrimonio.app.domain.model.Budget
import com.mipatrimonio.app.domain.model.BudgetCategoryRule
import com.mipatrimonio.app.domain.model.Category

/** Global primero; después por consumo descendente; desempate por nombre. */
fun sortStatuses(statuses: List<BudgetStatus>, categoryName: (String?) -> String): List<BudgetStatus> =
    statuses.sortedWith(
        compareBy<BudgetStatus> { it.budget.categoryRules.isNotEmpty() }
            .thenByDescending { it.percentage }
            .thenBy { it.budget.name.lowercase() },
    )

/** Dos presupuestos activos no pueden compartir categoría (o ser ambos globales) y periodo. */
fun isDuplicate(existing: List<Budget>, candidate: Budget): Boolean =
    existing.any {
        it.id != candidate.id && !it.archived &&
            it.name.equals(candidate.name, ignoreCase = true) && it.period == candidate.period &&
            it.startDate == candidate.startDate && it.categoryRules.toSet() == candidate.categoryRules.toSet()
    }

fun usesExpenseWarning(status: BudgetStatus): Boolean =
    status.level != com.mipatrimonio.app.domain.calc.BudgetLevel.NORMAL ||
        status.percentage >= status.budget.alertThresholdPct

private fun BudgetCategoryRule.includes(category: Category): Boolean =
    categoryId == category.id || (includeSubcategories && categoryId == category.parentId)

fun selectedBudgetCategoryCount(categories: List<Category>, rules: List<BudgetCategoryRule>): Int =
    categories.count { category -> rules.any { it.includes(category) } }

fun offeredBudgetCategories(
    categories: List<Category>,
    savedRules: List<BudgetCategoryRule>,
): List<Category> = categories.filter { category ->
    !category.archived || savedRules.any { it.includes(category) }
}

fun budgetSelection(category: Category, categories: List<Category>, rules: List<BudgetCategoryRule>): ToggleableState {
    val own = categories.filter { it.id == category.id || it.parentId == category.id }
    return when (selectedBudgetCategoryCount(own, rules)) {
        0 -> ToggleableState.Off
        own.size -> ToggleableState.On
        else -> ToggleableState.Indeterminate
    }
}

fun toggleBudgetCategory(
    category: Category,
    offered: List<Category>,
    rules: List<BudgetCategoryRule>,
): List<BudgetCategoryRule> {
    val rootId = category.parentId ?: category.id
    val family = offered.filter { it.id == rootId || it.parentId == rootId }
    val selected = family.filter { member -> rules.any { it.includes(member) } }
    val updated = when {
        category.id == rootId -> if (selected.size == family.size) emptyList() else family
        category in selected -> selected - category
        else -> selected + category
    }
    val familyRules = if (updated.size == family.size && updated.any { it.id == rootId }) {
        listOf(BudgetCategoryRule(rootId, true))
    } else {
        updated.map { BudgetCategoryRule(it.id, false) }
    }
    return rules.filter { rule -> rule.categoryId != rootId && family.none { it.id == rule.categoryId } } + familyRules
}
