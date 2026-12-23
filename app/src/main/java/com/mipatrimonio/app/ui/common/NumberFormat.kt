package com.mipatrimonio.app.ui.common

import com.mipatrimonio.app.domain.model.MoneyMath
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.NumberFormat
import java.util.Locale

private val ES = Locale.forLanguageTag("es-ES")
private val THOUSAND = BigDecimal(1_000)
private val MILLION = BigDecimal(1_000_000)

/** Número con coma decimal y sin ceros sobrantes: `16,42`. */
fun formatDecimal(value: BigDecimal, maxDecimals: Int = 2): String =
    NumberFormat.getNumberInstance(ES).apply {
        minimumFractionDigits = 0
        maximumFractionDigits = maxDecimals
        roundingMode = RoundingMode.HALF_UP
    }.format(value)

/** Importe abreviado para los ejes de los gráficos: `45 mil`, `1,2 M`. */
fun compactAmount(minor: Long, currency: String): String {
    val amount = MoneyMath.toDecimal(minor, currency)
    val magnitude = amount.abs()
    return when {
        magnitude >= MILLION -> formatDecimal(amount.divide(MILLION)) + " M"
        magnitude >= THOUSAND -> formatDecimal(amount.divide(THOUSAND)) + " mil"
        else -> formatDecimal(amount)
    }
}
