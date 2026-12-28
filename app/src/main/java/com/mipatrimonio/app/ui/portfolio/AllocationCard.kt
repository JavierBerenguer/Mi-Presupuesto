package com.mipatrimonio.app.ui.portfolio

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mipatrimonio.app.R
import com.mipatrimonio.app.data.sync.PortfolioAllocation
import com.mipatrimonio.app.data.sync.PortfolioAllocationGrouping
import com.mipatrimonio.app.data.sync.PortfolioAllocationRow
import com.mipatrimonio.app.data.sync.PortfolioAllocationStatus
import com.mipatrimonio.app.domain.model.Currencies
import com.mipatrimonio.app.domain.model.MoneyMath
import com.mipatrimonio.app.ui.common.AmountField
import com.mipatrimonio.app.ui.common.MoneyColors
import com.mipatrimonio.app.ui.common.formatDecimal
import com.mipatrimonio.app.ui.components.SectionCard
import com.mipatrimonio.app.ui.components.WealthNote
import com.mipatrimonio.app.ui.components.WealthRow
import com.mipatrimonio.app.ui.components.WealthRows
import com.mipatrimonio.app.ui.theme.extras
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

private val HUNDRED = BigDecimal(100)

/**
 * Cuánto poner en cada grupo para acercarse al objetivo sin vender: primero se rellena lo que falta y lo que sobra se
 * reparte según los pesos. Va a la par de `repartirAportacion` en `calculos.js`, la versión de escritorio.
 */
internal fun distributeContribution(rows: List<PortfolioAllocationRow>, amountMinor: Long): List<Long> {
    if (amountMinor <= 0L) return rows.map { 0L }
    val amount = amountMinor.toBigDecimal()
    val total = rows.sumOf { it.valueMinor }.toBigDecimal() + amount
    val weights = rows.map { it.targetPercent ?: BigDecimal.ZERO }
    val gaps = rows.zip(weights) { row, weight ->
        (weight.divide(HUNDRED) * total - row.valueMinor.toBigDecimal()).max(BigDecimal.ZERO)
    }
    val gap = gaps.fold(BigDecimal.ZERO, BigDecimal::add)
    val weightTotal = weights.fold(BigDecimal.ZERO, BigDecimal::add)
    val shares = when {
        gap > amount -> gaps.map { (amount * it).divide(gap, MathContext.DECIMAL64) }
        weightTotal.signum() <= 0 -> gaps
        else -> gaps.zip(weights) { share, weight -> share + ((amount - gap) * weight).divide(weightTotal, MathContext.DECIMAL64) }
    }.map { it.setScale(0, RoundingMode.HALF_EVEN).toLong() }
    // El céntimo del redondeo va al grupo que más recibe: la suma es siempre lo que se aporta.
    val largest = shares.indices.maxByOrNull { shares[it] }?.takeIf { shares[it] > 0L } ?: return shares
    val rest = amountMinor - shares.sum()
    return shares.mapIndexed { index, share -> if (index == largest) share + rest else share }
}

/** El porcentaje que tendría [row] después de sumarle [shareMinor] de una aportación de [amountMinor]. */
internal fun percentAfter(rows: List<PortfolioAllocationRow>, row: PortfolioAllocationRow, shareMinor: Long, amountMinor: Long): BigDecimal {
    val total = rows.sumOf { it.valueMinor } + amountMinor
    if (total == 0L) return BigDecimal.ZERO
    return (row.valueMinor + shareMinor).toBigDecimal().multiply(HUNDRED).divide(total.toBigDecimal(), MathContext.DECIMAL64)
}

/** El ritmo mensual redondeado a 50 €, o 500 € si no hay ritmo. */
internal fun defaultContribution(monthlyPaceMinor: Long?): Long {
    val step = BigDecimal(50_00)
    val rounded = (monthlyPaceMinor ?: 0L).toBigDecimal().divide(step, 0, RoundingMode.HALF_UP).multiply(step).toLong()
    return if (rounded > 0L) rounded else 500_00L
}

