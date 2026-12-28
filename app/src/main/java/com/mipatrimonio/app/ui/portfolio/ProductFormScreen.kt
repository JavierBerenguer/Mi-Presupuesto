package com.mipatrimonio.app.ui.portfolio

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mipatrimonio.app.R
import com.mipatrimonio.app.data.prices.ProductCandidate
import com.mipatrimonio.app.data.sync.ExposureRow
import com.mipatrimonio.app.data.sync.LocalProduct
import com.mipatrimonio.app.domain.calc.motor.PAISES
import com.mipatrimonio.app.domain.calc.motor.PAISES_POR_REGION
import com.mipatrimonio.app.domain.calc.motor.SECTORES
import com.mipatrimonio.app.domain.model.MoneyMath
import com.mipatrimonio.app.ui.common.AmountField
import com.mipatrimonio.app.ui.common.DropdownField
import com.mipatrimonio.app.ui.common.LoadingBox
import com.mipatrimonio.app.ui.common.appViewModel
import com.mipatrimonio.app.ui.components.SectionCard
import com.mipatrimonio.app.ui.components.WealthNote
import com.mipatrimonio.app.ui.goals.GoalSwitch
import com.mipatrimonio.app.ui.goals.toInput
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

@Composable
fun ProductFormScreen(
    productId: String?,
    onBack: () -> Unit,
    onOperation: (String) -> Unit,
    onValuation: (String) -> Unit,
    viewModel: ProductFormViewModel = appViewModel { ProductFormViewModel(productId, it) },
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(state.savedId) {
        val id = state.savedId ?: return@LaunchedEffect
        when {
            productId != null -> onBack()
            state.needsValuation -> onValuation(id)
            else -> onOperation(id)
        }
    }
    ProductFormContent(state, viewModel::query, viewModel::search, viewModel::select, viewModel::update, viewModel::save)
}

@Composable
internal fun ProductFormContent(
    state: ProductFormState,
    onQuery: (String) -> Unit = {},
    onSearch: () -> Unit = {},
    onSelect: (ProductCandidate?) -> Unit = {},
    onUpdate: (LocalProduct) -> Unit = {},
    onSave: () -> Unit = {},
) {
    if (state.loading) {
        LoadingBox()
        return
    }
    Column(
        Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        when {
            state.loadFailed -> FormError(stringResource(R.string.product_form_load_failed))
            state.product == null -> ProductLookup(state, onQuery, onSearch, onSelect)
            else -> {
                ProductFields(state.product, state, onUpdate)
                if (state.saveFailed) FormError(stringResource(R.string.product_form_save_failed))
                else state.error?.let { FormError(it) }
                Button(onClick = onSave, enabled = !state.saving, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.common_save))
                }
            }
        }
    }
}

