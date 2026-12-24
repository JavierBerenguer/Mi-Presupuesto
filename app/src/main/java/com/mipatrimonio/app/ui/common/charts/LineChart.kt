package com.mipatrimonio.app.ui.common.charts

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
fun LineChart(
    points: List<ChartPoint>,
    formatValue: (Long) -> String,
    description: String,
    emptyText: String,
    modifier: Modifier = Modifier,
    formatAxis: (Long) -> String = formatValue,
) {
    val semanticModifier = modifier.semantics(mergeDescendants = true) {
        contentDescription = description
    }
    if (points.isEmpty()) {
        Box(
            modifier = semanticModifier.fillMaxWidth().height(LINE_CHART_HEIGHT),
            contentAlignment = Alignment.Center,
        ) {
            Text(emptyText, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }

    // El último valor ya está marcado; el recuadro sale al pulsar un punto.
    var selectedIndex by remember(points) { mutableStateOf<Int?>(null) }
    val values = remember(points) { points.map(ChartPoint::value) }
    val scale = remember(values) { lineScale(values) }
    val lineColor = MaterialTheme.colorScheme.primary
    val guideColor = MaterialTheme.colorScheme.outlineVariant
    val zeroColor = MaterialTheme.colorScheme.onSurfaceVariant
    val markerOuterColor = MaterialTheme.colorScheme.surface
    val guideLabels = scale.ticks.map(formatAxis)
    val labelStyle = MaterialTheme.typography.labelSmall
    val textMeasurer = rememberTextMeasurer()
    val labelWidth = with(LocalDensity.current) {
        (guideLabels.maxOfOrNull { textMeasurer.measure(AnnotatedString(it), style = labelStyle).size.width } ?: 0).toDp()
    }
    val labelHeight = with(LocalDensity.current) { labelStyle.lineHeight.toDp() }
    val chartStart = labelWidth + 8.dp

    Box(modifier = semanticModifier.fillMaxWidth().height(LINE_CHART_HEIGHT)) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = chartStart, top = LINE_TOP_PADDING, end = MARKER_OUTER_RADIUS, bottom = AXIS_LABEL_HEIGHT)
                .pointerInput(points) {
                    detectTapGestures { position ->
                        selectedIndex = nearestIndex(position.x, points.size, size.width.toFloat())
                    }
                }
                .pointerInput(points) {
                    detectHorizontalDragGestures(
                        onDragStart = { position ->
                            selectedIndex = nearestIndex(position.x, points.size, size.width.toFloat())
                        },
                        onHorizontalDrag = { change, _ ->
                            selectedIndex = nearestIndex(change.position.x, points.size, size.width.toFloat())
                            change.consume()
                        },
                    )
                },
        ) {
            val mappedPoints = linePoints(values, size.width, size.height)
            scale.ticks.forEach { tick ->
                val y = size.height * scale.fractionFromTop(tick)
                drawLine(guideColor, Offset(0f, y), Offset(size.width, y), strokeWidth = GUIDE_STROKE.toPx())
            }

            val zeroY = zeroAxisY(values, size.height)
            if (0L in scale.ticks) {
                drawLine(zeroColor, Offset(0f, zeroY), Offset(size.width, zeroY), strokeWidth = ZERO_STROKE.toPx())
            }

            val linePath = smoothPath(mappedPoints)
            val areaPath = smoothPath(mappedPoints).apply {
                lineTo(mappedPoints.last().x, zeroY)
                lineTo(mappedPoints.first().x, zeroY)
                close()
            }
            drawPath(
                areaPath,
                Brush.verticalGradient(listOf(lineColor.copy(alpha = AREA_ALPHA), lineColor.copy(alpha = 0f))),
            )
            drawPath(linePath, lineColor, style = Stroke(width = LINE_STROKE.toPx()))

            val last = mappedPoints.last()
            drawCircle(markerOuterColor, radius = MARKER_OUTER_RADIUS.toPx(), center = Offset(last.x, last.y))
            drawCircle(lineColor, radius = MARKER_INNER_RADIUS.toPx(), center = Offset(last.x, last.y))
            selectedIndex?.let { mappedPoints.getOrNull(it) }?.let { selected ->
                drawCircle(markerOuterColor, radius = MARKER_OUTER_RADIUS.toPx(), center = Offset(selected.x, selected.y))
                drawCircle(lineColor, radius = MARKER_INNER_RADIUS.toPx(), center = Offset(selected.x, selected.y))
            }
        }

        val chartHeight = LINE_CHART_HEIGHT - LINE_TOP_PADDING - AXIS_LABEL_HEIGHT
        scale.ticks.forEachIndexed { index, tick ->
            Text(
                guideLabels[index],
                modifier = Modifier.align(Alignment.TopStart).width(labelWidth)
                    .offset(y = LINE_TOP_PADDING + chartHeight * scale.fractionFromTop(tick) - labelHeight / 2),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = labelStyle,
                textAlign = TextAlign.End,
                maxLines = 1,
                softWrap = false,
            )
        }

        selectedIndex?.let { index ->
            points.getOrNull(index)?.let { selected ->
                // En el lado contrario al dedo, para no taparlo.
                val onStart = index > points.lastIndex / 2
                LineTooltip(
                    label = selected.label,
                    value = formatValue(selected.value),
                    modifier = Modifier.align(if (onStart) Alignment.TopStart else Alignment.TopEnd)
                        .padding(start = if (onStart) chartStart else 0.dp),
                )
            }
        }

        LineAxisLabels(points = points, modifier = Modifier.align(Alignment.BottomCenter).padding(start = chartStart))
    }
}

@Composable
private fun LineTooltip(label: String, value: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = TOOLTIP_ALPHA),
        shape = MaterialTheme.shapes.small,
    ) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 5.dp)) {
            Text(label, style = MaterialTheme.typography.labelMedium)
            Text(value, style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
private fun LineAxisLabels(points: List<ChartPoint>, modifier: Modifier = Modifier) {
    val indices = when (points.size) {
        1 -> listOf(0)
        2 -> listOf(0, 1)
        else -> listOf(0, points.lastIndex / 2, points.lastIndex)
    }
    Row(
        modifier = modifier.fillMaxWidth().height(AXIS_LABEL_HEIGHT),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Bottom,
    ) {
        indices.forEach { index ->
            Text(
                text = points[index].label,
                modifier = Modifier.weight(1f),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = when {
                    indices.size == 1 -> TextAlign.Center
                    index == indices.first() -> TextAlign.Start
                    index == indices.last() -> TextAlign.End
                    else -> TextAlign.Center
                },
            )
        }
    }
}

private fun smoothPath(points: List<ChartOffset>): Path = Path().apply {
    if (points.isEmpty()) return@apply
    moveTo(points.first().x, points.first().y)
    points.zipWithNext().forEach { (start, end) ->
        val middleX = (start.x + end.x) / 2f
        cubicTo(middleX, start.y, middleX, end.y, end.x, end.y)
    }
}

private val LINE_CHART_HEIGHT = 200.dp
private val LINE_TOP_PADDING = 12.dp
private val AXIS_LABEL_HEIGHT = 24.dp
private val LINE_STROKE = 2.dp
private val ZERO_STROKE = 1.5.dp
private val GUIDE_STROKE = 1.dp
private val MARKER_OUTER_RADIUS = 6.dp
private val MARKER_INNER_RADIUS = 4.dp
private const val AREA_ALPHA = 0.34f
private const val TOOLTIP_ALPHA = 0.94f
