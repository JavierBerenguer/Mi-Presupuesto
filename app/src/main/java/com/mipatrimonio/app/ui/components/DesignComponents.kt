package com.mipatrimonio.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ShoppingBag
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mipatrimonio.app.domain.model.MoneyMath
import com.mipatrimonio.app.R
import com.mipatrimonio.app.ui.navigation.Destino
import com.mipatrimonio.app.ui.navigation.MenuIcons
import com.mipatrimonio.app.ui.navigation.destinosCentrales
import com.mipatrimonio.app.ui.navigation.tituloEnBarra
import com.mipatrimonio.app.ui.theme.LargeAmountStyle
import com.mipatrimonio.app.ui.theme.MiPatrimonioTheme
import com.mipatrimonio.app.ui.theme.extras

enum class AmountKind { INCOME, EXPENSE, NEUTRAL }

@Composable
fun MainAmount(text: String, modifier: Modifier = Modifier) {
    BasicText(
        text = text,
        modifier = modifier,
        style = LargeAmountStyle.copy(color = LocalContentColor.current),
        maxLines = 1,
        autoSize = TextAutoSize.StepBased(minFontSize = 24.sp, maxFontSize = 40.sp, stepSize = 1.sp),
    )
}

@Composable
fun SecondaryTopBar(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
    ) {
        Row(
            Modifier.statusBarsPadding().height(56.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                Icon(
                    Icons.AutoMirrored.Outlined.ArrowBack,
                    contentDescription = androidx.compose.ui.res.stringResource(R.string.common_back),
                )
            }
            Text(
                title,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.titleLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            actions()
        }
    }
}

@Composable
fun AmountText(
    amountMinor: Long,
    currency: String,
    kind: AmountKind,
    modifier: Modifier = Modifier,
    style: TextStyle = LargeAmountStyle,
    incomeColor: Color = MaterialTheme.colorScheme.primary,
    expenseColor: Color = MaterialTheme.extras.expense,
    neutralColor: Color = MaterialTheme.colorScheme.onSurface,
) {
    val sign = when (kind) {
        AmountKind.INCOME -> "+"
        AmountKind.EXPENSE -> "−"
        AmountKind.NEUTRAL -> if (amountMinor < 0) "−" else if (amountMinor > 0) "+" else ""
    }
    val magnitudeText = MoneyMath.format(amountMinor, currency).removePrefix("-")
    val color = when (kind) {
        AmountKind.INCOME -> incomeColor
        AmountKind.EXPENSE -> expenseColor
        AmountKind.NEUTRAL -> neutralColor
    }
    Text(
        text = sign + magnitudeText,
        modifier = modifier,
        color = color,
        style = style.copy(fontFeatureSettings = "tnum"),
    )
}

@Composable
fun TransactionRow(
    icon: ImageVector,
    title: String,
    metadata: String,
    amountMinor: Long,
    currency: String,
    kind: AmountKind,
    modifier: Modifier = Modifier,
    iconTint: Color = MaterialTheme.colorScheme.primary,
    iconBackground: Color = MaterialTheme.extras.chipBackground,
    titleColor: Color = MaterialTheme.colorScheme.onSurface,
    metadataColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    onClick: (() -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(40.dp).clip(CircleShape).background(iconBackground),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(20.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, color = titleColor, style = MaterialTheme.typography.titleMedium, maxLines = 1)
            Text(
                metadata,
                color = metadataColor,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        AmountText(amountMinor, currency, kind, style = MaterialTheme.typography.titleMedium)
    }
}

/** Forma de los botones a todo el ancho. */
internal val ButtonShape = RoundedCornerShape(16.dp)

@Composable
fun SectionCard(
    modifier: Modifier = Modifier,
    title: String? = null,
    containerColor: Color = MaterialTheme.colorScheme.surface,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    content: @Composable () -> Unit,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        colors = CardDefaults.cardColors(containerColor, contentColor),
    ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            title?.let { Text(it, style = MaterialTheme.typography.titleLarge.copy(fontSize = 18.sp)) }
            content()
        }
    }
}

/** Título que se toca para desplegar [content]. */
@Composable
internal fun Disclosure(title: String, content: @Composable () -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val state = stringResource(if (expanded) R.string.cartera_exposure_expanded else R.string.cartera_exposure_collapsed)
    Column {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(MaterialTheme.shapes.small)
                .clickable(role = Role.Button) { expanded = !expanded }.semantics { stateDescription = state },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
            Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, contentDescription = null)
        }
        if (expanded) {
            Column(Modifier.fillMaxWidth().padding(bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
        }
    }
}