@Composable
internal fun AllocationCard(
    allocation: PortfolioAllocation, monthlyPaceMinor: Long?, hidden: Boolean, onEdit: (() -> Unit)? = null,
) {
    val rows = allocation.rows
    val worst = rows.maxBy { (it.deviationPoints ?: BigDecimal.ZERO).abs() }
    val margin = allocation.watchThreshold ?: BigDecimal.ZERO
    SectionCard(title = stringResource(R.string.alloc_title)) {
        Text(
            if (worst.status == PortfolioAllocationStatus.OK) stringResource(R.string.alloc_fine)
            else stringResource(
                if (worst.isOver) R.string.alloc_worst_over else R.string.alloc_worst_under, worst.name, pointsText(worst.deviationPoints),
            ),
        )
        val scale = remember(rows, margin) { barScale(rows, margin) }
        WealthRows {
            rows.forEachIndexed { index, row ->
                if (index > 0) RowDivider()
                AllocationRow(row, margin, scale, showProducts = allocation.groupBy == PortfolioAllocationGrouping.CLASS)
            }
        }
        WealthNote(stringResource(R.string.alloc_margin, pointsText(margin)))
        if (!hidden) NextContribution(rows, worst, monthlyPaceMinor)
        if (allocation.excludedNames.isNotEmpty()) {
            WealthNote(stringResource(R.string.alloc_excluded, allocation.excludedNames.joinToString(" · ")))
        }
        WealthNote(stringResource(R.string.alloc_caveat))
        onEdit?.let { TextButton(it) { Text(stringResource(R.string.goal_alloc_edit)) } }
    }
}

/** Quien usa solo la app y aún no tiene objetivo lo define aquí. */
@Composable
internal fun NoAllocationCard(onSet: () -> Unit) {
    SectionCard(title = stringResource(R.string.alloc_title)) {
        WealthNote(stringResource(R.string.goal_alloc_intro))
        TextButton(onSet) { Text(stringResource(R.string.goal_alloc_set)) }
    }
}

