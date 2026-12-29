package com.mipatrimonio.app.ui.wealth

import android.content.ActivityNotFoundException
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mipatrimonio.app.R
import com.mipatrimonio.app.domain.calc.motor.CobroRenta
import com.mipatrimonio.app.domain.calc.motor.InformeRenta
import com.mipatrimonio.app.domain.calc.motor.RetencionRenta
import com.mipatrimonio.app.domain.calc.motor.VentaRenta
import com.mipatrimonio.app.domain.model.Currencies
import com.mipatrimonio.app.domain.model.MoneyMath
import com.mipatrimonio.app.ui.common.AmountField
import com.mipatrimonio.app.ui.common.DropdownField
import com.mipatrimonio.app.ui.common.EmptyState
import com.mipatrimonio.app.ui.common.LoadingBox
import com.mipatrimonio.app.ui.common.appViewModel
import com.mipatrimonio.app.ui.common.formatDate
import com.mipatrimonio.app.ui.components.SectionCard
import com.mipatrimonio.app.ui.components.WealthNote
import com.mipatrimonio.app.ui.navigation.MenuIcons
import java.math.BigDecimal
import java.time.LocalDate

@Composable
internal fun TaxReportScreen(
    viewModel: TaxReportViewModel = appViewModel { c -> TaxReportViewModel(c.sync, c.settings, c.ledger) },
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val report = state.report
    val context = LocalContext.current
    fun result(saved: Boolean) {
        Toast.makeText(context, if (saved) R.string.tax_exported else R.string.tax_export_error, Toast.LENGTH_LONG).show()
    }
    var exporting by rememberSaveable { mutableStateOf<String?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri != null) {
            if (report != null && report.ano == exporting) {
                viewModel.export(report, { context.contentResolver.openOutputStream(uri) }, ::result)
            } else result(false)
        }
    }
    var editing by remember { mutableStateOf<RetencionRenta?>(null) }
    when {
        state.loading -> LoadingBox()
        state.failed || report == null -> EmptyState(MenuIcons.renta, stringResource(R.string.tax_error))
        report.anos.isEmpty() -> EmptyState(MenuIcons.renta, stringResource(R.string.tax_empty))
        else -> TaxContent(report, state.hidden, viewModel::selectYear, onEdit = {
            viewModel.clearError()
            editing = it
        }, onExport = {
            exporting = report.ano
            try {
                launcher.launch("renta-${report.ano}.csv")
            } catch (_: ActivityNotFoundException) {
                result(false)
            }
        })
    }
    editing?.let { row ->
        if (!state.hidden && report?.retenciones?.contains(row) == true) {
            WithholdingDialog(row, state, onDismiss = { editing = null }, onChange = viewModel::clearError) {
                viewModel.save(row, it) { editing = null }
            }
        }
    }
}

