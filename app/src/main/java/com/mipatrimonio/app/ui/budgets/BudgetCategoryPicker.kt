package com.mipatrimonio.app.ui.budgets

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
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

/** Selector múltiple. [savedRules] son las reglas del presupuesto guardado, vacías si es nuevo. */
@Composable
internal fun BudgetCategoryPicker(
    categories: List<Category>,
    rules: List<BudgetCategoryRule>,
    savedRules: List<BudgetCategoryRule>,
    onRulesChange: (List<BudgetCategoryRule>) -> Unit,
    onBack: () -> Unit,
    onDone: () -> Unit,
) {
    val offered = offeredBudgetCategories(categories, rules, savedRules)
    CategoryPickerBody(
        title = stringResource(R.string.pres_select_categories),
        categories = offered,
        allCategories = categories,
        frequentCategories = emptyList(),
        onCategoryClick = { onRulesChange(toggleBudgetCategory(it, offered, rules, savedRules)) },
        onBack = onBack,
        toggleState = { budgetSelection(it, offered, rules) },
        header = {
            Column(Modifier.padding(horizontal = 16.dp)) {
                Text(budgetSelectionLabel(categories, rules), style = MaterialTheme.typography.titleSmall)
                if (rules.isEmpty()) {
                    Text(
                        stringResource(R.string.pres_all_categories_hint),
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
    Surface(Modifier.fillMaxWidth().imePadding()) {
        Column {
            HorizontalDivider(color = MaterialTheme.colorScheme.outline)
            Row(
                Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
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
    }
}
