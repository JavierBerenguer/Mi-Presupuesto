package com.mipatrimonio.app.ui.common.charts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChartMathTest {
    @Test
    fun `linea desde cero llega hasta el eje`() {
        val points = linePoints(listOf(0L, 50L, 100L), width = 200f, height = 100f)

        assertOffset(points[0], x = 0f, y = 100f)
        assertOffset(points[1], x = 100f, y = 50f)
        assertOffset(points[2], x = 200f, y = 0f)
        assertEquals(100f, zeroAxisY(listOf(0L, 50L, 100L), 100f), TOLERANCE)
    }

    @Test
    fun `linea con negativos coloca el eje cero dentro del grafico`() {
        val values = listOf(-100L, 0L, 100L)
        val points = linePoints(values, width = 200f, height = 100f)

        assertOffset(points[0], x = 0f, y = 100f)
        assertOffset(points[1], x = 100f, y = 50f)
        assertOffset(points[2], x = 200f, y = 0f)
        assertEquals(50f, zeroAxisY(values, 100f), TOLERANCE)
    }

    @Test
    fun `dos lineas colocan el mismo importe a la misma altura`() {
        val values = listOf(-100L, 50L, 100L)
        val contributions = listOf(50L, 100L, 150L)
        val scale = lineScale(values + contributions)
        val plottedValues = linePoints(values, width = 200f, height = 100f, scale = scale)
        val plottedContributions = linePoints(contributions, width = 200f, height = 100f, scale = scale)
        val zeroY = zeroAxisY(values, height = 100f, scale = scale)

        assertEquals(plottedValues[1].y, plottedContributions.first().y, TOLERANCE)
        assertEquals(plottedValues.last().y, plottedContributions[1].y, TOLERANCE)
        assertTrue(plottedValues.first().y > zeroY)
        assertTrue(plottedContributions.first().y < zeroY)
    }

    @Test
    fun `linea con valores iguales no divide por cero`() {
        val nonZero = linePoints(listOf(5L, 5L, 5L), width = 100f, height = 80f)
        val zero = linePoints(listOf(0L, 0L), width = 100f, height = 80f)

        nonZero.forEach { assertEquals(40f, it.y, TOLERANCE) }
        zero.forEach { assertEquals(40f, it.y, TOLERANCE) }
        assertEquals(40f, zeroAxisY(listOf(0L, 0L), 80f), TOLERANCE)
    }

    @Test
    fun `linea de un punto lo centra horizontalmente`() {
        val point = linePoints(listOf(25L), width = 120f, height = 80f).single()

        assertOffset(point, x = 60f, y = 40f)
    }

    @Test
    fun `la escala se ajusta a los valores con marcas redondas`() {
        val scale = lineScale(listOf(3_680_000L, 4_825_000L))

        assertEquals(listOf(3_500_000L, 4_000_000L, 4_500_000L, 5_000_000L), scale.ticks)
        assertEquals(1f, scale.fractionFromTop(3_500_000L), TOLERANCE)
        assertEquals(0f, scale.fractionFromTop(5_000_000L), TOLERANCE)
    }

    @Test
    fun `una variacion pequena no llena el grafico`() {
        val points = linePoints(listOf(1_240_000L, 1_240_100L), width = 100f, height = 100f)

        assertTrue(points[0].y - points[1].y < 1f)
    }

    @Test
    fun `todos los valores quedan dentro de la escala`() {
        val cases = listOf(listOf(0L), listOf(1L, 2L), listOf(-5L, -3L), listOf(-1L, 99_999L), listOf(7L, 700_001L))
        cases.forEach { values ->
            val scale = lineScale(values)
            values.forEach { assertTrue("$values", scale.fractionFromTop(it) in 0f..1f) }
            assertTrue("$values", scale.ticks.size in 1..6)
        }
    }

    @Test
    fun `indice mas cercano respeta extremos y caso unitario`() {
        assertEquals(0, nearestIndex(-20f, count = 5, width = 100f))
        assertEquals(2, nearestIndex(50f, count = 5, width = 100f))
        assertEquals(4, nearestIndex(120f, count = 5, width = 100f))
        assertEquals(0, nearestIndex(999f, count = 1, width = 0f))
        assertEquals(-1, nearestIndex(10f, count = 0, width = 100f))
    }

    @Test
    fun `sectores suman una vuelta completa`() {
        val sweeps = donutSweeps(listOf(1L, 2L, 3L))

        assertEquals(3, sweeps.size)
        assertEquals(360f, sweeps.sum(), TOLERANCE)
        assertEquals(60f, sweeps[0], TOLERANCE)
        assertEquals(120f, sweeps[1], TOLERANCE)
        assertEquals(180f, sweeps[2], TOLERANCE)
    }

    @Test
    fun `sectores ignoran valores no positivos`() {
        val sweeps = donutSweeps(listOf(-4L, 0L, 7L))

        assertEquals(listOf(360f), sweeps)
        assertTrue(donutSweeps(listOf(-1L, 0L)).isEmpty())
        assertTrue(donutSweeps(emptyList()).isEmpty())
    }

    @Test
    fun `porcentajes reparten el redondeo y suman cien`() {
        val result = percentages(listOf(1L, 1L, 1L))

        assertEquals(listOf(34, 33, 33), result)
        assertEquals(100, result.sum())
    }

    @Test
    fun `porcentajes evitan division por cero e ignoran no positivos`() {
        assertEquals(listOf(25, 75), percentages(listOf(-5L, 0L, 1L, 3L)))
        assertTrue(percentages(listOf(0L, 0L)).isEmpty())
        assertTrue(percentages(emptyList()).isEmpty())
    }

    @Test
    fun `calculos proporcionales soportan extremos de long`() {
        val points = linePoints(listOf(Long.MIN_VALUE, Long.MAX_VALUE), width = 100f, height = 100f)
        val sweeps = donutSweeps(listOf(Long.MAX_VALUE, Long.MAX_VALUE))

        points.forEach { point ->
            assertTrue(point.x.isFinite())
            assertTrue(point.y.isFinite())
        }
        assertEquals(360f, sweeps.sum(), TOLERANCE)
        assertEquals(listOf(50, 50), percentages(listOf(Long.MAX_VALUE, Long.MAX_VALUE)))
    }

    @Test
    fun `los cuadrados llenan el espacio en proporcion y sin salirse`() {
        val cases = listOf(listOf(5L), listOf(40L, 20L, 15L, 12L, 8L, 5L), listOf(1_000_000L, 3L, 1L), List(20) { 7L })
        cases.forEach { values ->
            val tiles = treemapTiles(values, width = 320f, height = 300f)
            assertEquals(values.size, tiles.size)
            tiles.forEachIndexed { index, tile ->
                assertEquals(96_000.0 * values[index] / values.sum(), (tile.width * tile.height).toDouble(), 1.0)
                assertTrue(tile.x >= 0f && tile.y >= 0f)
                assertTrue(tile.x + tile.width <= 320.01f && tile.y + tile.height <= 300.01f)
            }
            for (a in tiles.indices) for (b in a + 1 until tiles.size) {
                val overlapX = minOf(tiles[a].x + tiles[a].width, tiles[b].x + tiles[b].width) - maxOf(tiles[a].x, tiles[b].x)
                val overlapY = minOf(tiles[a].y + tiles[a].height, tiles[b].y + tiles[b].height) - maxOf(tiles[a].y, tiles[b].y)
                assertTrue("$values", overlapX <= 0.01f || overlapY <= 0.01f)
            }
        }
        assertTrue(treemapTiles(emptyList(), 320f, 300f).isEmpty())
    }

    @Test
    fun `las piezas finas del mapa siguen viendose`() {
        assertEquals(95f, visibleSide(100f), TOLERANCE)
        assertEquals(3f, visibleSide(6f), TOLERANCE)
        assertEquals(2f, visibleSide(0.1f), TOLERANCE)
        assertEquals(listOf("87.65 %", "12.35 %"), shareTexts(listOf(8_765L, 1_235L)))
        assertEquals(listOf("99.99 %", "0.01 %", "<0.01 %", "0.00 %"), shareTexts(listOf(999_945L, 51L, 4L, 0L)))
    }

    private fun assertOffset(point: ChartOffset, x: Float, y: Float) {
        assertEquals(x, point.x, TOLERANCE)
        assertEquals(y, point.y, TOLERANCE)
    }

    private companion object {
        const val TOLERANCE = 0.001f
    }
}
