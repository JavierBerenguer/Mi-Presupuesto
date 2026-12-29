package com.mipatrimonio.app.ui.portfolio

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.mipatrimonio.app.R
import com.mipatrimonio.app.data.sync.PortfolioAnnualProduct
import com.mipatrimonio.app.data.sync.PortfolioAnnualReturns
import com.mipatrimonio.app.data.sync.PortfolioDividendProduct
import com.mipatrimonio.app.data.sync.PortfolioDividends
import com.mipatrimonio.app.data.sync.PortfolioFees
import com.mipatrimonio.app.data.sync.PortfolioIndexComparison
import com.mipatrimonio.app.data.sync.PortfolioRisk
import com.mipatrimonio.app.data.sync.PortfolioSummary
import com.mipatrimonio.app.ui.common.MoneyColors
import com.mipatrimonio.app.ui.common.appViewModel
import com.mipatrimonio.app.ui.common.charts.ChartPoint
import com.mipatrimonio.app.ui.common.charts.SimpleBarChart
import com.mipatrimonio.app.ui.common.formatDate
import com.mipatrimonio.app.ui.common.formatDecimal
import com.mipatrimonio.app.ui.components.Disclosure
import com.mipatrimonio.app.ui.components.MissingWealthBlock
import com.mipatrimonio.app.ui.components.SectionCard
import com.mipatrimonio.app.ui.components.WealthAmounts
import com.mipatrimonio.app.ui.components.WealthNote
import com.mipatrimonio.app.ui.components.WealthPage
import com.mipatrimonio.app.ui.components.WealthRow
import com.mipatrimonio.app.ui.components.WealthRows
import com.mipatrimonio.app.ui.components.WealthViewModel
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.format.DateTimeFormatter
import java.util.Locale

private val DAY_MONTH = DateTimeFormatter.ofPattern("d MMM", Locale.forLanguageTag("es-ES"))

@Composable
internal fun PerformanceScreen(
    onConnect: () -> Unit,
    onOpenPortfolio: () -> Unit,
    viewModel: WealthViewModel = appViewModel { c -> WealthViewModel(c.sync, c.settings, c.prices) },
) {
    WealthPage(R.string.perf_title, viewModel, onConnect) { summary, amounts ->
        PerformanceContent(summary, amounts, onOpenPortfolio)
    }
}

@Composable
internal fun PerformanceContent(summary: PortfolioSummary, amounts: WealthAmounts, onOpenPortfolio: () -> Unit) {
    val detail = summary.detail
    if (detail == null) {
        MissingWealthBlock(amounts)
        return
    }
    AnnualReturnsCard(detail.annualReturns, detail.names)
    IndexCard(detail.indexComparison, onOpenPortfolio)
    val rented = summary.products.filter { it.type.equals("inmueble", ignoreCase = true) }.map { it.id }
    DividendsCard(detail.dividends, detail.names, rented, detail.date?.year, amounts)
    FeesCard(detail.fees, amounts)
}

@Composable
private fun AnnualReturnsCard(annual: PortfolioAnnualReturns?, names: Map<String, String>) {
    SectionCard(title = stringResource(R.string.perf_years)) {
        if (annual == null || annual.years.isEmpty()) {
            WealthNote(stringResource(R.string.perf_years_empty))
            return@SectionCard
        }
        val none = stringResource(R.string.inv_no_data)
        val description = stringResource(R.string.perf_year_value)
        val labels = annual.years.mapIndexed { index, year -> yearLabel(year, annual.partial[index]) }
        fun text(index: Int) = annual.portfolio[index]?.let(::shortPercent) ?: none
        SimpleBarChart(
            points = annual.portfolio.mapIndexed { index, rate -> ChartPoint(labels[index], basisPoints(rate)) },
            describeValue = { String.format(description, it.label, text(labels.indexOf(it.label))) },
            valueLabel = { text(labels.indexOf(it.label)) },
            negativeColor = MoneyColors.negative,
        )
        WealthNote(listOfNotNull(
            stringResource(R.string.perf_years_note),
            if (annual.partial.any { it }) stringResource(R.string.perf_years_partial) else null,
        ).joinToString(" "))
        if (annual.products.isNotEmpty()) Disclosure(stringResource(R.string.inv_by_product)) {
            WealthNote(stringResource(R.string.perf_products_note))
            annual.products.forEach { product ->
                RowDivider()
                ProductYears(product, names[product.id] ?: product.id, labels)
            }
        }
    }
}