@Composable
fun ProgressBar(
    progress: Float,
    modifier: Modifier = Modifier,
    progressColor: Color = MaterialTheme.colorScheme.primary,
    trackColor: Color = MaterialTheme.extras.track,
) {
    val safeProgress = progress.coerceIn(0f, 1f)
    Box(
        modifier
            .fillMaxWidth()
            .height(8.dp)
            .clip(CircleShape)
            .background(trackColor)
            .semantics { progressBarRangeInfo = ProgressBarRangeInfo(safeProgress, 0f..1f) },
    ) {
        Box(Modifier.fillMaxWidth(safeProgress).fillMaxHeight().background(progressColor))
    }
}

@Composable
fun SegmentedControl(
    options: List<String>,
    selectedIndex: Int,
    onSelected: (Int) -> Unit,
    modifier: Modifier = Modifier,
    selectedContainerColor: Color = MaterialTheme.colorScheme.surfaceVariant,
    unselectedContainerColor: Color = MaterialTheme.extras.track,
    selectedContentColor: Color = MaterialTheme.colorScheme.onSurface,
    unselectedContentColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    val scroll = rememberScrollState()
    var selectedCenter by remember { mutableIntStateOf(0) }
    // Si no caben todas, la elegida queda siempre a la vista.
    LaunchedEffect(selectedCenter, scroll.maxValue) { scroll.scrollTo(selectedCenter - scroll.viewportSize / 2) }
    Box(
        modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .background(unselectedContainerColor)
            .horizontalScroll(scroll)
            .padding(4.dp)
            .selectableGroup(),
        propagateMinConstraints = true,
    ) {
        FillingRow {
            options.forEachIndexed { index, option ->
                val selected = index == selectedIndex
                Box(
                    Modifier
                        .then(
                            if (selected) Modifier.onPlaced { selectedCenter = (it.positionInParent().x + it.size.width / 2f).toInt() }
                            else Modifier,
                        )
                        .heightIn(min = 48.dp)
                        .clip(OptionShape)
                        .background(if (selected) selectedContainerColor else unselectedContainerColor)
                        .then(if (selected) Modifier.border(1.dp, MaterialTheme.colorScheme.outline, OptionShape) else Modifier)
                        .selectable(selected, role = Role.Tab, onClick = { onSelected(index) })
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        option,
                        color = if (selected) selectedContentColor else unselectedContentColor,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        softWrap = false,
                    )
                }
            }
        }
    }
}

private val OptionShape = RoundedCornerShape(10.dp)

/** Fila que reparte por igual el ancho sobrante entre sus elementos; si no caben, conserva su tamaño natural. */
@Composable
private fun FillingRow(content: @Composable () -> Unit) {
    Layout(content) { measurables, constraints ->
        val natural = measurables.map { it.maxIntrinsicWidth(Constraints.Infinity) }
        val extra = (constraints.minWidth - natural.sum()).coerceAtLeast(0) / measurables.size.coerceAtLeast(1)
        val placeables = measurables.mapIndexed { index, item -> item.measure(Constraints.fixedWidth(natural[index] + extra)) }
        layout(placeables.sumOf { it.width }.coerceAtLeast(constraints.minWidth), placeables.maxOfOrNull { it.height } ?: 0) {
            var x = 0
            placeables.forEach { it.placeRelative(x, 0); x += it.width }
        }
    }
}

@Composable
fun variationColor(value: Long): Color = when {
    value > 0 -> MaterialTheme.colorScheme.primary
    value < 0 -> MaterialTheme.extras.expense
    else -> MaterialTheme.colorScheme.onSurfaceVariant
}

