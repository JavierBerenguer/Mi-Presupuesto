package com.mipatrimonio.app.ui.common.charts

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mipatrimonio.app.domain.model.MoneyMath
import java.math.BigDecimal
import java.math.RoundingMode

/** Mapa de cuadrados: el área de cada pieza es proporcional a su valor. Al pulsar una se ve su detalle. */
@Composable
fun TreemapChart(
    slices: List<DonutSlice>,
    formatValue: (Long) -> String,
    description: String,
    emptyText: String,
    modifier: Modifier = Modifier,
    height: Dp = TREEMAP_HEIGHT,
) {
    val ordered = remember(slices) { slices.filter { it.valueMinor > 0L }.sortedByDescending(DonutSlice::valueMinor) }
    if (ordered.isEmpty()) {
        Box(modifier.fillMaxWidth().height(height), contentAlignment = Alignment.Center) {
            Text(emptyText, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    val values = remember(ordered) { ordered.map(DonutSlice::valueMinor) }
    val shares = remember(values) { shareTexts(values) }
    var selected by remember(ordered) { mutableStateOf<Int?>(null) }

    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        BoxWithConstraints(Modifier.fillMaxWidth().height(height).semantics { contentDescription = description }) {
            // El hueco va a la derecha y abajo de cada pieza; el de los bordes cae fuera.
            val tiles = remember(values, maxWidth, height) {
                treemapTiles(values, maxWidth.value + TILE_GAP, height.value + TILE_GAP)
            }
            tiles.forEachIndexed { index, tile ->
                val slice = ordered[index]
                val tileWidth = visibleSide(tile.width)
                val tileHeight = visibleSide(tile.height)
                Tile(
                    slice = slice,
                    share = shares[index],
                    spoken = "${slice.label}, ${shares[index]}, ${formatValue(slice.valueMinor)}",
                    selected = selected == index,
                    onClick = { selected = if (selected == index) null else index },
                    width = tileWidth.dp,
                    height = tileHeight.dp,
                    // Las piezas muy finas del borde se arriman hacia dentro para no quedar en el hueco sobrante.
                    modifier = Modifier.offset(
                        minOf(tile.x, maxWidth.value - tileWidth).coerceAtLeast(0f).dp,
                        minOf(tile.y, height.value - tileHeight).coerceAtLeast(0f).dp,
                    ),
                )
            }
        }
        selected?.let { index -> ordered.getOrNull(index)?.let { DonutSelection(it, shares[index], formatValue) } }
    }
}

@Composable
private fun Tile(
    slice: DonutSlice,
    share: String,
    spoken: String,
    selected: Boolean,
    onClick: () -> Unit,
    width: Dp,
    height: Dp,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(minOf(10.dp, width / 4, height / 4))
    val content = readableOn(slice.color)
    // Lo que cabe depende también del tamaño de letra del teléfono.
    val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    Box(
        modifier.size(width, height).clip(shape).background(slice.color)
            .then(if (selected) Modifier.border(3.dp, MaterialTheme.colorScheme.onSurface, shape) else Modifier)
            .selectable(selected, onClick = onClick)
            .semantics { contentDescription = spoken },
    ) {
        when {
            width >= 72.dp * scale && height >= 50.dp * scale -> Column(
                Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 8.dp).clearAndSetSemantics {},
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                TileName(slice.label, content, if (height >= 74.dp * scale) 2 else 1)
                TileShare(share, content)
            }
            width >= 110.dp * scale && height >= 26.dp * scale -> Row(
                Modifier.fillMaxSize().padding(horizontal = 10.dp).clearAndSetSemantics {},
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TileName(slice.label, content, 1, Modifier.weight(1f))
                TileShare(share, content)
            }
            // En las pequeñas manda el nombre; el porcentaje sale al pulsar.
            width >= 40.dp * scale && height >= 18.dp * scale -> Column(
                Modifier.align(Alignment.Center).padding(horizontal = 4.dp).clearAndSetSemantics {},
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                SmallTileText(slice.label, content)
                if (width >= 48.dp * scale && height >= 34.dp * scale) SmallTileText(share, content)
            }
        }
    }
}

@Composable
private fun TileName(text: String, color: Color, lines: Int, modifier: Modifier = Modifier) {
    Text(
        text, modifier, color = color, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold,
        maxLines = lines, overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun SmallTileText(text: String, color: Color) {
    Text(text, color = color, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun TileShare(text: String, color: Color, modifier: Modifier = Modifier) {
    Text(text, modifier, color = color, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
}

/** Lado que se dibuja: descuenta el hueco, menos en las piezas finas, que si no desaparecerían. */
internal fun visibleSide(side: Float): Float = (side - minOf(TILE_GAP, side / 2f)).coerceAtLeast(MINIMUM_SIDE)

/** Porcentaje de cada valor, con dos decimales como en la web. */
internal fun shareTexts(values: List<Long>): List<String> {
    val total = values.fold(BigDecimal.ZERO) { sum, value -> sum + BigDecimal(value) }
    return values.map { shareText(it, total) }
}

internal fun shareText(value: Long, total: Long): String = shareText(value, BigDecimal(total))

/** Lo que tiene valor pero redondearía a 0 se dice «<0.01 %». */
private fun shareText(value: Long, total: BigDecimal): String {
    val percent = BigDecimal(value).multiply(BigDecimal(100)).divide(total, 4, RoundingMode.HALF_UP)
    return if (value > 0L && percent < BigDecimal("0.005")) "<0.01 %" else MoneyMath.formatNumber(percent, 2, 2, RoundingMode.HALF_UP) + " %"
}

/** Con más piezas, más sitio para sus nombres. */
internal fun treemapHeight(pieces: Int): Dp = TREEMAP_HEIGHT + 20.dp * (pieces - 12).coerceAtLeast(0)

/** Texto claro u oscuro, el que más contraste con [background]. */
internal fun readableOn(background: Color): Color {
    val luminance = background.luminance()
    val withWhite = 1.05f / (luminance + 0.05f)
    val withDark = (luminance + 0.05f) / (TILE_DARK_TEXT.luminance() + 0.05f)
    return if (withDark >= withWhite) TILE_DARK_TEXT else Color.White
}

private val TILE_DARK_TEXT = Color(0xFF0B1410)
internal val TREEMAP_HEIGHT = 320.dp
private const val TILE_GAP = 5f
private const val MINIMUM_SIDE = 2f
