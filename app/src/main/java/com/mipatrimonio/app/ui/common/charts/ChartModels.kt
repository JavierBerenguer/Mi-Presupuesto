package com.mipatrimonio.app.ui.common.charts

import androidx.compose.ui.graphics.Color

data class ChartPoint(val label: String, val value: Long)

data class ChartSeries(val name: String, val values: List<Long>, val color: Color)

data class BarGroup(val label: String, val incomeMinor: Long, val expenseMinor: Long)

data class DonutSlice(val label: String, val valueMinor: Long, val color: Color, val iconKey: String? = null)