@Composable
fun VariationBadge(
    value: Long,
    text: String,
    modifier: Modifier = Modifier,
) {
    val color = variationColor(value)
    val background = when {
        value > 0 -> MaterialTheme.colorScheme.primaryContainer
        value < 0 -> color.copy(alpha = 0.15f)
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    Text(
        withVariationSign(value, text),
        modifier.clip(CircleShape).background(background).padding(horizontal = 12.dp, vertical = 5.dp),
        color = color,
        style = MaterialTheme.typography.labelLarge,
    )
}

/** Variación sin píldora, para filas y tarjetas pequeñas. */
@Composable
fun VariationText(
    value: Long,
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.bodySmall,
    textAlign: TextAlign? = null,
) {
    Text(withVariationSign(value, text), modifier, color = variationColor(value), style = style, textAlign = textAlign)
}

/** Antepone flecha y signo según [value]; con cero, el texto queda igual. */
internal fun withVariationSign(value: Long, text: String): String = when {
    value > 0 -> if (text.startsWith("+")) "▲ $text" else "▲ +$text"
    value < 0 -> "▼ −" + text.removePrefix("-").removePrefix("−")
    else -> text
}

@Composable
fun RoundHeaderButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    IconButton(
        onClick = onClick,
        modifier = modifier.size(48.dp).clip(CircleShape)
            .background(MaterialTheme.colorScheme.surface)
            .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape),
        enabled = enabled,
    ) {
        content()
    }
}

/** Ancho de «Presupuesto» en negrita, medido en tamaños de letra. */
private const val LONGEST_LABEL_WIDTHS = 6.6f

