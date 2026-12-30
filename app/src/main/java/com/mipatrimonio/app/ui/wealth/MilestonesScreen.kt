package com.mipatrimonio.app.ui.wealth

import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mipatrimonio.app.data.sync.WealthTarget
import com.mipatrimonio.app.ui.components.ProgressBar
import com.mipatrimonio.app.ui.portfolio.WealthTargetViewModel
import com.mipatrimonio.app.ui.portfolio.targetProgress
import com.mipatrimonio.app.R
import com.mipatrimonio.app.data.sync.PortfolioMilestone
import com.mipatrimonio.app.data.sync.PortfolioProjection
import com.mipatrimonio.app.data.sync.PortfolioSummary
import com.mipatrimonio.app.ui.common.appViewModel
import com.mipatrimonio.app.ui.common.compactAmount
import com.mipatrimonio.app.ui.common.formatDate
import com.mipatrimonio.app.ui.common.formatDecimal
import com.mipatrimonio.app.ui.common.charts.ChartPoint
import com.mipatrimonio.app.ui.common.charts.ChartSeries
import com.mipatrimonio.app.ui.common.charts.LineChart
import com.mipatrimonio.app.ui.components.SectionCard
import com.mipatrimonio.app.ui.components.MissingWealthBlock
import com.mipatrimonio.app.ui.components.WealthAmounts
import com.mipatrimonio.app.ui.components.WealthNote
import com.mipatrimonio.app.ui.components.WealthPage
import com.mipatrimonio.app.ui.components.WealthRow
import com.mipatrimonio.app.ui.components.WealthRows
import com.mipatrimonio.app.ui.components.WealthViewModel
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

private val projectionMonthFormat = DateTimeFormatter.ofPattern("MM/yy")

@Composable
internal fun MilestonesScreen(
    onConnect: () -> Unit,
    onEditMilestones: () -> Unit,
    onEditTarget: () -> Unit,
    targetViewModel: WealthTargetViewModel = appViewModel { c -> WealthTargetViewModel(c.settings, c.sync.portfolioEditor.goals) },
    viewModel: WealthViewModel = appViewModel { c -> WealthViewModel(c.sync, c.settings, c.prices) },
) {
    val target by targetViewModel.target.collectAsStateWithLifecycle()
    WealthPage(R.string.wealth_milestones_projection, viewModel, onConnect) { summary, amounts ->
        MilestonesContent(summary, amounts, onEditMilestones, target, onEditTarget)
    }
}

@Composable
internal fun MilestonesContent(
    summary: PortfolioSummary, amounts: WealthAmounts, onEditMilestones: () -> Unit = {},
    target: WealthTarget? = null, onEditTarget: () -> Unit = {},
) {
    val detail = summary.detail
    val goal = detail?.netWorthMinor?.let { targetProgress(target, it, detail.milestones.orEmpty()) }
    if (goal != null) {
        SectionCard {
            WealthNote(goal.label?.takeIf { it.isNotBlank() } ?: stringResource(
                if (goal.label == null) R.string.wealth_milestone_next else R.string.wealth_target_title,
            ))
            if (!amounts.hidden) {
                Text(stringResource(R.string.wealth_target_progress,
                    formatDecimal(goal.fraction.movePointRight(2), 1), amounts.money(goal.amountMinor)))
                ProgressBar(goal.fraction.toFloat())
                goal.remainingMinor?.let { WealthNote(stringResource(R.string.wealth_milestone_remaining, amounts.money(it))) }
            } else Text(amounts.money(goal.amountMinor))
            EditTargetButton(amounts, onEditTarget)
        }
    } else EditTargetButton(amounts, onEditTarget)
    if (detail == null || (detail.milestones.isNullOrEmpty() && detail.projection == null)) {
        MissingWealthBlock(amounts)
        EditMilestonesButton(amounts, onEditMilestones)
        return
    }
    val milestones = detail.milestones
    if (milestones.isNullOrEmpty()) {
        SectionCard(title = stringResource(R.string.wealth_milestones)) {
            WealthNote(stringResource(amounts.missingText))
            EditMilestonesButton(amounts, onEditMilestones)
        }
    } else {
        MilestonesCard(milestones, detail.netWorthMinor, amounts, onEditMilestones)
    }
    val projection = detail.projection
    if (projection == null) {
        SectionCard(title = stringResource(R.string.wealth_projection)) {
            WealthNote(stringResource(amounts.missingText))
        }
    } else {
        ProjectionCard(projection, detail.date, amounts)
    }
}

@Composable
private fun EditTargetButton(amounts: WealthAmounts, onEdit: () -> Unit) {
    if (amounts.canEditPortfolio) TextButton(onEdit, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(stringResource(R.string.wealth_target_edit))
    }
}

@Composable
private fun MilestonesCard(
    milestones: List<PortfolioMilestone>, netWorthMinor: Long?, amounts: WealthAmounts, onEditMilestones: () -> Unit,
) {
    val next = milestones.indexOfFirst { it.date == null }
    SectionCard(title = stringResource(R.string.wealth_milestones)) {
        WealthRows {
            milestones.forEachIndexed { index, milestone ->
                if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                val date = milestone.date
                val note = when {
                    date != null -> stringResource(R.string.wealth_milestone_achieved, formatDate(date))
                    netWorthMinor != null -> stringResource(
                        R.string.wealth_milestone_remaining, amounts.money(Math.subtractExact(milestone.amountMinor, netWorthMinor)),
                    )
                    else -> stringResource(R.string.wealth_milestone_pending)
                }
                WealthRow(
                    note, amounts.money(milestone.amountMinor),
                    note = if (index == next) stringResource(R.string.wealth_milestone_next) else null,
                    valueColor = if (index == next) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                )
            }
        }
        EditMilestonesButton(amounts, onEditMilestones)
    }
}

