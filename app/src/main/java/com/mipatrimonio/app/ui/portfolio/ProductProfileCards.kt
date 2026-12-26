package com.mipatrimonio.app.ui.portfolio

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mipatrimonio.app.R
import com.mipatrimonio.app.data.sync.ExposureFraction
import com.mipatrimonio.app.data.sync.PortfolioCurvePoint
import com.mipatrimonio.app.data.sync.PortfolioProduct
import com.mipatrimonio.app.data.sync.PortfolioProfile
import com.mipatrimonio.app.data.sync.PriceWindow
import com.mipatrimonio.app.domain.model.Currencies
import com.mipatrimonio.app.domain.model.MoneyMath
import com.mipatrimonio.app.ui.common.charts.ChartPoint
import com.mipatrimonio.app.ui.common.charts.ChartSeries
import com.mipatrimonio.app.ui.common.charts.LineChart
import com.mipatrimonio.app.ui.common.compactAmount
import com.mipatrimonio.app.ui.common.dayLabel
import com.mipatrimonio.app.ui.common.formatDate
import com.mipatrimonio.app.ui.common.formatDecimal
import com.mipatrimonio.app.ui.components.Disclosure
import com.mipatrimonio.app.ui.components.ProgressBar
import com.mipatrimonio.app.ui.components.SectionCard
import com.mipatrimonio.app.ui.components.SegmentedControl
import com.mipatrimonio.app.ui.components.WealthNote
import com.mipatrimonio.app.ui.components.signedMoney
import java.math.BigDecimal
import java.math.RoundingMode

/** Los precios se dibujan con cuatro decimales: los hay de menos de un céntimo. */
private const val PRICE_DECIMALS = 4
private const val SHOWN_EXPOSURE = 5
private val CURVE_PERIODS = listOf(
    PortfolioPeriod.TRES_MESES, PortfolioPeriod.SEIS_MESES, PortfolioPeriod.ANIO_ACTUAL, PortfolioPeriod.ANIO, PortfolioPeriod.TODO,
)

internal fun curveSince(curve: List<PortfolioCurvePoint>, period: PortfolioPeriod): List<PortfolioCurvePoint> {
    val last = curve.lastOrNull()?.date ?: return emptyList()
    val start = period.start(last)
    return curve.filter { it.date >= start }
}

/** Con dos decimales a partir de un euro; por debajo, los que hagan falta. */
internal fun priceText(price: BigDecimal): String =
    if (price.abs() >= BigDecimal.ONE) MoneyMath.formatNumber(price, 2, 2, RoundingMode.HALF_UP) + " €"
    else MoneyMath.formatNumber(price, 2, PRICE_DECIMALS, RoundingMode.HALF_UP) + " €"

@Composable
internal fun ProfileCurveCard(product: PortfolioProduct, profile: PortfolioProfile, hideAmounts: Boolean) {
    val hidden = if (hideAmounts) stringResource(R.string.common_hidden_amount) else null
    val hasPrice = profile.curve.any { it.price != null }
    val hasPosition = profile.curve.any { it.valueMinor != null }
    var priceAsked by rememberSaveable(product.id) { mutableStateOf(false) }
    var period by rememberSaveable(product.id) { mutableStateOf(PortfolioPeriod.TODO) }
    val showPrice = hasPrice && (priceAsked || !hasPosition)
    SectionCard(title = stringResource(R.string.prod_evolution)) {
        if (profile.curve.size < 2) {
            WealthNote(stringResource(R.string.prod_curve_empty))
        } else {
            if (hasPrice && hasPosition) SegmentedControl(
                options = listOf(stringResource(R.string.prod_position), stringResource(R.string.prod_price)),
                selectedIndex = if (showPrice) 1 else 0,
                onSelected = { priceAsked = it == 1 },
            )
            val shown = remember(profile, period) { curveSince(profile.curve, period) }
            if (showPrice) PriceChart(shown, profile.averagePrice, hidden) else PositionChart(shown, hidden)
            SegmentedControl(
                options = CURVE_PERIODS.map { stringResource(it.label) },
                selectedIndex = CURVE_PERIODS.indexOf(period),
                onSelected = { period = CURVE_PERIODS[it] },
            )
            val dashed = when {
                !showPrice -> R.string.prod_contributed_line.takeIf { hasContributed(shown) }
                else -> R.string.prod_average_line.takeIf { profile.averagePrice != null }
            }
            WealthNote(listOfNotNull(
                dashed?.let { stringResource(it) },
                stringResource(R.string.prod_curve_note, formatDate(profile.curve.last().date)),
            ).joinToString(" "))
        }
        if (profile.windows.isNotEmpty()) {
            Text(stringResource(R.string.prod_windows), Modifier.padding(top = 4.dp), style = MaterialTheme.typography.labelLarge)
            Column {
                profile.windows.forEach { (window, rate) ->
                    Statistic(stringResource(window.label), signedPercent(rate), rateColor(rate))
                }
            }
        }
    }
}