@Composable
private fun TaxContent(
    report: InformeRenta,
    hidden: Boolean,
    onYear: (String) -> Unit,
    onEdit: (RetencionRenta) -> Unit,
    onExport: () -> Unit,
) {
    val amounts = TaxAmounts(if (hidden) stringResource(R.string.common_hidden_amount) else null)
    var expanded by rememberSaveable(report.ano) { mutableStateOf(listOf<Int>()) }
    var missing by rememberSaveable(report.ano) { mutableStateOf(true) }
    var product by rememberSaveable(report.ano) { mutableStateOf<String?>(null) }
    val products = remember(report) { report.retenciones.associate { it.producto to it.nombre } }
    val selected = product?.takeIf { it in products }
    val rows = remember(report, missing, selected) { report.filteredWithholdings(missing, selected) }
    val (rents, payments) = remember(report) { report.cobros.partition { it.clase == "Alquileres" } }
    val totals = report.totales

    fun LazyListScope.section(@StringRes title: Int, available: Boolean, content: LazyListScope.() -> Unit) {
        if (!available) return
        val open = title in expanded
        item {
            SectionHeader(title, open) { expanded = if (open) expanded - title else expanded + title }
        }
        if (open) content()
    }

    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 88.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            DropdownField(stringResource(R.string.tax_year), report.anos, report.ano, { it }, { it?.let(onYear) })
        }
        item { WealthNote(stringResource(R.string.tax_note)) }
        item {
            SectionCard {
                WealthNote(stringResource(R.string.tax_balance))
                Text(amounts.money(totals.saldo), style = MaterialTheme.typography.headlineMedium)
                with(totals) {
                    Detail(R.string.tax_gains, amounts.money(ganancias))
                    Detail(R.string.tax_losses, amounts.money(perdidas))
                    Detail(R.string.tax_transmission, amounts.money(transmision))
                    Detail(R.string.tax_cost, amounts.money(adquisicion))
                    HorizontalDivider()
                    Detail(R.string.tax_dividends, amounts.money(dividendos))
                    Detail(R.string.tax_interest, amounts.money(intereses))
                    Detail(R.string.tax_rents, amounts.money(alquileres))
                    Detail(R.string.tax_expenses, amounts.money(gastosAlquiler))
                    Detail(R.string.tax_fees, amounts.money(comisiones))
                    Detail(R.string.tax_redemptions, amounts.money(rescates))
                    HorizontalDivider()
                    Detail(R.string.tax_withholdings, amounts.money(retenciones))
                }
                report.avisoRetenciones?.let { WealthNote(it) }
            }
        }
        item {
            Button(onClick = onExport, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text(stringResource(R.string.tax_export))
            }
        }
        section(R.string.tax_withholdings, products.isNotEmpty()) {
            item {
                DropdownField(
                    stringResource(R.string.tax_filter), listOf(true, false), missing,
                    { stringResource(if (it) R.string.tax_missing else R.string.tax_all) },
                    { missing = it == true },
                )
            }
            item {
                DropdownField(
                    stringResource(R.string.tax_product), products.keys.toList(), selected,
                    { products.getValue(it) }, { product = it }, noneLabel = stringResource(R.string.tax_all_products),
                )
            }
            if (rows.isEmpty()) item { WealthNote(stringResource(R.string.tax_no_matches)) }
            else if (hidden) item { WealthNote(stringResource(R.string.tax_show_first)) }
            items(rows) { row ->
                SectionCard(title = row.nombre) {
                    WealthNote(row.clase)
                    Text(formatDate(LocalDate.parse(row.fecha)))
                    Detail(R.string.tax_net, amounts.money(row.importe))
                    Detail(R.string.mov_investment_withholding,
                        row.retencion?.let(amounts::money) ?: stringResource(R.string.tax_missing))
                    if (!hidden) TextButton(onClick = { onEdit(row) }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.tax_edit))
                    }
                }
            }
        }
        section(R.string.tax_sales, report.ventas.isNotEmpty()) {
            items(report.ventas) { Sale(it, amounts) }
        }
        section(R.string.tax_income, payments.isNotEmpty()) {
            items(payments) { Income(it, amounts) }
        }
        section(R.string.tax_property, rents.isNotEmpty() || report.gastosAlquiler.isNotEmpty()) {
            items(rents) { Income(it, amounts) }
            items(report.gastosAlquiler) {
                SectionCard(title = it.nombre) { Detail(R.string.tax_expenses, amounts.money(it.importe)) }
            }
        }
        section(R.string.tax_fees, report.comisiones.isNotEmpty()) {
            items(report.comisiones) {
                SectionCard(title = it.nombre) { Detail(R.string.tax_fees, amounts.money(it.importe)) }
            }
        }
        section(R.string.tax_redemptions, report.rescates.isNotEmpty()) {
            items(report.rescates) { Sale(it, amounts, redemption = true) }
        }
        section(R.string.tax_warnings, report.avisos.isNotEmpty()) {
            items(report.avisos) { Text(it) }
        }
    }
}

@Composable
private fun SectionHeader(@StringRes title: Int, open: Boolean, toggle: () -> Unit) {
    val state = stringResource(if (open) R.string.cartera_exposure_expanded else R.string.cartera_exposure_collapsed)
    HorizontalDivider()
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button, onClick = toggle)
            .semantics { heading(); stateDescription = state }.padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(title), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        Icon(if (open) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, contentDescription = null)
    }
}

