package com.mipatrimonio.app.ui.portfolio

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.ShowChart
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.DonutLarge
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mipatrimonio.app.R
import com.mipatrimonio.app.data.db.SyncProductoEntity
import com.mipatrimonio.app.data.sync.InvestmentMovementRules
import com.mipatrimonio.app.data.sync.PortfolioProduct
import com.mipatrimonio.app.data.sync.PortfolioSummary
import com.mipatrimonio.app.domain.calc.PortfolioReturn
import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.MoneyMath
import com.mipatrimonio.app.ui.common.AmountField
import com.mipatrimonio.app.ui.common.DateField
import com.mipatrimonio.app.ui.common.DropdownField
import com.mipatrimonio.app.ui.common.EmptyState
import com.mipatrimonio.app.ui.common.LoadingBox
import com.mipatrimonio.app.ui.common.appViewModel
import com.mipatrimonio.app.ui.common.charts.ChartPoint
import com.mipatrimonio.app.ui.common.charts.DonutChart
import com.mipatrimonio.app.ui.common.charts.DonutSlice
import com.mipatrimonio.app.ui.common.charts.LineChart
import com.mipatrimonio.app.ui.common.charts.TREEMAP_HEIGHT
import com.mipatrimonio.app.ui.common.charts.TreemapChart
import com.mipatrimonio.app.ui.common.charts.shareText
import com.mipatrimonio.app.ui.common.charts.treemapHeight
import com.mipatrimonio.app.ui.common.compactAmount
import com.mipatrimonio.app.ui.common.formatDecimal
import com.mipatrimonio.app.ui.common.dayLabel
import com.mipatrimonio.app.ui.components.MainAmount
import com.mipatrimonio.app.ui.components.RoundHeaderButton
import com.mipatrimonio.app.ui.components.SectionCard
import com.mipatrimonio.app.ui.components.SegmentedControl
import com.mipatrimonio.app.ui.components.VariationBadge
import com.mipatrimonio.app.ui.components.VariationText
import com.mipatrimonio.app.ui.components.withVariationSign
import com.mipatrimonio.app.ui.movements.InvestmentMovementDialog
import com.mipatrimonio.app.ui.theme.extras
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