@Composable
fun BottomNavBar(
    selected: Destino,
    onSelected: (Destino) -> Unit,
    onMenu: () -> Unit,
    menuOpen: Boolean = false,
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surface,
    activeColor: Color = MaterialTheme.colorScheme.primary,
    inactiveColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    Surface(modifier.fillMaxWidth().heightIn(min = 72.dp), color = containerColor) {
        val borderColor = MaterialTheme.colorScheme.outline
        // Un mismo tamaño para los cinco nombres, limitado para que «Presupuesto» quepa en su quinta parte de pantalla.
        val fitting = (LocalConfiguration.current.screenWidthDp / 5f / LONGEST_LABEL_WIDTHS).dp
        val labelSize = with(LocalDensity.current) { minOf(11.sp.toPx(), fitting.toPx()).toSp() }
        Row(
            Modifier.fillMaxWidth()
                .selectableGroup()
                .drawBehind { drawLine(borderColor, Offset.Zero, Offset(size.width, 0f), 1.dp.toPx()) },
        ) {
            (listOf(Destino.Inicio) + destinosCentrales(selected.area) + listOf(null)).forEach { destination ->
                val isSelected = if (destination == null) menuOpen else !menuOpen && destination == selected
                val color = if (isSelected) activeColor else inactiveColor
                val action = if (destination == null) {
                    Modifier.clickable(role = Role.Button, onClick = onMenu)
                        .semantics { this.selected = menuOpen }
                } else {
                    Modifier.selectable(isSelected, role = Role.Tab, onClick = { onSelected(destination) })
                }
                Column(
                    Modifier
                        .weight(1f)
                        .heightIn(min = 72.dp)
                        .then(action)
                        .padding(vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
                ) {
                    Box(
                        Modifier.size(54.dp, 30.dp).clip(CircleShape)
                            .background(if (isSelected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(destination?.icono ?: MenuIcons.menu, contentDescription = null, tint = color, modifier = Modifier.size(22.dp))
                    }
                    Text(
                        stringResource(destination?.let { tituloEnBarra(it, selected.area) } ?: R.string.nav_menu),
                        color = color,
                        fontSize = labelSize,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.SemiBold,
                        style = MaterialTheme.typography.labelSmall,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
    }
}

@Composable
fun Sparkline(
    values: List<Float>,
    description: String,
    modifier: Modifier = Modifier,
    lineColor: Color = MaterialTheme.colorScheme.primary,
    fillColor: Color = lineColor.copy(alpha = 0.10f),
) {
    Canvas(modifier.semantics { contentDescription = description }) {
        if (values.size < 2) return@Canvas
        val min = values.min()
        val max = values.max()
        val range = (max - min).takeIf { it > 0f } ?: 1f
        val stepX = size.width / (values.size - 1)
        fun point(index: Int) = Offset(
            x = index * stepX,
            y = size.height - ((values[index] - min) / range * size.height),
        )
        val line = Path().apply {
            val first = point(0)
            moveTo(first.x, first.y)
            for (i in 1 until values.size) point(i).let { lineTo(it.x, it.y) }
        }
        val fill = Path().apply {
            val first = point(0)
            moveTo(first.x, size.height)
            lineTo(first.x, first.y)
            for (i in 1 until values.size) point(i).let { lineTo(it.x, it.y) }
            lineTo(size.width, size.height)
            close()
        }
        drawPath(fill, fillColor)
        drawPath(line, lineColor, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round))
    }
}

@Composable
fun AddFab(
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    bottomPadding: androidx.compose.ui.unit.Dp = 88.dp,
    containerColor: Color = MaterialTheme.colorScheme.primary,
    contentColor: Color = MaterialTheme.colorScheme.onPrimary,
) {
    Box(modifier.fillMaxSize()) {
        FloatingActionButton(
            onClick = onClick,
            modifier = Modifier.align(Alignment.BottomEnd).padding(end = 20.dp, bottom = bottomPadding).size(60.dp),
            shape = RoundedCornerShape(20.dp),
            containerColor = containerColor,
            contentColor = contentColor,
        ) {
            Icon(Icons.Default.Add, contentDescription)
        }
    }
}

@Preview(showBackground = true, backgroundColor = 0xFF15201C)
@Composable
private fun ComponentsDarkPreview() {
    MiPatrimonioTheme {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            TransactionRow(Icons.Default.ShoppingBag, "Supermercado", "Hoy · Alimentación", 4250, "EUR", AmountKind.EXPENSE)
            SectionCard(title = "Presupuesto mensual") { ProgressBar(0.64f) }
            SegmentedControl(listOf("Mes", "Tres meses", "Año"), 0, {})
            SegmentedControl(listOf("Todos", "Gastos", "Ingresos"), 1, {})
            Sparkline(listOf(2f, 4f, 3f, 7f, 6f), "Evolución de ejemplo", Modifier.fillMaxWidth().height(72.dp))
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun ComponentsLightPreview() {
    MiPatrimonioTheme(modoOscuro = false) {
        SectionCard(Modifier.padding(16.dp), title = "Saldo") {
            AmountText(125050, "EUR", AmountKind.INCOME)
        }
    }
}

@Preview(showBackground = true, backgroundColor = 0xFF15201C)
@Composable
private fun AmountTextDarkPreview() = MiPatrimonioTheme {
    AmountText(4250, "EUR", AmountKind.EXPENSE, Modifier.padding(16.dp))
}

@Preview(showBackground = true, backgroundColor = 0xFF15201C)
@Composable
private fun TransactionRowDarkPreview() = MiPatrimonioTheme {
    TransactionRow(Icons.Default.ShoppingBag, "Librería", "Ayer · Compras", 2499, "EUR", AmountKind.EXPENSE)
}

@Preview(showBackground = true, backgroundColor = 0xFF15201C)
@Composable
private fun SectionCardDarkPreview() = MiPatrimonioTheme {
    SectionCard(Modifier.padding(16.dp), "Resumen") { Text("Contenido de ejemplo") }
}

@Preview(showBackground = true, backgroundColor = 0xFF15201C)
@Composable
private fun ProgressBarDarkPreview() = MiPatrimonioTheme {
    ProgressBar(0.75f, Modifier.padding(16.dp))
}

@Preview(showBackground = true, backgroundColor = 0xFF15201C)
@Composable
private fun SegmentedControlDarkPreview() = MiPatrimonioTheme {
    SegmentedControl(listOf("Mes", "Año"), 0, {}, Modifier.padding(16.dp))
}

@Preview(showBackground = true, backgroundColor = 0xFF15201C)
@Composable
private fun SegmentedControlShortOptionsPreview() = MiPatrimonioTheme {
    SegmentedControl(listOf("Todos", "Gastos"), 0, {}, Modifier.padding(16.dp))
}

@Preview(showBackground = true, backgroundColor = 0xFF15201C)
@Composable
private fun BottomNavBarDarkPreview() = MiPatrimonioTheme {
    BottomNavBar(Destino.Inicio, {}, {})
}

@Preview(showBackground = true, backgroundColor = 0xFF15201C, widthDp = 320, fontScale = 2f)
@Composable
private fun BottomNavBarNarrowLargeTextPreview() = MiPatrimonioTheme {
    BottomNavBar(Destino.Presupuesto, {}, {})
}

@Preview(showBackground = true, backgroundColor = 0xFF15201C)
@Composable
private fun SparklineDarkPreview() = MiPatrimonioTheme {
    Sparkline(listOf(2f, 4f, 3f, 7f), "Serie de ejemplo", Modifier.padding(16.dp).fillMaxWidth().height(80.dp))
}

@Preview(showBackground = true, backgroundColor = 0xFF15201C, heightDp = 200)
@Composable
private fun AddFabDarkPreview() = MiPatrimonioTheme {
    AddFab("Añadir", {})
}
