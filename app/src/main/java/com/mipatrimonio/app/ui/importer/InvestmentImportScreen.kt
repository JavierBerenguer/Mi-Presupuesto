package com.mipatrimonio.app.ui.importer

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mipatrimonio.app.R
import com.mipatrimonio.app.data.sync.importUnsent
import com.mipatrimonio.app.data.importer.investments.Registro
import com.mipatrimonio.app.domain.model.MoneyMath
import com.mipatrimonio.app.ui.common.DateField
import com.mipatrimonio.app.ui.common.DropdownField
import com.mipatrimonio.app.ui.common.LoadingBox
import com.mipatrimonio.app.ui.common.appViewModel
import com.mipatrimonio.app.ui.common.formatDate
import com.mipatrimonio.app.ui.components.ButtonShape
import com.mipatrimonio.app.ui.components.SectionCard
import java.time.LocalDate

@Composable
internal fun InvestmentImportScreen(myInvestor: Boolean) {
    val app = LocalContext.current.applicationContext
    val model = appViewModel { InvestmentImportModel(app, it.investmentImport, myInvestor, it.sync.importUnsent) }
    val state by model.uiState.collectAsStateWithLifecycle()
    val unsent by model.unsent.collectAsStateWithLifecycle(initialValue = false)
    val many = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
        if (it.isNotEmpty()) model.open(it)
    }
    val single = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        if (it != null) model.open(listOf(it))
    }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
    )) { it?.let(model::saveTemplate) }
    InvestmentImportContent(
        state, myInvestor, importHideAmounts(), unsent = unsent,
        onOpen = { if (myInvestor) many.launch(arrayOf("*/*")) else single.launch(arrayOf("*/*")) },
        onSave = { save.launch("plantilla_inversiones.xlsx") },
        onText = model::text, onReview = model::review, onConfirm = model::confirm,
        onReset = model::reset, onChoice = model::choose,
    )
}

private val actionWidth = Modifier.fillMaxWidth().heightIn(min = 48.dp)