@Composable
private fun EditMilestonesButton(amounts: WealthAmounts, onEdit: () -> Unit) {
    if (amounts.canEditPortfolio) TextButton(onEdit) { Text(stringResource(R.string.goal_milestones_edit)) }
}

@Composable
private fun ProjectionCard(projection: PortfolioProjection, date: LocalDate?, amounts: WealthAmounts) {
    var years by rememberSaveable { mutableIntStateOf(15) }
    var rateSteps by rememberSaveable { mutableIntStateOf(14) }
    var monthlySelection by rememberSaveable { mutableIntStateOf(-1) }
    val monthlySteps = if (monthlySelection < 0) initialMonthlySteps(projection.monthlyPaceMinor) else monthlySelection
    val monthlyMinor = monthlySteps * MONTHLY_STEP_MINOR
    val ratePercent = rateSteps.toBigDecimal().divide(2.toBigDecimal())
    val points = remember(projection, years, ratePercent, monthlyMinor) {
        projectWealth(projection, years, ratePercent.movePointLeft(2), monthlyMinor)
    }
    val duration = pluralStringResource(R.plurals.wealth_projection_duration, years, years)
    val end = points.last()
    SectionCard(title = stringResource(R.string.wealth_projection)) {
        ProjectionSlider(R.string.wealth_projection_years, duration, years, 1..40) { years = it }
        ProjectionSlider(
            R.string.wealth_projection_rate,
            stringResource(R.string.wealth_percent, formatDecimal(ratePercent, 1)),
            rateSteps,
            0..30,
        ) { rateSteps = it }
        if (amounts.hidden) {
            WealthRow(stringResource(R.string.wealth_projection_monthly), amounts.money(monthlyMinor))
            WealthNote(stringResource(R.string.wealth_amounts_hidden_chart))
        } else {
            ProjectionSlider(
                R.string.wealth_projection_monthly, amounts.money(monthlyMinor), monthlySteps, 0..MAX_MONTHLY_STEPS,
            ) { monthlySelection = it }
            ProjectionGraph(points, date, amounts)
        }
        Text(stringResource(
            R.string.wealth_projection_summary,
            amounts.money(projection.valueMinor), duration, amounts.money(end.valueMinor),
            amounts.money(end.contributedMinor), amounts.money(end.marketMinor),
        ))
        WealthNote(stringResource(R.string.wealth_projection_caveat))
    }
}

@Composable
private fun ProjectionSlider(
    @StringRes label: Int,
    valueLabel: String,
    value: Int,
    range: IntRange,
    onValueChange: (Int) -> Unit,
) {
    val title = stringResource(label)
    Column {
        WealthRow(title, valueLabel)
        Slider(
            value = value.toFloat(),
            onValueChange = { onValueChange(it.roundToInt()) },
            valueRange = range.first.toFloat()..range.last.toFloat(),
            steps = range.last - range.first - 1,
            // Con hasta 60 pasos, las marcas solo ensucian la barra.
            colors = SliderDefaults.colors(activeTickColor = Color.Transparent, inactiveTickColor = Color.Transparent),
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics {
                contentDescription = title
                stateDescription = valueLabel
            },
        )
    }
}

@Composable
private fun ProjectionGraph(points: List<ProjectionPoint>, date: LocalDate?, amounts: WealthAmounts) {
    val value = stringResource(R.string.wealth_projection_value)
    val contributed = stringResource(R.string.wealth_projection_contributed)
    val colors = MaterialTheme.colorScheme
    val firstMonth = date?.let { YearMonth.from(it) }
    val labelTemplate = stringResource(R.string.wealth_projection_relative_date)
    val chartPoints = remember(points, firstMonth, labelTemplate) {
        points.mapIndexed { index, point ->
            val label = firstMonth?.plusMonths(index.toLong())?.format(projectionMonthFormat)
                ?: String.format(labelTemplate, index)
            ChartPoint(label, point.valueMinor)
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        ChartLegend(value, colors.primary)
        ChartLegend(contributed, colors.tertiary, dashed = true)
    }
    LineChart(
        points = chartPoints,
        formatValue = { amounts.money(it) },
        description = stringResource(R.string.wealth_projection_chart),
        emptyText = stringResource(amounts.missingText),
        formatAxis = { compactAmount(it, WEALTH_CURRENCY) },
        overlay = ChartSeries(contributed, points.map(ProjectionPoint::contributedMinor), colors.tertiary),
        primaryLabel = value,
    )
}

@Composable
internal fun ChartLegend(label: String, color: Color, dashed: Boolean = false) {
    Row(
        Modifier.padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Canvas(Modifier.size(width = 20.dp, height = 8.dp)) {
            drawLine(
                color, Offset(0f, center.y), Offset(size.width, center.y),
                strokeWidth = 2.dp.toPx(),
                pathEffect = if (dashed) PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 3.dp.toPx())) else null,
            )
        }
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}