/** Sin saber lo aportado, una línea a cero diría que no costó nada. */
private fun hasContributed(curve: List<PortfolioCurvePoint>): Boolean {
    val contributed = curve.filter { it.valueMinor != null }.map { it.contributedMinor }
    return contributed.all { it != null } && contributed.any { it != 0L }
}

@Composable
private fun PositionChart(curve: List<PortfolioCurvePoint>, hidden: String?) {
    val points = curve.filter { it.valueMinor != null }
    val contributed = points.map { it.contributedMinor }
    LineChart(
        points = points.map { ChartPoint(dayLabel(it.date), it.valueMinor ?: 0L) },
        formatValue = { hidden ?: MoneyMath.format(it, Currencies.EUR) },
        description = stringResource(R.string.prod_curve_position),
        emptyText = stringResource(R.string.ini_no_data_period),
        formatAxis = { hidden ?: compactAmount(it, Currencies.EUR) },
        overlay = if (hasContributed(points)) {
            ChartSeries(stringResource(R.string.prod_contributed), contributed.filterNotNull(), MaterialTheme.colorScheme.onSurfaceVariant)
        } else null,
        primaryLabel = stringResource(R.string.prod_position),
    )
}

@Composable
private fun PriceChart(curve: List<PortfolioCurvePoint>, average: BigDecimal?, hidden: String?) {
    fun scaled(price: BigDecimal) = price.movePointRight(PRICE_DECIMALS).setScale(0, RoundingMode.HALF_UP).toLong()
    fun text(scaled: Long) = hidden ?: priceText(BigDecimal.valueOf(scaled, PRICE_DECIMALS))
    val points = curve.mapNotNull { point -> point.price?.let { ChartPoint(dayLabel(point.date), scaled(it)) } }
    LineChart(
        points = points,
        formatValue = ::text,
        description = stringResource(R.string.prod_curve_price),
        emptyText = stringResource(R.string.ini_no_data_period),
        formatAxis = { hidden ?: formatDecimal(BigDecimal.valueOf(it, PRICE_DECIMALS), PRICE_DECIMALS) },
        overlay = average?.let { price ->
            ChartSeries(stringResource(R.string.prod_average), List(points.size) { scaled(price) }, MaterialTheme.colorScheme.onSurfaceVariant)
        },
        primaryLabel = stringResource(R.string.prod_price),
    )
}

/** Lo publicado, salvo cuando solo dice que no se sabe. */
private fun known(parts: List<ExposureFraction>?): List<ExposureFraction> =
    parts.orEmpty().takeIf { all -> all.any { it.name != UNCLASSIFIED_EXPOSURE } }.orEmpty()

internal fun hasInside(product: PortfolioProduct, profile: PortfolioProfile): Boolean = !profile.inside?.top.isNullOrEmpty() ||
    known(product.exposure?.countries).isNotEmpty() || known(product.exposure?.sectors).isNotEmpty()

@Composable
internal fun ProfileInsideCard(product: PortfolioProduct, profile: PortfolioProfile) {
    SectionCard(title = stringResource(R.string.prod_inside)) {
        val source = listOfNotNull(
            profile.inside?.date?.let { stringResource(R.string.prod_inside_date, formatDate(it)) },
            profile.inside?.companies?.let { pluralStringResource(R.plurals.prod_inside_companies, it, formatDecimal(it.toBigDecimal(), 0)) },
            profile.inside?.source,
        )
        if (source.isNotEmpty()) WealthNote(source.joinToString(" · "))
        ExposureBars(R.string.prod_countries, known(product.exposure?.countries))
        ExposureBars(R.string.prod_sectors, known(product.exposure?.sectors))
        val top = profile.inside?.top.orEmpty()
        if (top.isNotEmpty()) Disclosure(stringResource(R.string.prod_top)) {
            top.forEach { DetailRow(it.name, formatDecimal(it.percent) + " %") }
        }
    }
}

