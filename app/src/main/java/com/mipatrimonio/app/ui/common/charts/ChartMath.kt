package com.mipatrimonio.app.ui.common.charts

import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode
import kotlin.math.roundToInt

internal data class ChartOffset(val x: Float, val y: Float)

internal fun linePoints(values: List<Long>, width: Float, height: Float): List<ChartOffset> {
    if (values.isEmpty()) return emptyList()

    val safeWidth = width.finiteNonNegative()
    val safeHeight = height.finiteNonNegative()
    val range = lineScale(values)
    return values.mapIndexed { index, value ->
        val x = if (values.size == 1) {
            safeWidth / 2f
        } else {
            safeWidth * index / (values.size - 1)
        }
        val y = safeHeight * (1f - ratio(BigInteger.valueOf(value).subtract(range.minimum), range.span))
        ChartOffset(x = x, y = y.coerceIn(0f, safeHeight))
    }
}

internal fun zeroAxisY(values: List<Long>, height: Float): Float {
    val safeHeight = height.finiteNonNegative()
    if (values.isEmpty()) return safeHeight

    val range = lineScale(values)
    val zeroRatio = ratio(range.minimum.negate(), range.span)
    return (safeHeight * (1f - zeroRatio)).coerceIn(0f, safeHeight)
}

internal fun nearestIndex(x: Float, count: Int, width: Float): Int {
    if (count <= 0) return -1
    if (count == 1 || !width.isFinite() || width <= 0f) return 0
    val safeX = if (x.isFinite()) x.coerceIn(0f, width) else 0f
    return ((safeX / width) * (count - 1)).roundToInt().coerceIn(0, count - 1)
}

internal fun donutSweeps(values: List<Long>): List<Float> {
    val positiveValues = values.filter { it > 0L }.map(BigInteger::valueOf)
    if (positiveValues.isEmpty()) return emptyList()

    val total = positiveValues.fold(BigInteger.ZERO, BigInteger::add)
    var assigned = 0f
    return positiveValues.mapIndexed { index, value ->
        if (index == positiveValues.lastIndex) {
            (FULL_CIRCLE_DEGREES - assigned).coerceAtLeast(0f)
        } else {
            (FULL_CIRCLE_DEGREES * ratio(value, total)).coerceAtLeast(0f).also { assigned += it }
        }
    }
}

internal fun percentages(values: List<Long>): List<Int> {
    val positiveValues = values.filter { it > 0L }.map(BigInteger::valueOf)
    if (positiveValues.isEmpty()) return emptyList()

    val total = positiveValues.fold(BigInteger.ZERO, BigInteger::add)
    val divisions = positiveValues.map { it.multiply(ONE_HUNDRED).divideAndRemainder(total) }
    val result = divisions.map { it[0].toInt() }.toMutableList()
    var remaining = 100 - result.sum()
    val remainderOrder = divisions.indices.sortedWith(
        compareByDescending<Int> { divisions[it][1] }.thenBy { it },
    )
    for (index in remainderOrder) {
        if (remaining == 0) break
        result[index] += 1
        remaining -= 1
    }
    return result
}

internal fun magnitudeRatio(value: Long, maximumMagnitude: BigInteger): Float {
    if (maximumMagnitude <= BigInteger.ZERO) return 0f
    return ratio(BigInteger.valueOf(value).abs(), maximumMagnitude).coerceIn(0f, 1f)
}

internal fun maximumMagnitude(values: List<Long>): BigInteger =
    values.maxOfOrNull { BigInteger.valueOf(it).abs() } ?: BigInteger.ZERO

/** Extremos y marcas del eje. Las marcas son números redondos y quedan dentro de los extremos. */
internal data class LineScale(val minimum: BigInteger, val maximum: BigInteger, val ticks: List<Long>) {
    val span: BigInteger = maximum.subtract(minimum)

    /** Altura de [value] de 0 (arriba) a 1 (abajo). */
    fun fractionFromTop(value: Long): Float = 1f - ratio(BigInteger.valueOf(value).subtract(minimum), span)
}

/**
 * Escala ajustada a los valores, no al cero, para que se vea la evolución. El tramo mínimo es el 4 % del valor:
 * así una variación pequeña no parece grande.
 */
internal fun lineScale(values: List<Long>): LineScale {
    val lowest = BigInteger.valueOf(values.minOrNull() ?: 0L)
    val highest = BigInteger.valueOf(values.maxOrNull() ?: 0L)
    val magnitude = lowest.abs().max(highest.abs())
    if (magnitude.signum() == 0) return LineScale(BigInteger.ONE.negate(), BigInteger.ONE, listOf(0L))

    val missing = (magnitude / MINIMUM_SPAN_DIVISOR).max(BigInteger.TWO).subtract(highest.subtract(lowest)).max(BigInteger.ZERO)
    var low = lowest - missing / BigInteger.TWO
    if (lowest.signum() >= 0) low = low.max(BigInteger.ZERO)
    val high = highest + missing / BigInteger.TWO

    val step = niceStep(high - low)
    val bottom = floorDivide(low, step) * step
    val top = floorDivide(high + step - BigInteger.ONE, step) * step
    val ticks = generateSequence(bottom) { it + step }.takeWhile { it <= top }
        .filter { it in LONG_MINIMUM..LONG_MAXIMUM }.map(BigInteger::toLong).toList()
    return LineScale(bottom, top, ticks)
}

/** Paso de 1, 2 o 5 por potencia de diez, con unos tres tramos. */
private fun niceStep(span: BigInteger): BigInteger {
    val raw = (span + BigInteger.TWO) / BigInteger.valueOf(3L)
    val power = BigInteger.TEN.pow(raw.toString().length - 1)
    return listOf(1L, 2L, 5L, 10L).map { power * BigInteger.valueOf(it) }.first { it >= raw }
}

private fun floorDivide(value: BigInteger, divisor: BigInteger): BigInteger {
    val (quotient, remainder) = value.divideAndRemainder(divisor)
    return if (remainder.signum() < 0) quotient - BigInteger.ONE else quotient
}

private fun ratio(numerator: BigInteger, denominator: BigInteger): Float {
    if (denominator == BigInteger.ZERO) return 0f
    return BigDecimal(numerator)
        .divide(BigDecimal(denominator), RATIO_SCALE, RoundingMode.HALF_EVEN)
        .toFloat()
}

private fun Float.finiteNonNegative(): Float = if (isFinite() && this > 0f) this else 0f

private const val FULL_CIRCLE_DEGREES = 360f
private const val RATIO_SCALE = 12
private val MINIMUM_SPAN_DIVISOR = BigInteger.valueOf(25L)
private val LONG_MINIMUM = BigInteger.valueOf(Long.MIN_VALUE)
private val LONG_MAXIMUM = BigInteger.valueOf(Long.MAX_VALUE)
private val ONE_HUNDRED = BigInteger.valueOf(100L)
