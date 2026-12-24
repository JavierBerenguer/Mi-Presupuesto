package com.mipatrimonio.app.ui.budgets

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.mipatrimonio.app.R
import com.mipatrimonio.app.domain.model.BudgetCategoryRule
import com.mipatrimonio.app.domain.model.Category
import com.mipatrimonio.app.ui.movements.CategoryPickerBody
import com.mipatrimonio.app.ui.movements.PickerBottomBar
import com.mipatrimonio.app.ui.components.SectionCard

@Composable
internal fun BudgetCategoryPicker(
    categories: List<Category>,
    rules: List<BudgetCategoryRule>,
    offered: List<Category>,
    onRulesChange: (List<BudgetCategoryRule>) -> Unit,
    onBack: () -> Unit,
    onDone: () -> Unit,
    hideAmounts: Boolean = false,
) {
    CategoryPickerBody(
        title = stringResource(R.string.pres_select_categories),
        categories = offered,
        allCategories = categories,
        frequentCategories = emptyList(),
        onCategoryClick = { onRulesChange(toggleBudgetCategory(it, offered, rules)) },
        onBack = onBack,
        toggleState = { budgetSelection(it, offered, rules) },
        header = {
            SectionCard(Modifier.padding(horizontal = 16.dp)) {
                Text(budgetSelectionLabel(offered, rules), style = MaterialTheme.typography.titleSmall)
                if (rules.isEmpty()) {
                    Text(
                        stringResource(if (hideAmounts) R.string.pres_all_categories_hint_hidden else R.string.pres_all_categories_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        bottomBar = { SelectionBar(onAll = { onRulesChange(emptyList()) }, onDone = onDone) },
    )
}

/** Sin reglas el presupuesto cuenta todas las categorías. */
@Composable
internal fun budgetSelectionLabel(categories: List<Category>, rules: List<BudgetCategoryRule>): String {
    if (rules.isEmpty()) return stringResource(R.string.pres_all_categories)
    val count = selectedBudgetCategoryCount(categories, rules)
    return pluralStringResource(R.plurals.pres_selected_categories, count, count)
}

@Composable
private fun SelectionBar(onAll: () -> Unit, onDone: () -> Unit) {
    PickerBottomBar {
        OutlinedButton(
            onAll, Modifier.weight(1f).heightIn(min = 48.dp),
            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp),
        ) {
            Text(stringResource(R.string.pres_all_categories), textAlign = TextAlign.Center)
        }
        Button(onDone, Modifier.weight(1f).heightIn(min = 48.dp)) {
            Text(stringResource(R.string.common_accept), textAlign = TextAlign.Center)
        }
    }
}
