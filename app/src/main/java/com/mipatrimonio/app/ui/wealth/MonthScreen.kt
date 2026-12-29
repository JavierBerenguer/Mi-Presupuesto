package com.mipatrimonio.app.ui.wealth

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.mipatrimonio.app.R
import com.mipatrimonio.app.data.sync.PortfolioMonth
import com.mipatrimonio.app.data.sync.PortfolioMonthComponent
import com.mipatrimonio.app.data.sync.PortfolioSummary
import com.mipatrimonio.app.domain.model.MoneyMath
import com.mipatrimonio.app.ui.budgets.MonthPicker
import com.mipatrimonio.app.ui.common.appViewModel
import com.mipatrimonio.app.ui.common.charts.ChartSeries
import com.mipatrimonio.app.ui.common.charts.SimpleBarChart
import com.mipatrimonio.app.ui.components.SectionCard
import com.mipatrimonio.app.ui.components.MissingWealthBlock
import com.mipatrimonio.app.ui.components.WealthAmounts
import com.mipatrimonio.app.ui.components.WealthNote
import com.mipatrimonio.app.ui.components.WealthPage
import com.mipatrimonio.app.ui.components.WealthRow
import com.mipatrimonio.app.ui.components.WealthRows
import com.mipatrimonio.app.ui.components.WealthViewModel
import com.mipatrimonio.app.ui.components.amountColor
import java.math.RoundingMode
import java.time.format.DateTimeFormatter

private val shortMonthFormat = DateTimeFormatter.ofPattern("MM/yy")

@Composable
internal fun MonthScreen(
    onConnect: () -> Unit,
    viewModel: WealthViewModel = appViewModel { c -> WealthViewModel(c.sync, c.settings, c.prices) },
) {
    WealthPage(R.string.wealth_month, viewModel, onConnect) { summary, amounts ->
        MonthContent(summary, amounts)
    }
}

@Composable
internal fun MonthContent(summary: PortfolioSummary, amounts: WealthAmounts) {
    val detail = summary.detail
    val months = detail?.months
    if (detail == null || months.isNullOrEmpty()) {
        MissingWealthBlock(amounts)
    } else {
        PublishedMonthContent(months, detail.names, amounts)
    }
}