@Composable
private fun ProductYears(product: PortfolioAnnualProduct, name: String, labels: List<String>) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(name, style = MaterialTheme.typography.titleMedium)
        // El año más reciente primero: los antiguos suelen ser «aún no lo tenías».
        labels.indices.reversed().forEach { index ->
            val rate = product.returns[index]
            val since = product.since[index]
            Statistic(
                label = if (rate != null && since != null) {
                    stringResource(R.string.ops_note, labels[index], stringResource(R.string.perf_since, since.format(DAY_MONTH)))
                } else labels[index],
                value = when {
                    rate != null -> signedPercent(rate)
                    product.sold[index] -> stringResource(R.string.perf_sold)
                    else -> stringResource(R.string.perf_not_yet)
                },
                color = rateColor(rate),
            )
        }
    }
}

@Composable
private fun IndexCard(comparison: PortfolioIndexComparison?, onOpenPortfolio: () -> Unit) {
    SectionCard(title = stringResource(R.string.perf_index)) {
        if (comparison == null || comparison.references.isEmpty()) {
            WealthNote(stringResource(R.string.perf_years_empty))
        } else {
            WealthNote(stringResource(R.string.perf_index_note))
            WealthRows {
                WealthRow(
                    stringResource(R.string.perf_your_portfolio), rateText(comparison.irr),
                    valueColor = MaterialTheme.colorScheme.primary,
                )
                comparison.references.forEach { reference ->
                    RowDivider()
                    WealthRow(
                        reference.name, rateText(reference.irr),
                        note = listOfNotNull(reference.detail, reference.warning).joinToString("\n").ifBlank { null },
                    )
                }
            }
            TextButton(onClick = onOpenPortfolio, contentPadding = PaddingValues(0.dp)) { Text(stringResource(R.string.perf_open_chart)) }
        }
        val risks = comparison?.risks.orEmpty()
        if (risks.isNotEmpty()) Disclosure(stringResource(R.string.perf_details)) {
            risks.forEach { risk ->
                RiskBlock(risk)
                RowDivider()
            }
            val since = risks.first().since
            val until = risks.first().until
            WealthNote(listOfNotNull(
                if (since != null && until != null) stringResource(R.string.perf_risk_period, formatDate(since), formatDate(until)) else null,
                stringResource(R.string.perf_risk_help),
            ).joinToString(" "))
        }
    }
}

@Composable
private fun RiskBlock(risk: PortfolioRisk) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            if (risk.actual) stringResource(R.string.perf_your_portfolio) else risk.name,
            style = MaterialTheme.typography.titleMedium,
            color = if (risk.actual) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
        )
        Statistic(stringResource(R.string.perf_total), rateText(risk.totalReturn), rateColor(risk.totalReturn))
        Statistic(stringResource(R.string.perf_annualized), rateText(risk.cagr), rateColor(risk.cagr))
        Statistic(stringResource(R.string.perf_volatility), plainPercent(risk.volatility))
        Statistic(
            stringResource(R.string.perf_sharpe),
            risk.sharpe?.let { formatDecimal(it) } ?: stringResource(R.string.inv_no_data),
        )
        Statistic(stringResource(R.string.perf_drawdown), rateText(risk.maxDrawdown), rateColor(risk.maxDrawdown))
    }
}

@Composable
private fun DividendsCard(
    dividends: PortfolioDividends?, names: Map<String, String>, rented: List<String>, currentYear: Int?, amounts: WealthAmounts,
) {
    val hasRent = dividends?.products.orEmpty().any { it.id in rented }
    SectionCard(title = stringResource(if (hasRent) R.string.perf_dividends_rent else R.string.perf_dividends)) {
        if (dividends == null || dividends.products.isEmpty()) {
            WealthNote(stringResource(R.string.perf_dividends_empty))
            return@SectionCard
        }
        val payments = dividends.products.sumOf { it.paymentCount }
        WealthRows {
            WealthRow(
                stringResource(R.string.perf_dividends_total), amounts.money(dividends.totalMinor),
                note = pluralStringResource(R.plurals.perf_payments, payments, payments),
            )
            RowDivider()
            WealthRow(stringResource(R.string.perf_last_12), amounts.money(dividends.last12MonthsMinor))
            RowDivider()
            WealthRow(stringResource(R.string.perf_month_average), amounts.money(monthly(dividends.last12MonthsMinor)))
            RowDivider()
            WealthRow(
                stringResource(R.string.perf_yield), plainPercent(dividends.dividendYield), note = stringResource(R.string.perf_yield_note),
            )
        }
        val description = stringResource(R.string.perf_year_value)
        when {
            dividends.years.isEmpty() -> Unit
            amounts.hidden -> WealthNote(stringResource(R.string.wealth_amounts_hidden_chart))
            else -> SimpleBarChart(
                points = dividends.years.map { ChartPoint(yearLabel(it.year, it.year == currentYear), it.amountMinor) },
                describeValue = { String.format(description, it.label, amounts.money(it.value)) },
                valueLabel = { wholeEuros(it.value) },
            )
        }
        Disclosure(stringResource(R.string.inv_by_product)) {
            dividends.products.forEach { product ->
                RowDivider()
                DividendProduct(product, names[product.id] ?: product.id, amounts)
            }
        }
    }
}