@Composable
private fun AllocationRow(row: PortfolioAllocationRow, margin: BigDecimal, scale: Float, showProducts: Boolean) {
    val color = when (row.status) {
        PortfolioAllocationStatus.OK -> MoneyColors.positive
        PortfolioAllocationStatus.WATCH -> MoneyColors.warning
        PortfolioAllocationStatus.REBALANCE -> MoneyColors.negative
    }
    val status = stringResource(when (row.status) {
        PortfolioAllocationStatus.OK -> R.string.alloc_ok
        PortfolioAllocationStatus.WATCH -> R.string.alloc_watch
        PortfolioAllocationStatus.REBALANCE -> R.string.alloc_rebalance
    })
    val shown = row.productNames.take(SHOWN_PRODUCTS).joinToString(" · ")
    val hiddenProducts = row.productNames.size - SHOWN_PRODUCTS
    Column(Modifier.padding(bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        WealthRow(
            row.name, percentText(row.currentPercent),
            note = when {
                !showProducts || shown.isEmpty() -> null
                hiddenProducts > 0 -> pluralStringResource(R.plurals.alloc_more_products, hiddenProducts, shown, hiddenProducts)
                else -> shown
            },
            valueNote = stringResource(R.string.alloc_target, percentText(row.targetPercent)),
        )
        AllocationBar(row, margin, scale, color)
        Text(
            if (row.status == PortfolioAllocationStatus.OK) status
            else stringResource(
                if (row.isOver) R.string.alloc_status_over else R.string.alloc_status_under, status, pointsText(row.deviationPoints),
            ),
            style = MaterialTheme.typography.bodyMedium, color = color,
        )
    }
}

/** Todas las barras comparten escala: así se comparan entre sí. */
@Composable
private fun AllocationBar(row: PortfolioAllocationRow, margin: BigDecimal, scale: Float, color: Color) {
    val track = MaterialTheme.extras.track
    val band = MaterialTheme.colorScheme.outline
    val mark = MaterialTheme.colorScheme.onSurface
    val current = row.currentPercent.toFraction(scale)
    val target = row.targetPercent.toFraction(scale)
    val low = ((row.targetPercent ?: BigDecimal.ZERO) - margin).toFraction(scale)
    val high = ((row.targetPercent ?: BigDecimal.ZERO) + margin).toFraction(scale)
    Canvas(Modifier.fillMaxWidth().height(16.dp)) {
        val thickness = 8.dp.toPx()
        val top = (size.height - thickness) / 2f
        val radius = CornerRadius(thickness / 2f)
        drawRoundRect(track, Offset(0f, top), Size(size.width, thickness), radius)
        drawRect(band, Offset(size.width * low, top), Size(size.width * (high - low), thickness))
        drawRoundRect(color, Offset(0f, top), Size(size.width * current, thickness), radius)
        val x = (size.width * target).coerceIn(1.dp.toPx(), size.width - 1.dp.toPx())
        drawLine(mark, Offset(x, 1.dp.toPx()), Offset(x, size.height - 1.dp.toPx()), 2.dp.toPx(), StrokeCap.Round)
    }
}

@Composable
private fun NextContribution(rows: List<PortfolioAllocationRow>, worst: PortfolioAllocationRow, monthlyPaceMinor: Long?) {
    var text by rememberSaveable { mutableStateOf(MoneyMath.toInput(defaultContribution(monthlyPaceMinor), Currencies.EUR)) }
    val amount = remember(text) {
        runCatching { MoneyMath.parse(text)?.let { MoneyMath.toMinor(it, Currencies.EUR) } }.getOrNull()?.takeIf { it >= 0L }
    }
    val shares = remember(rows, amount) { distributeContribution(rows, amount ?: 0L) }
    val purchases = rows.zip(shares).filter { it.second >= 100L }.sortedByDescending { it.second }
    Text(stringResource(R.string.alloc_next), style = MaterialTheme.typography.titleMedium)
    WealthNote(stringResource(R.string.alloc_next_note))
    AmountField(
        stringResource(R.string.alloc_amount), text, { text = it }, suffix = Currencies.EUR,
        isError = amount == null && text.isNotBlank(),
    )
    val main = purchases.firstOrNull { it.first == worst } ?: purchases.firstOrNull()
    if (main == null || amount == null) {
        WealthNote(stringResource(R.string.alloc_write_amount))
        return
    }
    WealthRows {
        purchases.forEachIndexed { index, (row, share) ->
            if (index > 0) RowDivider()
            WealthRow(row.name, MoneyMath.format(share, Currencies.EUR))
        }
    }
    WealthNote(stringResource(
        R.string.alloc_effect, main.first.name, percentText(main.first.currentPercent),
        percentText(percentAfter(rows, main.first, main.second, amount)),
    ))
}

private const val SHOWN_PRODUCTS = 3

private val PortfolioAllocationRow.isOver: Boolean get() = (deviationPoints ?: BigDecimal.ZERO).signum() > 0

/** El mayor porcentaje que tiene que caber en las barras, redondeado a la decena. */
internal fun barScale(rows: List<PortfolioAllocationRow>, margin: BigDecimal): Float {
    val highest = rows.maxOfOrNull { (it.currentPercent ?: BigDecimal.ZERO).max((it.targetPercent ?: BigDecimal.ZERO) + margin) } ?: HUNDRED
    val tens = highest.divide(BigDecimal.TEN, 0, RoundingMode.CEILING).multiply(BigDecimal.TEN)
    return tens.max(BigDecimal.TEN).min(HUNDRED).toFloat()
}

private fun BigDecimal?.toFraction(scale: Float): Float = ((this?.toFloat() ?: 0f) / scale).coerceIn(0f, 1f)

private fun percentText(value: BigDecimal?): String = formatDecimal(value ?: BigDecimal.ZERO, 1) + " %"

@Composable
private fun pointsText(value: BigDecimal?): String {
    val text = formatDecimal((value ?: BigDecimal.ZERO).abs(), 1)
    return stringResource(if (text == "1") R.string.alloc_point else R.string.alloc_points, text)
}
