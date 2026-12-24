package com.mipatrimonio.app.ui.portfolio

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.mipatrimonio.app.R
import com.mipatrimonio.app.domain.model.MoneyMath
import com.mipatrimonio.app.ui.common.formatDate
import java.math.BigDecimal

@Composable
internal fun PortfolioComparisonChart(referenceName: String, points: List<ComparisonReturn>) {
    val description = stringResource(R.string.cartera_comparison_description, referenceName)
    if (points.size < 2) {
        Box(Modifier.fillMaxWidth().height(160.dp), contentAlignment = Alignment.Center) {
            Text(
                stringResource(R.string.cartera_comparison_no_data),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        return
    }

    val theme = MaterialTheme.colorScheme
    val first = points.first().date.toEpochDay()
    val last = points.last()
    val days = last.date.toEpochDay() - first
    val min = minOf(BigDecimal.ZERO, points.minOf { minOf(it.portfolio, it.reference) })
    val max = maxOf(BigDecimal.ZERO, points.maxOf { maxOf(it.portfolio, it.reference) })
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

            fun curve(rate: (ComparisonReturn) -> BigDecimal) = Path().apply {
                points.forEachIndexed { index, point ->
                    val x = size.width * (point.date.toEpochDay() - first).toFloat() / days.toFloat()
                    val y = ordinate(rate(point))
                    if (index == 0) moveTo(x, y) else lineTo(x, y)
                }
            }
            drawPath(curve(ComparisonReturn::portfolio), theme.primary, style = Stroke(width = 3.dp.toPx()))
            drawPath(
                curve(ComparisonReturn::reference), theme.onSurface,
                style = Stroke(width = 2.dp.toPx(), pathEffect = dashedLine(5.dp.toPx())),
            )
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(formatDate(points.first().date), Modifier.weight(1f), color = theme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
        Text(
            formatDate(last.date), Modifier.weight(1f), color = theme.onSurfaceVariant,
            style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.End,
        )
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        ComparisonLegend(stringResource(R.string.cartera_comparison_portfolio), last.portfolio, theme.primary, dashed = false)
        ComparisonLegend(referenceName, last.reference, theme.onSurface, dashed = true)
    }
}

@Composable
private fun ComparisonLegend(label: String, rate: BigDecimal, color: Color, dashed: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Canvas(Modifier.size(width = 24.dp, height = 12.dp)) {
            drawLine(
                color, Offset(0f, center.y), Offset(size.width, center.y),
                strokeWidth = if (dashed) 2.dp.toPx() else 3.dp.toPx(),
                pathEffect = if (dashed) dashedLine(5.dp.toPx()) else null,
            )
        }
        Text(
            stringResource(R.string.cartera_comparison_legend, label, signedPercent(rate)),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

private fun dashedLine(length: Float) = PathEffect.dashPathEffect(floatArrayOf(length, length))