@Composable
private fun DividendProduct(product: PortfolioDividendProduct, name: String, amounts: WealthAmounts) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(name, style = MaterialTheme.typography.titleMedium)
        Statistic(stringResource(R.string.perf_dividends_total), amounts.money(product.totalMinor))
        Statistic(stringResource(R.string.perf_last_12), amounts.money(product.last12MonthsMinor))
        Statistic(stringResource(R.string.perf_on_value), plainPercent(product.yieldOnValue))
        Statistic(stringResource(R.string.perf_on_cost), plainPercent(product.yieldOnCost))
        product.lastPayment?.let { WealthNote(stringResource(R.string.perf_last_payment, formatDate(it))) }
    }
}

@Composable
private fun FeesCard(fees: PortfolioFees?, amounts: WealthAmounts) {
    SectionCard(title = stringResource(R.string.perf_fees)) {
        if (fees == null || fees.entries.isEmpty()) {
            WealthNote(stringResource(R.string.perf_fees_empty))
            return@SectionCard
        }
        WealthRows {
            WealthRow(stringResource(R.string.perf_fees_year), amounts.money(fees.annualMinor))
            RowDivider()
            WealthRow(stringResource(R.string.perf_fees_month), amounts.money(monthly(fees.annualMinor)))
            RowDivider()
            WealthRow(
                stringResource(R.string.perf_fees_rate), plainPercent(fees.weightedTer, 3),
                note = amounts.money(fees.baseMinor),
            )
        }
        Disclosure(stringResource(R.string.inv_by_product)) {
            fees.entries.forEach { fee ->
                RowDivider()
                WealthRow(
                    fee.name, amounts.money(fee.annualMinor),
                    note = stringResource(R.string.perf_fee_note, plainPercent(fee.ter), amounts.money(fee.valueMinor)),
                    valueNote = stringResource(R.string.perf_fee_per_month, amounts.money(monthly(fee.annualMinor))),
                )
            }
        }
    }
}

/** Una línea de cifra secundaria: más compacta que [WealthRow]. */
@Composable
internal fun Statistic(label: String, value: String, color: Color = Color.Unspecified) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 1.dp).semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium, color = color, textAlign = TextAlign.End, softWrap = false)
    }
}

@Composable
private fun rateText(rate: BigDecimal?): String = rate?.let(::signedPercent) ?: stringResource(R.string.inv_no_data)

@Composable
internal fun rateColor(rate: BigDecimal?): Color = when (rate?.let(::percentSign)) {
    1L -> MoneyColors.positive
    -1L -> MoneyColors.negative
    else -> Color.Unspecified
}

@Composable
internal fun plainPercent(rate: BigDecimal?, decimals: Int = 2): String =
    rate?.let { formatDecimal(it.movePointRight(2), decimals) + " %" } ?: stringResource(R.string.inv_no_data)

private fun yearLabel(year: Int, partial: Boolean) = if (partial) "$year *" else year.toString()

private fun basisPoints(rate: BigDecimal?): Long = rate?.movePointRight(4)?.setScale(0, RoundingMode.HALF_UP)?.toLong() ?: 0L

/** Con un solo decimal, para que quepa sobre cada barra. */
internal fun shortPercent(rate: BigDecimal): String {
    val percent = rate.movePointRight(2).setScale(1, RoundingMode.HALF_UP)
    val sign = when (percent.signum()) { 1 -> "+"; -1 -> "−"; else -> "" }
    return sign + formatDecimal(percent.abs(), 1) + " %"
}

internal fun monthly(annualMinor: Long): Long =
    annualMinor.toBigDecimal().divide(BigDecimal(12), 0, RoundingMode.HALF_EVEN).toLong()

private fun wholeEuros(minor: Long): String = formatDecimal(minor.toBigDecimal().movePointLeft(2), 0) + " €"