fun formatPortfolioPriceTime(instant: Instant): String = LocalDateTime.ofInstant(instant, ZoneId.systemDefault())
    .format(DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm", Locale.forLanguageTag("es-ES")))

/** Hora publicada por el ordenador (con o sin zona, o solo fecha) en formato legible; si no se entiende, tal cual. */
fun formatDesktopTime(raw: String?): String {
    val text = raw?.trim().orEmpty()
    if (text.isEmpty()) return text
    val locale = Locale.forLanguageTag("es-ES")
    val withTime = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm", locale)
    runCatching { return OffsetDateTime.parse(text).atZoneSameInstant(ZoneId.systemDefault()).format(withTime) }
    runCatching { return LocalDateTime.parse(text).format(withTime) }
    runCatching { return LocalDate.parse(text).format(DateTimeFormatter.ofPattern("dd/MM/yyyy", locale)) }
    return text
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PortfolioScreen(
    onConnect: () -> Unit,
    onOpenProduct: (String) -> Unit,
    onOpenRumboPanel: () -> Unit,
    onImportTradeRepublic: () -> Unit,
    onImportNeverless: () -> Unit,
    viewModel: PortfolioViewModel = appViewModel { c ->
        PortfolioViewModel(SyncPortfolioGateway(c.sync, c.prices), c.ledger, c.settings, files = c.csvExportFiles)
    },
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var buying by remember { mutableStateOf(false) }
    val context = LocalContext.current
    var exporting by rememberSaveable { mutableStateOf<String?>(null) }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri != null) viewModel.exportPositions(uri, exporting) { saved ->
            Toast.makeText(context, if (saved) R.string.cartera_exported else R.string.cartera_export_failed, Toast.LENGTH_LONG).show()
        }
    }
    PortfolioContent(
        state, onConnect, onOpenProduct, onOpenRumboPanel, viewModel::refresh, viewModel::selectPeriod,
        onBuy = { buying = true },
        onSelectPortfolio = viewModel::selectPortfolio,
        onGroupSmall = viewModel::setGroupSmallExposures,
        onImportTradeRepublic = onImportTradeRepublic,
        onImportNeverless = onImportNeverless,
        onExport = {
            exporting = state.portfolio
            exporter.launch("posiciones-${LocalDate.now()}.csv")
        },
    )
    if (buying) InvestmentMovementDialog(requireAccount = false, onDismiss = {
        buying = false
        viewModel.clearError()
    })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PortfolioContent(
    state: PortfolioUiState,
    onConnect: () -> Unit,
    onOpenProduct: (String) -> Unit,
    onOpenRumboPanel: () -> Unit,
    onRefresh: () -> Unit,
    onSelectPeriod: (PortfolioPeriod) -> Unit,
    onBuy: () -> Unit,
    onSelectPortfolio: (String?) -> Unit,
    onGroupSmall: (Boolean) -> Unit,
    onImportTradeRepublic: () -> Unit,
    onImportNeverless: () -> Unit,
    onExport: () -> Unit,
) {
    if (state.loading) { LoadingBox(); return }
    val hiddenAmount = if (state.hideAmounts) stringResource(R.string.common_hidden_amount) else null

    PullToRefreshBox(isRefreshing = state.syncing, onRefresh = onRefresh) {
        when (state.status) {
            PortfolioStatus.NO_SESSION -> EmptyState(
                Icons.Filled.ShowChart, stringResource(R.string.cartera_no_session),
                actionLabel = stringResource(R.string.cartera_connect), onAction = onConnect,
            )
            PortfolioStatus.NO_SUMMARY -> EmptyState(
                Icons.Filled.ShowChart, stringResource(R.string.cartera_no_summary),
                actionLabel = stringResource(R.string.rumbo_panel_open), onAction = onOpenRumboPanel,
            )
            PortfolioStatus.ERROR -> EmptyState(
                Icons.Filled.ShowChart, state.error?.takeUnless { state.hideAmounts } ?: stringResource(R.string.cartera_summary_error),
                actionLabel = stringResource(R.string.rumbo_panel_open), onAction = onOpenRumboPanel,
            )
            PortfolioStatus.READY -> state.shown?.let { summary ->
                val colors = rememberPortfolioColors(state.summary ?: summary)
                val formatValue: (Long) -> String = { hiddenAmount ?: MoneyMath.format(it, summary.currency) }
                val fullReturn = remember(summary) { buildPortfolioComparison(summary, PortfolioPeriod.TODO) }
                Box(Modifier.fillMaxSize().statusBarsPadding()) {
                    LazyColumn(
                        contentPadding = PaddingValues(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 88.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        item {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(stringResource(R.string.cartera_title), color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    MainAmount(formatValue(summary.total.valueMinor))
                                    if (fullReturn != null || state.portfolio == null || summary.total.contributedMinor > 0L) {
                                        PortfolioGain(summary, fullReturn, state.hideAmounts, formatValue)
                                    }
                                }
                                RoundHeaderButton(onClick = onRefresh) {
                                    Icon(Icons.Filled.Refresh, stringResource(R.string.cartera_sync_now))
                                }
                            }
                            PortfolioTabs(state.summary?.portfolios.orEmpty().map { it.name }, state.portfolio, onSelectPortfolio)
                            Spacer(Modifier.height(8.dp))
                            SecondaryText(stringResource(R.string.cartera_updated, formatDesktopTime(summary.generated)))
                            summary.localPricesAt?.let { downloaded ->
                                SecondaryText(stringResource(R.string.cartera_prices_at, formatPortfolioPriceTime(downloaded)))
                            }
                        }
                        item {
                            SectionCard {
                                PortfolioCurve(state, summary, fullReturn != null, hiddenAmount, formatValue)
                                SegmentedControl(
                                    options = PortfolioPeriod.entries.map { stringResource(it.label) },
                                    selectedIndex = state.period.ordinal,
                                    onSelected = { onSelectPeriod(PortfolioPeriod.entries[it]) },
                                )
                            }
                        }
                        item { PortfolioMetrics(summary, formatValue) }
                        item { CompositionCard(summary, colors, state.groupSmallExposures, onGroupSmall, formatValue) }
                        item {
                            SectionCard {
                                PositionsHeader(summary.products.size, onImportTradeRepublic, onImportNeverless, onExport)
                                summary.productsByValue().forEach { product ->
                                    HorizontalDivider(color = MaterialTheme.colorScheme.outline)
                                    ProductRow(product, summary.currency, colors.product(product.id), state.portfolio != null, hiddenAmount, formatValue) {
                                        onOpenProduct(product.id)
                                    }
                                }
                            }
                        }
                        item {
                            OutlinedButton(onClick = onOpenRumboPanel, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = RoundedCornerShape(12.dp)) {
                                Text(stringResource(R.string.rumbo_panel_open))
                            }
                        }
                        if (state.prices.catalogUnavailable) item {
                            Text(
                                stringResource(R.string.cartera_prices_unavailable),
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                        if (state.prices.failedProducts > 0) item {
                            Text(
                                stringResource(R.string.cartera_price_failures, state.prices.failedProducts),
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                        if (summary.warnings.isNotEmpty()) item {
                            SectionCard(title = stringResource(R.string.cartera_warnings)) {
                                if (hiddenAmount == null) {
                                    summary.warnings.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
                                } else {
                                    Text(hiddenAmount, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                    ExtendedFloatingActionButton(
                        onClick = onBuy,
                        icon = { Icon(Icons.Filled.Add, stringResource(R.string.cartera_register_purchase)) },
                        text = { Text(stringResource(R.string.cartera_register_purchase)) },
                        modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp).heightIn(min = 60.dp),
                        shape = RoundedCornerShape(20.dp),
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    )
                }
            }
        }
    }
}

/** Colores repartidos sobre el total, para que cada producto y cada tipo lleven el mismo en todas las carteras. */
private class PortfolioColors(
    whole: PortfolioSummary,
    private val palette: List<Color>,
    private val unclassified: Color,
    private val undetailed: Color,
) {
    private val products = whole.productsByValue().map { it.id }
    private val classes = whole.classes.map { it.name }
    fun product(id: String) = color(products.indexOf(id))
    fun type(name: String) = color(classes.indexOf(name))
    /** Tonos fijos para lo que no es un sitio ni un sector, como en la web. */
    fun exposure(name: String, index: Int) = when (name) {
        UNCLASSIFIED_EXPOSURE -> unclassified
        UNDETAILED_EXPOSURE -> undetailed
        OTHER_EXPOSURE -> color(palette.lastIndex)
        GLOBAL_EXPOSURE -> color(palette.lastIndex - 1)
        else -> color(index % (palette.size - 2))
    }
    private fun color(index: Int) = palette[index.coerceAtLeast(0) % palette.size]
}

@Composable
private fun rememberPortfolioColors(whole: PortfolioSummary): PortfolioColors {
    val palette = MaterialTheme.extras.productColors
    val unclassified = MaterialTheme.colorScheme.outline
    val undetailed = MaterialTheme.colorScheme.onSurfaceVariant
    return remember(whole, palette, unclassified, undetailed) { PortfolioColors(whole, palette, unclassified, undetailed) }
}

@Composable
private fun PortfolioTabs(names: List<String>, selected: String?, onSelected: (String?) -> Unit) {
    if (names.isEmpty()) return
    Row(
        Modifier.fillMaxWidth().padding(top = 12.dp).horizontalScroll(rememberScrollState()).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        PortfolioTab(stringResource(R.string.cartera_all), selected == null) { onSelected(null) }
        names.forEach { name -> PortfolioTab(name, selected == name) { onSelected(name) } }
    }
}

@Composable
private fun PortfolioTab(name: String, selected: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Box(
        Modifier.heightIn(min = 48.dp).clip(CircleShape)
            .background(if (selected) scheme.primaryContainer else Color.Transparent)
            .border(1.dp, if (selected) scheme.primary else scheme.outline, CircleShape)
            .selectable(selected, role = Role.Tab, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            name, color = if (selected) scheme.onPrimaryContainer else scheme.onSurface,
            style = MaterialTheme.typography.labelLarge, softWrap = false,
        )
    }
}

@Composable
private fun PositionsHeader(count: Int, onImportTradeRepublic: () -> Unit, onImportNeverless: () -> Unit, onExport: () -> Unit) {
    var choosing by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(stringResource(R.string.cartera_positions), style = MaterialTheme.typography.titleLarge.copy(fontSize = 18.sp))
            SecondaryText(
                if (count == 0) stringResource(R.string.cartera_no_products)
                else pluralStringResource(R.plurals.cartera_products_by_value, count, count),
            )
        }
        Box {
            RoundHeaderButton(onClick = { choosing = true }) {
                Icon(Icons.Outlined.FileUpload, stringResource(R.string.cartera_import))
            }
            DropdownMenu(choosing, onDismissRequest = { choosing = false }) {
                DropdownMenuItem({ Text(stringResource(R.string.import_tr_nav_title)) }, onClick = { choosing = false; onImportTradeRepublic() })
                DropdownMenuItem({ Text(stringResource(R.string.neverless_title)) }, onClick = { choosing = false; onImportNeverless() })
            }
        }
        if (count > 0) RoundHeaderButton(onClick = onExport) {
            Icon(Icons.Outlined.FileDownload, stringResource(R.string.cartera_export))
        }
    }
}

@Composable
private fun PortfolioGain(
    summary: PortfolioSummary,
    fullReturn: PortfolioReturn?,
    hideAmounts: Boolean,
    formatValue: (Long) -> String,
) {
    val rate = fullReturn?.rates?.last()
    if (fullReturn == null || rate == null) return VariationBadge(summary.total.gainMinor, formatValue(summary.total.gainMinor))
    val gain = MoneyMath.toMinor(fullReturn.gain, summary.currency)
    val label = if (hideAmounts) signedPercent(rate)
        else stringResource(R.string.cartera_gain_pair, formatValue(gain), signedPercent(rate))
    VariationBadge(gain, stringResource(R.string.cartera_gain_since_start, label))
}

@Composable
private fun PortfolioCurve(
    state: PortfolioUiState,
    summary: PortfolioSummary,
    canCompare: Boolean,
    hiddenAmount: String?,
    formatValue: (Long) -> String,
) {
    var showComparison by rememberSaveable { mutableStateOf(false) }
    var selectedIndices by rememberSaveable { mutableStateOf(listOf("mundo")) }
    if (canCompare) {
        SegmentedControl(
            options = listOf(stringResource(R.string.cartera_value_curve), stringResource(R.string.cartera_return_curve)),
            selectedIndex = if (showComparison) 1 else 0,
            onSelected = { showComparison = it == 1 },
        )
    }
    val returns = if (showComparison) remember(summary, state.period) { buildPortfolioComparison(summary, state.period) } else null
    if (returns != null) {
        PortfolioComparisonChart(
            state.portfolio ?: stringResource(R.string.cartera_comparison_portfolio),
            summary.comparison?.indices.orEmpty(), returns, selectedIndices,
        ) { id -> selectedIndices = if (id in selectedIndices) selectedIndices - id else selectedIndices + id }
    } else {
        LineChart(
            points = state.evolution.map { ChartPoint(dayLabel(it.date), it.totalMinor) },
            formatValue = formatValue,
            description = stringResource(R.string.cartera_evolution_description),
            emptyText = stringResource(R.string.ini_no_data_period),
            formatAxis = { hiddenAmount ?: compactAmount(it, summary.currency) },
        )
    }
}

private enum class CompositionMode(
    @StringRes val label: Int,
    @StringRes val description: Int,
    val axis: ExposureAxis? = null,
) {
    PRODUCTS(R.string.cartera_products, R.string.cartera_composition_description),
    TYPES(R.string.cartera_types, R.string.cartera_distribution_description),
    REGION(R.string.cartera_region, R.string.cartera_region_description, ExposureAxis.REGION),
    COUNTRY(R.string.cartera_country, R.string.cartera_country_description, ExposureAxis.COUNTRY),
    SECTOR(R.string.cartera_sector, R.string.cartera_sector_description, ExposureAxis.SECTOR),
}

@Composable
private fun CompositionCard(
    summary: PortfolioSummary,
    colors: PortfolioColors,
    groupSmall: Boolean,
    onGroupSmall: (Boolean) -> Unit,
    formatValue: (Long) -> String,
) {
    var asRing by rememberSaveable { mutableStateOf(false) }
    var requested by rememberSaveable { mutableStateOf(CompositionMode.PRODUCTS) }
    val exposures = remember(summary, groupSmall) {
        ExposureAxis.entries.associateWith { aggregateExposure(summary, it, groupSmall) }
    }
    val modes = CompositionMode.entries.filter { it.axis == null || exposures[it.axis].orEmpty().isNotEmpty() }
    val mode = requested.takeIf { it in modes } ?: CompositionMode.PRODUCTS
    val slices = when (mode) {
        CompositionMode.PRODUCTS -> summary.productsByValue().map { DonutSlice(it.name, it.valueMinor, colors.product(it.id)) }
        CompositionMode.TYPES -> summary.classes.map { DonutSlice(it.name, it.valueMinor, colors.type(it.name)) }
        else -> mode.axis?.let { exposures[it] }.orEmpty().mapIndexed { index, group ->
            DonutSlice(exposureLabel(group.name), group.valueMinor, colors.exposure(group.name, index))
        }
    }
    val description = stringResource(mode.description)
    val emptyText = stringResource(R.string.cartera_no_products)
    val centerValue = if (mode.axis == null) summary.total.valueMinor else exposureInvestedMinor(summary)
    SectionCard {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.cartera_composition), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge.copy(fontSize = 18.sp))
            Row(
                Modifier.clip(MaterialTheme.shapes.small).background(MaterialTheme.extras.track).padding(4.dp).selectableGroup(),
            ) {
                ChartToggle(Icons.Outlined.Dashboard, stringResource(R.string.cartera_as_squares), !asRing) { asRing = false }
                ChartToggle(Icons.Outlined.DonutLarge, stringResource(R.string.cartera_as_ring), asRing) { asRing = true }
            }
        }
        SegmentedControl(
            options = modes.map { stringResource(it.label) },
            selectedIndex = modes.indexOf(mode),
            onSelected = { requested = modes[it] },
        )
        val canGroup = remember(summary, mode) {
            mode.axis?.let { axis -> aggregateExposure(summary, axis, groupSmall = true).any { it.inside.isNotEmpty() } } ?: false
        }
        if (canGroup) GroupSmallSwitch(groupSmall, onGroupSmall)
        if (asRing) DonutChart(slices, formatValue(centerValue), formatValue, description, emptyText, exactShares = true)
        else TreemapChart(slices, formatValue, description, emptyText, height = if (mode.axis == null) TREEMAP_HEIGHT else treemapHeight(slices.size))
        mode.axis?.let { axis ->
            exposures[axis].orEmpty().find { it.inside.isNotEmpty() }
                ?.let { OtherExposure(it, exposureInvestedMinor(summary), formatValue) }
        }
    }
}

@Composable
private fun exposureLabel(name: String): String = when (name) {
    OTHER_EXPOSURE -> stringResource(R.string.cartera_exposure_other)
    UNDETAILED_EXPOSURE -> stringResource(R.string.cartera_exposure_undetailed)
    GLOBAL_EXPOSURE -> stringResource(R.string.cartera_exposure_global)
    UNCLASSIFIED_EXPOSURE -> stringResource(R.string.cartera_exposure_unclassified)
    else -> name
}

@Composable
private fun GroupSmallSwitch(checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(MaterialTheme.shapes.small)
            .toggleable(checked, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(R.string.cartera_exposure_group_small), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(checked, onCheckedChange = null)
    }
}

/** Los países, regiones o sectores que el gráfico junta en «Otros». */
@Composable
private fun OtherExposure(group: ExposureGroup, investedMinor: Long, formatValue: (Long) -> String) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val state = stringResource(if (expanded) R.string.cartera_exposure_expanded else R.string.cartera_exposure_collapsed)
    Column {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(MaterialTheme.shapes.small)
                .clickable(role = Role.Button) { expanded = !expanded }.semantics { stateDescription = state },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.cartera_exposure_inside), Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
            Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, contentDescription = null)
        }
        if (expanded) {
            Column(Modifier.fillMaxWidth().padding(bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                group.inside.forEach { item ->
                    Row(Modifier.semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            exposureLabel(item.name),
                            Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(formatValue(item.valueMinor), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            shareText(item.valueMinor, investedMinor), Modifier.widthIn(min = 56.dp),
                            textAlign = TextAlign.End, style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ChartToggle(icon: ImageVector, label: String, selected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(10.dp)
    Box(
        Modifier.size(48.dp).clip(shape)
            .then(
                if (selected) Modifier.background(MaterialTheme.colorScheme.surfaceVariant).border(1.dp, MaterialTheme.colorScheme.outline, shape)
                else Modifier,
            )
            .selectable(selected, role = Role.RadioButton, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon, label, Modifier.size(20.dp),
            tint = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun PortfolioMetrics(summary: PortfolioSummary, formatValue: (Long) -> String) {
    val amountStyle = MaterialTheme.typography.titleLarge.copy(fontSize = 18.sp)
    SectionCard {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                SecondaryText(stringResource(if (summary.localPricesAt != null) R.string.cartera_irr_desktop else R.string.cartera_irr))
                val irr = summary.total.irr
                if (irr == null) Text(stringResource(R.string.cartera_not_available), style = amountStyle)
                else VariationText(percentSign(irr), signedPercent(irr), style = amountStyle)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                SecondaryText(stringResource(R.string.cartera_realized))
                VariationText(summary.total.realizedMinor, formatValue(summary.total.realizedMinor), style = amountStyle)
            }
        }
    }
}

@Composable
private fun ProductRow(
    product: PortfolioProduct,
    currency: String,
    color: Color,
    inPortfolio: Boolean,
    hiddenAmount: String?,
    formatValue: (Long) -> String,
    onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 2.dp).height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.width(5.dp).fillMaxHeight().background(color, RoundedCornerShape(3.dp)))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(product.name, style = MaterialTheme.typography.titleMedium)
            SecondaryText(stringResource(if (inPortfolio) R.string.cartera_type_and_portfolio_weight else R.string.cartera_type_and_weight, product.type, percent(product.weight)))
            SecondaryText(stringResource(R.string.cartera_units_value, hiddenAmount ?: formatDecimal(product.units, UNIT_DECIMALS)))
            SecondaryText(
                if (product.hasUnknownContributed) stringResource(R.string.cartera_without_contributed)
                else stringResource(R.string.cartera_contributed_value, formatValue(product.contributedMinor)),
            )
        }
        // Sin peso: las cifras ocupan lo que necesitan y es el nombre el que pasa de línea.
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(formatValue(product.valueMinor), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.End)
            if (!product.hasUnknownContributed) {
                VariationText(product.gainMinor, hiddenAmount ?: signedMoney(product.gainMinor, currency), textAlign = TextAlign.End)
                VariationText(percentSign(product.returnRate), signedPercent(product.returnRate), textAlign = TextAlign.End)
            }
        }
    }
}

@Composable
private fun SecondaryText(text: String) {
    Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
}

@StringRes
internal fun unitsLabel(product: SyncProductoEntity?): Int =
    if (InvestmentMovementRules.isPrivateEquity(product)) R.string.cartera_units else R.string.cartera_units_optional

@Composable
fun PurchaseDialog(
    products: List<SyncProductoEntity>, accounts: List<Account>, error: String?,
    onDismiss: () -> Unit,
    onSave: (String?, LocalDate, String, String, String, String?, String) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var product by remember { mutableStateOf<SyncProductoEntity?>(null) }
    var date by remember { mutableStateOf(LocalDate.now()) }
    var amount by remember { mutableStateOf("") }
    var units by remember { mutableStateOf("") }
    var commission by remember { mutableStateOf("") }
    var account by remember { mutableStateOf<Account?>(null) }
    var note by remember { mutableStateOf("") }
    val filtered = products.filter { it.nombre.contains(query, ignoreCase = true) || it.corto.orEmpty().contains(query, ignoreCase = true) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.cartera_purchase_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (products.isEmpty()) Text(stringResource(R.string.cartera_no_products_help)) else {
                    OutlinedTextField(query, { query = it }, label = { Text(stringResource(R.string.cartera_search_product)) }, singleLine = true)
                    DropdownField(stringResource(R.string.cartera_product), filtered, product, { it.nombre }, { product = it })
                }
                DateField(stringResource(R.string.cartera_date), date, { date = it })
                AmountField(stringResource(R.string.cartera_amount), amount, { amount = it }, suffix = "EUR")
                AmountField(stringResource(unitsLabel(product)), units, { units = it })
                AmountField(stringResource(R.string.cartera_commission_optional), commission, { commission = it }, suffix = "EUR")
                DropdownField(
                    stringResource(R.string.cartera_liquidity_account), accounts.filter { it.currency == "EUR" && !it.archived }, account,
                    { it.name }, { account = it }, noneLabel = stringResource(R.string.cartera_no_account),
                )
                OutlinedTextField(note, { note = it }, label = { Text(stringResource(R.string.cartera_note)) }, modifier = Modifier.fillMaxWidth())
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = { Button(enabled = products.isNotEmpty(), onClick = { onSave(product?.id, date, amount, units, commission, account?.id, note) }) { Text(stringResource(R.string.common_save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } },
    )
}

private const val UNIT_DECIMALS = 8

private fun percent(value: BigDecimal): String = formatDecimal(value.multiply(BigDecimal(100))) + " %"

/** Signo del porcentaje tal como se enseña: lo que se redondea a cero no sube ni baja. */
internal fun percentSign(value: BigDecimal): Long =
    value.multiply(BigDecimal(100)).setScale(2, RoundingMode.HALF_UP).signum().toLong()

internal fun signedPercent(value: BigDecimal): String = when (percentSign(value)) {
    1L -> "+" + percent(value)
    -1L -> "−" + percent(value.abs())
    else -> percent(BigDecimal.ZERO)
}

internal fun variationPercent(value: BigDecimal): String = withVariationSign(percentSign(value), signedPercent(value))

internal fun signedMoney(amount: Long, currency: String): String =
    (if (amount > 0) "+" else "") + MoneyMath.format(amount, currency)
