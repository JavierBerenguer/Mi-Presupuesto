package com.mipatrimonio.app.ui.common.charts

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.math.MathContext

@Composable
fun SimpleBarChart(
    points: List<ChartPoint>,
    describeValue: (ChartPoint) -> String,
    modifier: Modifier = Modifier,
    mean: Long? = null,
    highlightedIndex: Int? = null,
    color: Color = MaterialTheme.colorScheme.primary,
    valueLabel: ((ChartPoint) -> String)? = null,
) {
    if (points.isEmpty()) return

    var selectedIndex by remember(points, highlightedIndex) { mutableStateOf<Int?>(null) }
    var focused by remember { mutableStateOf(false) }
    val descriptions = points.map(describeValue)
    val axisColor = MaterialTheme.colorScheme.onSurfaceVariant
    val selectionColor = MaterialTheme.colorScheme.primaryContainer
    val focusColor = MaterialTheme.colorScheme.primary
    val range = remember(points, mean) { SimpleBarRange(points.map(ChartPoint::value), mean) }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (valueLabel != null) {
            Row(Modifier.fillMaxWidth()) {
                points.forEach { point ->
                    Text(
                        valueLabel(point),
                        modifier = Modifier.weight(1f),
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
        }
        Canvas(
            Modifier.fillMaxWidth().height(132.dp)
                .onFocusChanged { focused = it.isFocused }
                .onKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                    val current = selectedIndex ?: highlightedIndex?.takeIf { it in points.indices } ?: 0
                    selectedIndex = when (event.key) {
                        Key.DirectionLeft -> (current - 1).coerceAtLeast(0)
                        Key.DirectionRight -> (current + 1).coerceAtMost(points.lastIndex)
                        Key.Enter -> current
                        else -> return@onKeyEvent false
                    }
                    true
                }
                .focusable()
                .semantics {
                    contentDescription = descriptions.joinToString()
                    customActions = descriptions.mapIndexed { index, label ->
                        CustomAccessibilityAction(label) {
                            selectedIndex = index
                            true
                        }
                    }
                }
                .pointerInput(points) {
                    detectTapGestures { position ->
                        selectedIndex = barIndexAt(position.x, points.size, size.width.toFloat())
                    }
                },
        ) {
            val slot = size.width / points.size
            val barWidth = minOf(slot * 0.62f, 36.dp.toPx())
            val zeroY = size.height * range.fractionFromTop(0L)
            selectedIndex?.let { index ->
                drawRect(selectionColor, Offset(slot * index, 0f), Size(slot, size.height))
            }
            drawLine(axisColor, Offset(0f, zeroY), Offset(size.width, zeroY), strokeWidth = 1.dp.toPx())
            points.forEachIndexed { index, point ->
                val valueY = size.height * range.fractionFromTop(point.value)
                val left = (index + 0.5f) * slot - barWidth / 2f
                val width = if (index == highlightedIndex) barWidth else barWidth * 0.78f
                drawRoundRect(
                    color = color,
                    topLeft = Offset(left + (barWidth - width) / 2f, minOf(zeroY, valueY)),
                    size = Size(width, kotlin.math.abs(zeroY - valueY)),
                    cornerRadius = CornerRadius(2.dp.toPx()),
                )
                if (index == highlightedIndex) {
                    drawLine(
                        color, Offset(left, size.height - 1.dp.toPx()),
                        Offset(left + barWidth, size.height - 1.dp.toPx()), strokeWidth = 2.dp.toPx(),
                    )
                }
            }
            mean?.let {
                val y = size.height * range.fractionFromTop(it)
                drawLine(
                    axisColor, Offset(0f, y), Offset(size.width, y),
                    strokeWidth = 1.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 3.dp.toPx())),
                )
            }
            if (focused) {
                val inset = 1.dp.toPx()
                drawRect(
                    focusColor, Offset(inset, inset), Size(size.width - 2 * inset, size.height - 2 * inset),
                    style = Stroke(width = 2 * inset),
                )
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(points.first().label, style = MaterialTheme.typography.labelSmall)
            if (points.size > 1) Text(points.last().label, style = MaterialTheme.typography.labelSmall)
        }
        selectedIndex?.let { index ->
            Text(
                descriptions[index],
                modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

internal class SimpleBarRange(values: List<Long>, mean: Long?) {
    private val maximum = maxOf(0L, values.maxOrNull() ?: 0L, mean ?: 0L).toBigDecimal()
    private val minimum = minOf(0L, values.minOrNull() ?: 0L, mean ?: 0L).toBigDecimal()
    private val span = maximum.subtract(minimum)

    fun fractionFromTop(value: Long): Float =
        if (span.signum() == 0) 1f
        else maximum.subtract(value.toBigDecimal()).divide(span, MathContext.DECIMAL64).toFloat()
}

internal fun barIndexAt(x: Float, count: Int, width: Float): Int =
    ((x / width) * count).toInt().coerceIn(0, count - 1)
