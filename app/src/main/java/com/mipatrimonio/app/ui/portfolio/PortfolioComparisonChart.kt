package com.mipatrimonio.app.ui.portfolio

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.mipatrimonio.app.R
import com.mipatrimonio.app.data.sync.PortfolioIndex
import com.mipatrimonio.app.domain.calc.PortfolioReturn
import com.mipatrimonio.app.domain.model.MoneyMath
import com.mipatrimonio.app.ui.common.formatDate
import java.math.BigDecimal
import java.math.RoundingMode

private data class ReturnLine(
    val name: String,
    val rates: List<BigDecimal?>,
    val color: Color,
    val dash: List<Int> = emptyList(),
) {
    fun pathEffect(density: Float): PathEffect? = dash.takeIf { it.isNotEmpty() }?.let {
        PathEffect.dashPathEffect(it.map { length -> length * density }.toFloatArray())
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PortfolioComparisonChart(
    indices: List<PortfolioIndex>,
    returns: PortfolioReturn?,
    selected: List<String>,
    onToggleIndex: (String) -> Unit,
) {
    val available = indices.filter { returns?.referenceRates?.containsKey(it.id) == true }
    if (available.isNotEmpty()) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            available.forEach { index ->
                FilterChip(
                    selected = index.id in selected,
                    onClick = { onToggleIndex(index.id) },
                    label = { Text(index.name) },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }
        }
    }
    if (returns == null || returns.rates.none { it != null }) {
        Text(stringResource(R.string.cartera_comparison_no_data), color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    val personal = ReturnLine(
        stringResource(R.string.cartera_comparison_portfolio), returns.rates, MaterialTheme.colorScheme.primary,
    )
    val references = available.filter { it.id in selected }.map { index ->
        index.returnLine(returns.referenceRates.getValue(index.id))
    }
    val lines = listOf(personal) + references
    ReturnPlot(returns, lines)
    ReturnLegend(lines, returns.rates.lastOrNull())
}

@Composable
private fun PortfolioIndex.returnLine(rates: List<BigDecimal?>): ReturnLine {
    val theme = MaterialTheme.colorScheme
    val dark = theme.surface.luminance() < 0.5f
    return when (id) {
        "mundo" -> ReturnLine(name, rates, theme.tertiary, listOf(8, 4))
        "sp500" -> ReturnLine(name, rates, if (dark) Color(0xFFF08686) else Color(0xFFA3293D), listOf(2, 4))
        "6040" -> ReturnLine(name, rates, if (dark) Color(0xFF91BEFF) else Color(0xFF285D9F), listOf(8, 4, 2, 4))
        else -> ReturnLine(name, rates, if (dark) Color(0xFFB8B8B8) else Color(0xFF626262))
    }
}

@Composable
private fun ReturnPlot(result: PortfolioReturn, lines: List<ReturnLine>) {
    val description = stringResource(R.string.cartera_comparison_description)
    val theme = MaterialTheme.colorScheme
    val first = result.dates.first()
    val last = result.dates.last()
    val days = last.toEpochDay() - first.toEpochDay()
    val rates = lines.flatMap { it.rates.filterNotNull() }
    val min = minOf(BigDecimal.ZERO, rates.min())
    val max = maxOf(BigDecimal.ZERO, rates.max())
    val flat = min.compareTo(max) == 0
    val low = if (flat) BigDecimal("-0.01") else min
    val high = if (flat) BigDecimal("0.01") else max
    val span = high - low

    Row(Modifier.fillMaxWidth().height(160.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.fillMaxHeight().widthIn(max = 100.dp), verticalArrangement = Arrangement.SpaceBetween) {
            listOf(high, (high + low) / BigDecimal(2), low).forEach { tick ->
                Text(signedPercent(tick), color = theme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
            }
        }
        Canvas(
            Modifier.weight(1f).fillMaxHeight().padding(vertical = 10.dp, horizontal = 2.dp)
                .semantics { contentDescription = description },
        ) {
            fun ordinate(rate: BigDecimal) = size.height * (high - rate).divide(span, MoneyMath.CONTEXT).toFloat()
            val zero = ordinate(BigDecimal.ZERO)
            listOf(0f, size.height / 2f, size.height).forEach { y ->
                drawLine(theme.outlineVariant, Offset(0f, y), Offset(size.width, y), strokeWidth = 1.dp.toPx())
            }
            drawLine(theme.onSurfaceVariant, Offset(0f, zero), Offset(size.width, zero), strokeWidth = 1.dp.toPx())
            lines.asReversed().forEach { line ->
                val path = Path()
                line.rates.forEachIndexed { index, rate ->
                    if (rate == null) return@forEachIndexed
                    val elapsed = result.dates[index].toEpochDay() - first.toEpochDay()
                    val x = if (days == 0L) center.x else size.width * elapsed.toFloat() / days.toFloat()
                    val y = ordinate(rate)
                    if (line.rates.getOrNull(index - 1) == null) {
                        path.moveTo(x, y)
                        if (line.rates.getOrNull(index + 1) == null) drawCircle(line.color, 3.dp.toPx(), Offset(x, y))
                    } else {
                        path.lineTo(x, y)
                    }
                }
                val width = if (line === lines.first()) 3.dp else 2.dp
                drawPath(path, line.color, style = Stroke(width = width.toPx(), pathEffect = line.pathEffect(density)))
            }
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(formatDate(first), Modifier.weight(1f), color = theme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
        if (first != last) {
            Text(
                formatDate(last), Modifier.weight(1f), color = theme.onSurfaceVariant,
                style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.End,
            )
        }
    }
}

@Composable
private fun ReturnLegend(lines: List<ReturnLine>, personalRate: BigDecimal?) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val compact = maxWidth < 320.dp || LocalDensity.current.fontScale > 1.15f
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            lines.forEachIndexed { index, line ->
                val rate = line.rates.lastOrNull()
                val difference = if (index > 0 && rate != null && personalRate != null) personalRate - rate else null
                val position = difference?.let {
                    val points = it.movePointRight(2).setScale(1, RoundingMode.HALF_UP)
                    if (points.signum() == 0) stringResource(R.string.cartera_comparison_equal)
                    else stringResource(
                        if (it.signum() > 0) R.string.cartera_comparison_ahead else R.string.cartera_comparison_behind,
                        MoneyMath.formatNumber(points.abs(), 1, 1, RoundingMode.HALF_UP),
                    )
                }
                val rateLabel = rate?.let(::signedPercent) ?: stringResource(R.string.cartera_not_available)
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Canvas(Modifier.size(width = 30.dp, height = 12.dp)) {
                            drawLine(
                                line.color, Offset(0f, center.y), Offset(size.width, center.y),
                                strokeWidth = 2.dp.toPx(), pathEffect = line.pathEffect(density),
                            )
                        }
                        Text(line.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        Text(rateLabel, Modifier.weight(0.7f), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.End)
                        if (!compact) {
                            Text(position.orEmpty(), Modifier.weight(1.3f), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    if (compact && position != null) {
                        Text(position, Modifier.padding(start = 38.dp), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}