@Composable
private fun FormError(message: String) {
    Text(message, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
}

@Composable
private fun ProductLookup(
    state: ProductFormState,
    onQuery: (String) -> Unit,
    onSearch: () -> Unit,
    onSelect: (ProductCandidate?) -> Unit,
) {
    SectionCard {
        ProductText(R.string.product_form_query, state.query, onChange = onQuery)
        Button(onClick = onSearch, enabled = state.query.isNotBlank() && !state.searching, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(if (state.searching) R.string.product_form_searching else R.string.product_form_search))
        }
        TextButton(onClick = { onSelect(null) }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.product_form_manual))
        }
    }
    val result = state.result ?: return
    if (result.products.isEmpty()) {
        val message = if (result.offline) R.string.product_form_offline else R.string.product_form_no_results
        Text(stringResource(message), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    } else {
        SectionCard {
            result.products.forEach { candidate ->
                Column(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .clickable(role = Role.Button) { onSelect(candidate) }.padding(vertical = 8.dp),
                ) {
                    Text(candidate.name, style = MaterialTheme.typography.titleMedium)
                    val price = if (state.hideAmounts) stringResource(R.string.common_hidden_amount)
                    else stringResource(R.string.product_form_price, MoneyMath.formatQuantity(shownPrice(candidate.price)), candidate.currency)
                    Text(
                        listOfNotNull(candidate.code, candidate.market, price).joinToString(" · "),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
    }
}

private val productTypes = linkedMapOf(
    "fondo" to R.string.portfolio_type_fondo,
    "etf" to R.string.portfolio_type_etf,
    "accion" to R.string.portfolio_type_accion,
    "cripto" to R.string.portfolio_type_cripto,
    "commodity" to R.string.portfolio_type_commodity,
    "bono" to R.string.portfolio_type_bono,
    "pension" to R.string.portfolio_type_pension,
    "inmueble" to R.string.portfolio_type_inmueble,
    "p2p" to R.string.portfolio_type_p2p,
    "private_equity" to R.string.portfolio_type_private_equity,
    "otro" to R.string.portfolio_type_otro,
)

/** Dos decimales; por debajo de la unidad, cuatro cifras significativas para no dejar en cero una criptomoneda. */
internal fun shownPrice(price: BigDecimal): BigDecimal =
    if (price >= BigDecimal.ONE) price.setScale(2, RoundingMode.HALF_UP)
    else price.round(MathContext(4, RoundingMode.HALF_UP))

private val priceSources = linkedMapOf(
    "manual" to R.string.product_form_by_hand,
    "yahoo" to R.string.product_form_yahoo,
    "morningstar" to R.string.product_form_morningstar,
    "coingecko" to R.string.product_form_coingecko,
)

@Composable
private fun ProductFields(p: LocalProduct, state: ProductFormState, change: (LocalProduct) -> Unit) {
    SectionCard {
        ProductText(R.string.product_form_name, p.nombre) { change(p.copy(nombre = it)) }
        ProductText(R.string.product_form_short, p.corto) { change(p.copy(corto = it)) }
        DropdownField(
            stringResource(R.string.product_form_type), productTypes.keys.toList(), p.tipo,
            { stringResource(productTypes.getValue(it)) },
            { type -> type?.let { change(p.copy(tipo = it)) } },
        )
        ProductText(R.string.product_form_id, p.identificador.orEmpty()) { change(p.copy(identificador = it.ifBlank { null })) }
        ProductText(R.string.product_form_broker, p.entidad.orEmpty(), state.brokers) { change(p.copy(entidad = it.ifBlank { null })) }
        ProductText(R.string.product_form_class, p.clase.orEmpty(), state.classes) { change(p.copy(clase = it.ifBlank { null })) }
    }
    if (p.tipo != "private_equity") SectionCard {
        DropdownField(
            stringResource(R.string.product_form_source), priceSources.keys.toList(), p.fuente,
            { stringResource(priceSources.getValue(it)) },
            { source -> source?.let { change(p.copy(fuente = it)) } },
        )
        if (p.fuente != "manual") {
            val source = stringResource(priceSources.getValue(p.fuente))
            OutlinedTextField(
                p.codigo, { change(p.copy(codigo = it)) }, Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.product_form_code, source)) }, singleLine = true,
            )
            ProductText(R.string.product_form_currency, p.moneda) { change(p.copy(moneda = it)) }
        }
    }
    SectionCard {
        GoalSwitch(stringResource(R.string.product_form_long_term), p.largoPlazo, stringResource(R.string.product_form_long_term_note)) {
            change(p.copy(largoPlazo = it))
        }
        GoalSwitch(stringResource(R.string.product_form_liquid), p.cuentaComoLiquidez, stringResource(R.string.product_form_liquid_note)) {
            change(p.copy(liquidez = it))
        }
        PercentField(p.ter) { change(p.copy(ter = it)) }
        DropdownField(
            stringResource(R.string.product_form_risk), (1..7).toList(), p.riesgo, { it.toString() },
            { change(p.copy(riesgo = it)) }, noneLabel = stringResource(R.string.product_form_risk_none),
        )
    }
    SectionCard(title = stringResource(R.string.product_form_exposure)) {
        WealthNote(stringResource(R.string.product_form_exposure_note))
        ExposureRows(R.string.product_form_country, R.string.product_form_country_add, countryNames, p.paises) { change(p.copy(paises = it)) }
        ExposureRows(R.string.product_form_sector, R.string.product_form_sector_add, sectorNames, p.sectores) { change(p.copy(sectores = it)) }
    }
}

private val countryNames = PAISES_POR_REGION.keys + PAISES.values.sorted()
private val sectorNames = SECTORES.values.toSortedSet()

/** La comisión anual se guarda en tanto por uno y se escribe en tanto por ciento. */
@Composable
private fun PercentField(fraction: BigDecimal?, onChange: (BigDecimal?) -> Unit) {
    var text by rememberSaveable { mutableStateOf(fraction?.movePointRight(2)?.toInput().orEmpty()) }
    AmountField(stringResource(R.string.product_form_fee), text, {
        text = it
        onChange(MoneyMath.parse(it)?.movePointLeft(2))
    }, suffix = "%", isError = text.isNotBlank() && MoneyMath.parse(text) == null)
}

@Composable
private fun ExposureRows(name: Int, add: Int, options: Collection<String>, rows: List<ExposureRow>, change: (List<ExposureRow>) -> Unit) {
    rows.forEachIndexed { index, row ->
        fun set(value: ExposureRow) = change(rows.toMutableList().also { it[index] = value })
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val matches = options.filter { it.contains(row.nombre.trim(), ignoreCase = true) && it != row.nombre }.take(6)
            Box(Modifier.weight(1.6f)) { ProductText(name, row.nombre, matches) { set(row.copy(nombre = it)) } }
            AmountField("%", row.porcentaje, { set(row.copy(porcentaje = it)) }, Modifier.weight(1f))
            IconButton({ change(rows.filterIndexed { i, _ -> i != index }) }) {
                Icon(Icons.Filled.Close, stringResource(R.string.goal_remove_row, row.nombre))
            }
        }
    }
    TextButton({ change(rows + ExposureRow("", "")) }, Modifier.fillMaxWidth()) { Text(stringResource(add)) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProductText(label: Int, value: String, options: List<String> = emptyList(), onChange: (String) -> Unit) {
    if (options.isEmpty()) {
        OutlinedTextField(value, onChange, Modifier.fillMaxWidth(), label = { Text(stringResource(label)) }, singleLine = true)
        return
    }
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }) {
        OutlinedTextField(
            value, onChange, Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryEditable),
            singleLine = true, label = { Text(stringResource(label)) },
            trailingIcon = {
                Box(Modifier.menuAnchor(ExposedDropdownMenuAnchorType.SecondaryEditable)) {
                    ExposedDropdownMenuDefaults.TrailingIcon(expanded)
                }
            },
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { option ->
                DropdownMenuItem(text = { Text(option) }, onClick = { onChange(option); expanded = false })
            }
        }
    }
}