@Composable
private fun PublishedMonthContent(months: List<PortfolioMonth>, names: Map<String, String>, amounts: WealthAmounts) {
    var selectedMonth by rememberSaveable { mutableStateOf<String?>(null) }
    val index = months.indexOfFirst { it.month.toString() == selectedMonth }.takeIf { it >= 0 } ?: months.lastIndex
    val month = months[index]
    MonthPicker(
        month = month.month,
        previous = { selectedMonth = months[index - 1].month.toString() },
        next = { selectedMonth = months[index + 1].month.toString() },
        hasPrevious = index > 0,
        hasNext = index < months.lastIndex,
    )
    SectionCard {
        WealthNote(stringResource(
            if (month.month == months.last().month) R.string.wealth_month_current_change else R.string.wealth_month_change,
        ))
        Text(
            amounts.signed(month.changeMinor),
            style = MaterialTheme.typography.headlineLarge,
            color = amountColor(month.changeMinor, amounts.hidden),
        )
        WealthNote(stringResource(R.string.wealth_month_from_to, amounts.money(month.startMinor), amounts.money(month.endMinor)))
        month.returnRate?.let { rate ->
            val percentage = rate.movePointRight(2).setScale(2, RoundingMode.HALF_UP)
            val formatted = MoneyMath.formatNumber(percentage, 2, 2, RoundingMode.HALF_UP)
            val signed = if (percentage.signum() >= 0) "+$formatted" else formatted
            val label = stringResource(R.string.wealth_percent, signed)
            WealthNote(stringResource(R.string.wealth_month_return, label))
        }
        if (month.newMinor != 0L) {
            WealthNote(stringResource(R.string.wealth_month_new, amounts.money(month.newMinor)))
        }
        WealthRows {
            WealthRow(
                stringResource(R.string.wealth_savings), amounts.signed(month.savingsMinor),
                note = stringResource(R.string.wealth_savings_note),
            )
            MonthDivider()
            WealthRow(
                stringResource(R.string.wealth_market_full), amounts.signed(month.marketMinor),
                note = stringResource(R.string.wealth_market_note),
                valueColor = amountColor(month.marketMinor, amounts.hidden),
            )
            monthlyMovements(month).forEach { (kind, amount) ->
                val (label, note) = when (kind) {
                    MonthlyMovement.PURCHASES -> R.string.wealth_purchases to R.string.wealth_purchases_note
                    MonthlyMovement.SALES -> R.string.wealth_sales to R.string.wealth_sales_note
                    MonthlyMovement.RETURNS -> R.string.wealth_returns to R.string.wealth_returns_note
                }
                MonthDivider()
                WealthRow(stringResource(label), amounts.money(amount), note = stringResource(note))
            }
        }
    }
    val components = remember(month) { orderedComponents(month) }
    if (components.isNotEmpty()) {
        SectionCard(title = stringResource(R.string.wealth_components)) {
            var expanded by rememberSaveable(month.month.toString()) { mutableStateOf<String?>(null) }
            WealthRows {
                components.forEachIndexed { index, component ->
                    if (index > 0) MonthDivider()
                    val open = expanded == component.id
                    val name = if (component.id == "fuera_cuentas") stringResource(R.string.wealth_component_outside_accounts)
                    else names[component.id] ?: component.id
                    val action = stringResource(if (open) R.string.wealth_component_collapse else R.string.wealth_component_expand)
                    Row(
                        Modifier.clickable(role = Role.Button, onClickLabel = action) {
                            expanded = if (open) null else component.id
                        },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        WealthRow(
                            name,
                            amounts.money(component.endMinor),
                            modifier = Modifier.weight(1f),
                            valueNote = amounts.signed(component.changeMinor).takeUnless { amounts.hidden },
                            valueNoteColor = amountColor(component.changeMinor, amounts.hidden),
                        )
                        Icon(
                            if (open) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                            contentDescription = null,
                            modifier = Modifier.padding(start = 4.dp).size(20.dp),
                        )
                    }
                    if (open) ComponentBreakdown(component, amounts)
                }
            }
        }
    }
    MonthHistory(months.takeLast(18), amounts)
}

@Composable
private fun ComponentBreakdown(component: PortfolioMonthComponent, amounts: WealthAmounts) {
    Column(Modifier.padding(start = 12.dp)) {
        BreakdownRow(R.string.wealth_component_start, amounts.money(component.startMinor))
        val movements = listOf(
            R.string.wealth_savings to component.savingsMinor,
            R.string.wealth_purchases to component.purchasesMinor,
            R.string.wealth_sales to component.salesMinor,
            R.string.wealth_market to component.marketMinor,
            R.string.wealth_component_new to component.newMinor,
        )
        movements.filter { (_, amount) -> amount != 0L }.forEach { (label, amount) ->
            val value = if (label == R.string.wealth_savings || label == R.string.wealth_market) amounts.signed(amount)
            else amounts.money(amount)
            BreakdownRow(label, value)
        }
        BreakdownRow(R.string.wealth_component_close, amounts.money(component.endMinor))
    }
}

@Composable
private fun BreakdownRow(@StringRes title: Int, value: String) {
    WealthRow(stringResource(title), value)
}

@Composable
private fun MonthDivider() {
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
private fun MonthHistory(months: List<PortfolioMonth>, amounts: WealthAmounts) {
    SectionCard(title = stringResource(R.string.wealth_effort_history)) {
        if (amounts.hidden) {
            WealthNote(stringResource(R.string.wealth_amounts_hidden_chart))
        } else {
            val savings = stringResource(R.string.wealth_savings)
            val market = stringResource(R.string.wealth_market)
            val template = stringResource(R.string.wealth_bar_values)
            val colors = MaterialTheme.colorScheme
            val series = listOf(
                ChartSeries(savings, months.map(PortfolioMonth::savingsMinor), colors.tertiary),
                ChartSeries(market, months.map(PortfolioMonth::marketMinor), colors.primary),
            )
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                series.forEach { ChartLegend(it.name, it.color) }
            }
            SimpleBarChart(
                labels = months.map { it.month.format(shortMonthFormat) },
                series = series,
                describeValue = { month, values ->
                    String.format(template, month, savings, amounts.signed(values[0].value), market, amounts.signed(values[1].value))
                },
            )
        }
    }
}