@Composable
private fun ExposureBars(@StringRes title: Int, parts: List<ExposureFraction>) {
    if (parts.isEmpty()) return
    val sorted = remember(parts) { parts.sortedByDescending { it.fraction } }
    // Un solo elemento de más ocupa lo mismo que el botón que lo escondería.
    val shown = if (sorted.size <= SHOWN_EXPOSURE + 1) sorted.size else SHOWN_EXPOSURE
    Text(stringResource(title), Modifier.padding(top = 4.dp), style = MaterialTheme.typography.labelLarge)
    sorted.take(shown).forEach { ExposureBar(it) }
    if (sorted.size > shown) Disclosure(stringResource(R.string.prod_more, sorted.size - shown)) {
        sorted.drop(shown).forEach { ExposureBar(it) }
    }
}

@Composable
private fun ExposureBar(part: ExposureFraction) {
    Column(Modifier.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            // Lo publicado como «Otros» es lo que la fuente no detalla, igual que en Composición.
            val name = if (part.name == OTHER_EXPOSURE) UNDETAILED_EXPOSURE else part.name
            Text(exposureLabel(name), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Text(plainPercent(part.fraction), style = MaterialTheme.typography.bodyMedium, softWrap = false)
        }
        ProgressBar(part.fraction.toFloat())
    }
}

/** Lo que se gana con lo que se tiene más lo ya cobrado, y su % sobre todo lo invertido; null si no se ha cobrado nada. */
internal fun totalGain(product: PortfolioProduct, profile: PortfolioProfile): Pair<Long, BigDecimal?>? {
    if (profile.realizedMinor == 0L) return null
    // Sin saber lo que costó ni haber vendido nada, lo cobrado no es la ganancia.
    if (product.hasUnknownContributed && profile.soldCostMinor == 0L) return null
    val gain = (if (product.hasUnknownContributed) 0L else product.gainMinor) + profile.realizedMinor
    val invested = product.contributedMinor + profile.soldCostMinor
    val rate = if (invested <= 0L) null else BigDecimal(gain).divide(BigDecimal(invested), 6, RoundingMode.HALF_EVEN)
    return gain to rate
}

@Composable
internal fun ProfileFactsCard(product: PortfolioProduct, profile: PortfolioProfile, hideAmounts: Boolean) {
    val hidden = if (hideAmounts) stringResource(R.string.common_hidden_amount) else null
    fun signed(minor: Long) = hidden ?: signedMoney(minor, Currencies.EUR)
    SectionCard(title = stringResource(R.string.prod_facts)) {
        listOfNotNull(profile.role, profile.indexDetail).forEach { WealthNote(it) }
        DetailRow(stringResource(R.string.prod_type), product.type)
        profile.since?.let { DetailRow(stringResource(R.string.prod_since), formatDate(it)) }
        profile.averagePrice?.let { DetailRow(stringResource(R.string.prod_average_price), hidden ?: priceText(it)) }
        totalGain(product, profile)?.let { (gain, rate) ->
            DetailRow(stringResource(R.string.prod_total_gain), listOfNotNull(signed(gain), rate?.let(::signedPercent)).joinToString("\n"))
        }
        profile.rent?.let {
            val recent = it.last12MonthsMinor != 0L || it.last12MonthsCostMinor != 0L
            DetailRow(
                stringResource(if (recent) R.string.prod_rent else R.string.prod_rent_all),
                signed(if (recent) it.last12MonthsMinor - it.last12MonthsCostMinor else it.totalMinor - it.totalCostMinor),
            )
        }
        profile.ter?.let { DetailRow(stringResource(R.string.prod_ter), plainPercent(it)) }
        DetailRow(stringResource(R.string.prod_weight), plainPercent(product.weight, 1))
        profile.facts.forEach { (label, value) -> DetailRow(label, value) }
    }
}

private val PriceWindow.label: Int
    @StringRes get() = when (this) {
        PriceWindow.MONTH -> R.string.prod_window_1m
        PriceWindow.THREE_MONTHS -> R.string.prod_window_3m
        PriceWindow.SIX_MONTHS -> R.string.prod_window_6m
        PriceWindow.YEAR_TO_DATE -> R.string.prod_window_ytd
        PriceWindow.YEAR -> R.string.prod_window_1y
    }