private class TaxAmounts(private val mask: String?) {
    fun money(value: BigDecimal) = mask ?: "${MoneyMath.formatNumber(value, 2, 2)} ${Currencies.symbol(Currencies.EUR)}"
    fun units(value: BigDecimal) = mask ?: MoneyMath.formatQuantity(value)
}

@Composable
private fun Detail(@StringRes label: Int, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        WealthNote(stringResource(label), Modifier.weight(1f))
        Text(value, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.End)
    }
}

@Composable
private fun Sale(sale: VentaRenta, amounts: TaxAmounts, redemption: Boolean = false) {
    SectionCard(title = sale.nombre) {
        WealthNote(sale.tipo)
        if (sale.isin.isNotBlank()) Text(sale.isin)
        Text(formatDate(LocalDate.parse(sale.fecha)))
        sale.unidades?.let { Detail(R.string.tax_units, amounts.units(it)) }
        Detail(R.string.tax_transmission, amounts.money(sale.transmision))
        Detail(R.string.mov_investment_withholding, amounts.money(sale.retencion))
        if (!redemption) {
            Detail(R.string.tax_cost, sale.adquisicion?.let(amounts::money) ?: stringResource(R.string.tax_unknown_cost))
            Detail(R.string.tax_gain, amounts.money(sale.ganancia))
            sale.avisos.forEach { WealthNote(it) }
            if (sale.compras.isNotEmpty()) {
                Text(stringResource(R.string.tax_purchases), style = MaterialTheme.typography.titleMedium)
                sale.compras.forEach {
                    HorizontalDivider()
                    Text(formatDate(LocalDate.parse(it.fecha)))
                    Detail(R.string.tax_units, amounts.units(it.unidades))
                    Detail(R.string.tax_cost, amounts.money(it.coste))
                }
            }
        }
    }
}

@Composable
private fun Income(payment: CobroRenta, amounts: TaxAmounts) {
    SectionCard(title = payment.nombre) {
        WealthNote(payment.clase)
        Detail(R.string.tax_payments, payment.cobros.toString())
        Detail(R.string.tax_gross, amounts.money(payment.bruto))
        Detail(R.string.mov_investment_withholding, amounts.money(payment.retencion))
        Detail(R.string.tax_net, amounts.money(payment.importe))
    }
}

@Composable
private fun WithholdingDialog(
    row: RetencionRenta,
    state: TaxReportState,
    onDismiss: () -> Unit,
    onChange: () -> Unit,
    onSave: (Long?) -> Unit,
) {
    var value by remember(row) { mutableStateOf(row.retencion?.let { MoneyMath.toInput(it) }.orEmpty()) }
    val minor = MoneyMath.parse(value)?.takeIf { it.signum() >= 0 }?.let {
        runCatching { MoneyMath.toMinor(it, Currencies.EUR) }.getOrNull()
    }
    val invalid = value.isNotBlank() && minor == null
    AlertDialog(
        onDismissRequest = { if (!state.saving) onDismiss() },
        title = { Text(stringResource(R.string.tax_edit)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(row.nombre)
                WealthNote(row.clase)
                WealthNote(formatDate(LocalDate.parse(row.fecha)))
                Detail(R.string.tax_net, TaxAmounts(null).money(row.importe))
                AmountField(
                    stringResource(R.string.mov_investment_withholding), value, { value = it; onChange() },
                    suffix = Currencies.symbol(Currencies.EUR), isError = invalid, enabled = !state.saving,
                )
                WealthNote(stringResource(R.string.tax_hint))
                if (invalid || state.saveFailed) {
                    Text(
                        stringResource(if (invalid) R.string.recurring_error_withholding else R.string.tax_save_error),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(minor) }, enabled = !invalid && !state.saving) {
                Text(stringResource(R.string.common_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !state.saving) { Text(stringResource(R.string.common_cancel)) }
        },
    )
}
