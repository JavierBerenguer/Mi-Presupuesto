package com.mipatrimonio.app.ui.common.charts

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Composable
fun LineChart(
    points: List<ChartPoint>,
    formatValue: (Long) -> String,
    description: String,
    emptyText: String,
    modifier: Modifier = Modifier,
    formatAxis: (Long) -> String = formatValue,
    overlay: ChartSeries? = null,
    primaryLabel: String? = null,
) {
    if (points.isEmpty()) {
        Box(
            modifier = modifier.fillMaxWidth().height(LINE_CHART_HEIGHT).semantics(mergeDescendants = true) {
                contentDescription = description
            },
            contentAlignment = Alignment.Center,
        ) {
            Text(emptyText, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }

    val secondSeries = overlay?.takeIf { it.values.size == points.size }
    var selectedIndex by remember(points, secondSeries) { mutableStateOf<Int?>(null) }
    var focused by remember { mutableStateOf(false) }
    val values = remember(points) { points.map(ChartPoint::value) }
    val scale = remember(values, secondSeries) { lineScale(values + secondSeries?.values.orEmpty()) }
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
    val chartTop = if (secondSeries == null) LINE_TOP_PADDING else maxOf(LINE_TOP_PADDING, labelHeight / 2)
    val axisHeight = if (secondSeries == null) AXIS_LABEL_HEIGHT else maxOf(AXIS_LABEL_HEIGHT, labelHeight)
    val chartEnd = MARKER_OUTER_RADIUS

    fun labelsAt(index: Int): List<String> {
        val value = formatValue(points[index].value)
        val alternate = secondSeries?.let { "${it.name} · ${formatValue(it.values[index])}" }
        return listOfNotNull(primaryLabel?.let { "$it · $value" } ?: value, alternate)
    }

    fun describePoint(index: Int): String =
        (listOf(points[index].label) + labelsAt(index)).joinToString()

    val select: (Int) -> Unit = { index -> selectedIndex = index }
    val chartModifier = modifier.semantics(mergeDescendants = true) {
        contentDescription = description
        if (secondSeries != null) {
            val current = selectedIndex
            if (current != null) stateDescription = describePoint(current)
            val targets = if (current == null) listOf(0, points.lastIndex / 2, points.lastIndex)
                else listOf(0, current - 1, current + 1, points.lastIndex)
            customActions = targets.distinct().filter { it in points.indices && it != current }.map { index ->
                CustomAccessibilityAction(describePoint(index)) {
                    select(index)
                    true
                }
            }
        }
    }
    val overlaySelection = if (secondSeries == null) Modifier else Modifier
        .then(if (focused) Modifier.border(2.dp, lineColor) else Modifier)
        .onFocusChanged { focused = it.isFocused }
        .onKeyEvent { event ->
            if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
            val current = selectedIndex ?: points.lastIndex
            val index = when (event.key) {
                Key.DirectionLeft -> (current - 1).coerceAtLeast(0)
                Key.DirectionRight -> (current + 1).coerceAtMost(points.lastIndex)
                Key.Enter -> current
                else -> return@onKeyEvent false
            }
            select(index)
            true
        }
        .focusable()
        .selectLinePoint(points, secondSeries, chartStart, chartEnd, select)

    Box(modifier = chartModifier.fillMaxWidth().height(LINE_CHART_HEIGHT).then(overlaySelection)) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = chartStart, top = chartTop, end = chartEnd, bottom = axisHeight)
                .then(if (secondSeries == null) Modifier.selectLinePoint(points, select = select) else Modifier),
        ) {
            val mappedPoints = linePoints(values, size.width, size.height, scale)
            scale.ticks.forEach { tick ->
                val y = size.height * scale.fractionFromTop(tick)
                drawLine(guideColor, Offset(0f, y), Offset(size.width, y), strokeWidth = GUIDE_STROKE.toPx())
            }

            val zeroY = zeroAxisY(values, size.height, scale)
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

            secondSeries?.let { series ->
                val mappedOverlay = linePoints(series.values, size.width, size.height, scale)
                drawPath(
                    smoothPath(mappedOverlay),
                    series.color,
                    style = Stroke(
                        width = LINE_STROKE.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx())),
                    ),
                )
                selectedIndex?.let { index ->
                    val marker = mappedOverlay[index]
                    drawCircle(markerOuterColor, radius = MARKER_OUTER_RADIUS.toPx(), center = Offset(marker.x, marker.y))
                    drawCircle(series.color, radius = MARKER_INNER_RADIUS.toPx(), center = Offset(marker.x, marker.y))
                }
            }

            val last = mappedPoints.last()
            drawCircle(markerOuterColor, radius = MARKER_OUTER_RADIUS.toPx(), center = Offset(last.x, last.y))
            drawCircle(lineColor, radius = MARKER_INNER_RADIUS.toPx(), center = Offset(last.x, last.y))
            selectedIndex?.let { mappedPoints.getOrNull(it) }?.let { selected ->
                drawCircle(markerOuterColor, radius = MARKER_OUTER_RADIUS.toPx(), center = Offset(selected.x, selected.y))
                drawCircle(lineColor, radius = MARKER_INNER_RADIUS.toPx(), center = Offset(selected.x, selected.y))
            }
        }

        val chartHeight = LINE_CHART_HEIGHT - chartTop - axisHeight
        scale.ticks.forEachIndexed { index, tick ->
            Text(
                guideLabels[index],
                modifier = Modifier.align(Alignment.TopStart).width(labelWidth)
                    .offset(y = chartTop + chartHeight * scale.fractionFromTop(tick) - labelHeight / 2),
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
                    values = labelsAt(index),
                    modifier = Modifier.align(if (onStart) Alignment.TopStart else Alignment.TopEnd)
                        .padding(start = if (onStart) chartStart else 0.dp),
                )
            }
        }

        LineAxisLabels(
            points = points,
            modifier = Modifier.align(Alignment.BottomCenter).padding(start = chartStart),
            height = axisHeight,
        )
    }
}

private fun Modifier.selectLinePoint(
    points: List<ChartPoint>,
    overlay: ChartSeries? = null,
    start: Dp = 0.dp,
    end: Dp = 0.dp,
    select: (Int) -> Unit,
): Modifier {
    fun PointerInputScope.indexAt(x: Float): Int =
        nearestIndex(x - start.toPx(), points.size, size.width - start.toPx() - end.toPx())

    return this.pointerInput(points, overlay, start, end) {
        detectTapGestures { position -> select(indexAt(position.x)) }
    }.pointerInput(points, overlay, start, end) {
        detectHorizontalDragGestures(
            onDragStart = { position -> select(indexAt(position.x)) },
            onHorizontalDrag = { change, _ ->
                select(indexAt(change.position.x))
                change.consume()
            },
        )
    }
}

@Composable
private fun LineTooltip(label: String, values: List<String>, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = TOOLTIP_ALPHA),
        shape = MaterialTheme.shapes.small,
    ) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 5.dp)) {
            Text(label, style = MaterialTheme.typography.labelMedium)
            values.forEach { value -> Text(value, style = MaterialTheme.typography.labelLarge) }
        }
    }
}

@Composable
private fun LineAxisLabels(points: List<ChartPoint>, modifier: Modifier, height: Dp) {
    val indices = when (points.size) {
        1 -> listOf(0)
        2 -> listOf(0, 1)
        else -> listOf(0, points.lastIndex / 2, points.lastIndex)
    }
    Row(
        modifier = modifier.fillMaxWidth().height(height),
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
