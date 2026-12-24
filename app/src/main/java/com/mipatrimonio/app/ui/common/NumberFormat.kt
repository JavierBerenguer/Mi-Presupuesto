package com.mipatrimonio.app.ui.common

import com.mipatrimonio.app.domain.model.MoneyMath
import java.math.BigDecimal
import java.math.RoundingMode

private val THOUSAND = BigDecimal(1_000)
private val MILLION = BigDecimal(1_000_000)

/** Número sin ceros sobrantes: `16.42`. */
fun formatDecimal(value: BigDecimal, maxDecimals: Int = 2): String =
    MoneyMath.formatNumber(value, 0, maxDecimals, RoundingMode.HALF_UP)

/** Importe abreviado para los ejes de los gráficos: `45 mil`, `1.2 M`. */
fun compactAmount(minor: Long, currency: String): String {
    val amount = MoneyMath.toDecimal(minor, currency)
    val magnitude = amount.abs()
    return when {
        magnitude >= MILLION -> formatDecimal(amount.divide(MILLION)) + " M"
        magnitude >= THOUSAND -> formatDecimal(amount.divide(THOUSAND)) + " mil"
        else -> formatDecimal(amount)
    }
}