@Composable
internal fun InvestmentImportContent(
    state: InvestmentReview,
    myInvestor: Boolean,
    hide: Boolean,
    unsent: Boolean,
    onOpen: () -> Unit,
    onSave: () -> Unit,
    onText: (String) -> Unit,
    onReview: () -> Unit,
    onConfirm: () -> Unit,
    onReset: () -> Unit,
    onChoice: (String, TransferChoice) -> Unit,
) {
    if (state.busy) return LoadingBox()
    val report = state.preview
    LazyColumn(
        Modifier.fillMaxSize().imePadding(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 88.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        state.message?.let { item { Notice(it) } }
        if (report == null) {
            item {
                Text(stringResource(if (myInvestor) R.string.inv_my_description else R.string.inv_template_description))
                Button(onOpen, actionWidth, shape = ButtonShape) {
                    Text(stringResource(if (myInvestor) R.string.inv_files else R.string.inv_file))
                }
            }
            if (!myInvestor) item {
                OutlinedButton(onSave, actionWidth, shape = ButtonShape) { Text(stringResource(R.string.inv_save)) }
                OutlinedTextField(
                    state.text, onText, Modifier.fillMaxWidth(), minLines = 4, maxLines = 9,
                    label = { Text(stringResource(R.string.inv_text)) },
                )
                Button(onReview, actionWidth, enabled = state.text.isNotBlank(), shape = ButtonShape) {
                    Text(stringResource(R.string.inv_preview))
                }
            }
            return@LazyColumn
        }
        item {
            SectionCard(title = stringResource(if (state.saved) R.string.inv_success else R.string.inv_preview)) {
                if (state.dirty) Notice(stringResource(R.string.inv_dirty))
                else Text(stringResource(R.string.inv_counts, report["añadidos"] ?: 0, report["repetidos"] ?: 0,
                    report["saldos"] ?: 0, report.rows("productosNuevos").size, report["sustituidos"] ?: 0,
                    report["completados"] ?: 0))
                if (state.saved && unsent) Notice(stringResource(R.string.inv_unsent))
                TextButton(onReset, actionWidth) { Text(stringResource(R.string.inv_restart)) }
            }
        }
        if (!state.saved) {
            items(report.rows("traspasosMyInvestor")) { transfer ->
                val ref = transfer["ref"].toString()
                TransferFields(report, transfer, state.choices[ref], state.dirty, hide) { onChoice(ref, it) }
            }
        }
        if (state.dirty) {
            item { Button(onReview, actionWidth, shape = ButtonShape) { Text(stringResource(R.string.inv_refresh)) } }
            return@LazyColumn
        }
        // Un error puede ser solo de conexión.
        if (report.rows("errores").isNotEmpty()) item {
            OutlinedButton(onReview, actionWidth, shape = ButtonShape) { Text(stringResource(R.string.inv_refresh)) }
        }
        items(report.rows("errores")) {
            Notice(stringResource(R.string.inv_issue, it["fila"].toString(), it["mensaje"].toString()), true)
        }
        items(report["avisos"] as? List<*> ?: emptyList<Any>()) { Notice(it.toString()) }
        if (!state.saved) item {
            Button(onConfirm, actionWidth, enabled = state.canConfirm, shape = ButtonShape) {
                Text(stringResource(R.string.inv_confirm))
            }
        }
        items(report.rows("productosNuevos")) { product ->
            SectionCard(title = stringResource(R.string.inv_new_product, product["nombre"].toString())) {
                Text(listOf("codigo", "mercado", "moneda").mapNotNull { product[it]?.toString()?.ifBlank { null } }.joinToString(" · "))
            }
        }
        items(report.rows("filas")) { row ->
            SectionCard(title = row["productoNombre"].toString()) {
                Text(stringResource(R.string.inv_line, shownDate(row["fecha"]), row["tipo"].toString(),
                    amount(row["importe"], hide), row["estado"].toString()))
                row["unidades"]?.toString()?.toBigDecimalOrNull()?.takeIf { it.signum() != 0 && !hide }?.let {
                    Text(stringResource(R.string.inv_units, MoneyMath.formatQuantity(it)))
                }
                (row["marcas"] as? List<*>)?.forEach { Text(it.toString()) }
            }
        }
    }
}

@Composable
private fun Notice(message: String, error: Boolean = false) {
    Text(message, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
}

private fun shownDate(value: Any?) = runCatching { formatDate(LocalDate.parse(value.toString())) }.getOrDefault(value.toString())

@Composable
private fun amount(value: Any?, hide: Boolean): String {
    val number = value.toString().toBigDecimalOrNull()
    if (hide || number == null) return stringResource(R.string.common_hidden_amount)
    return stringResource(R.string.inv_eur, MoneyMath.formatNumber(number, 2, 2))
}

@Composable
private fun TransferFields(
    report: Registro, transfer: Registro, choice: TransferChoice?, dirty: Boolean, hide: Boolean,
    update: (TransferChoice) -> Unit,
) {
    val lots = transfer["detalle"] as? List<*> ?: emptyList<Any>()
    val options = transfer.rows("origenes").associate {
        report.sourceRef(it["id"].toString()) to it["nombre"].toString()
    }
    val previous = transfer["sugerencia"] as? Map<*, *>
    SectionCard(title = stringResource(R.string.inv_transfer, transfer["nombre"].toString())) {
        DropdownField(
            stringResource(R.string.inv_source), options.keys.toList() + "ninguno", choice?.source,
            { options[it] ?: stringResource(R.string.inv_none) },
            { id -> id?.let { update(TransferChoice(it, List(lots.size) { null })) } },
        )
        if (choice == null && previous != null) {
            val source = previous["origen"].toString()
            if (source in options) TextButton({
                val date = previous["fecha"].toString().takeUnless { it == "estimar" }?.let(LocalDate::parse)
                update(TransferChoice(source, List(lots.size) { date }))
            }, actionWidth) { Text(stringResource(R.string.inv_previous, options.getValue(source))) }
        }
        if (choice?.source == "ninguno") Text(stringResource(R.string.inv_purchases))
        else if (choice != null) lots.forEachIndexed { index, detail ->
            val lot = detail as? List<*> ?: return@forEachIndexed
            val date = choice.dates.getOrNull(index)
            fun change(value: LocalDate?) = update(choice.copy(
                dates = List(lots.size) { if (it == index) value else choice.dates.getOrNull(it) },
            ))
            Text(stringResource(R.string.inv_lot, shownDate(lot.getOrNull(0)), amount(lot.getOrNull(1), hide)))
            DropdownField(
                stringResource(R.string.inv_date), listOf(true, false), date == null,
                { stringResource(if (it) R.string.inv_estimate else R.string.inv_known) },
                { change(if (it == true) null else LocalDate.now()) },
            )
            if (date != null) DateField(stringResource(R.string.inv_date), date, ::change)
        }
        if (!dirty) {
            transfer["error"]?.let { Notice(it.toString(), true) }
            transfer["aviso"]?.let { Notice(it.toString()) }
        }
    }
}
