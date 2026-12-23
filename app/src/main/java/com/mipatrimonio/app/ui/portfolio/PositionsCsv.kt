package com.mipatrimonio.app.ui.portfolio

import com.mipatrimonio.app.data.sync.PortfolioProduct
import com.mipatrimonio.app.data.sync.PortfolioSummary
import java.math.BigDecimal
import java.math.RoundingMode

/** Mayor valor primero: el orden de Composición, de Posiciones y del archivo exportado. */
internal fun PortfolioSummary.productsByValue() = products.sortedByDescending(PortfolioProduct::valueMinor)

/** Posiciones de la cartera [portfolio] (o de todas) para abrir en una hoja de cálculo, como las exporta el escritorio. */
internal fun positionsCsv(whole: PortfolioSummary, portfolio: String?): String {
    val chosen = whole.portfolios.firstOrNull { it.name == portfolio }
    val shown = chosen?.summary ?: whole
    val currency = " (${whole.currency})"
    val header = listOf(
        "Producto", "Tipo", "Cartera", "Unidades", "Inversión$currency", "Precio medio$currency", "Valor de mercado$currency",
        "Último precio$currency", "Resultado$currency", "Resultado %", "% cartera",
    )
    val rows = shown.productsByValue().map { product ->
        val contributed = product.contributedMinor.takeUnless { product.hasUnknownContributed }
        listOf(
            product.name, product.type,
            chosen?.name ?: whole.portfolioNames(product.id),
            product.units.setScale(8, RoundingMode.HALF_UP),
            contributed?.let(::euros),
            contributed?.takeIf { it > 0 && product.units.signum() > 0 }?.let { euros(it).divide(product.units, 6, RoundingMode.HALF_UP) },
            euros(product.valueMinor), product.price?.setScale(6, RoundingMode.HALF_UP),
            contributed?.let { euros(product.gainMinor) }, contributed?.takeIf { it > 0 }?.let { hundredths(product.returnRate) },
            hundredths(product.weight),
        )
    }
    return "\uFEFF" + (listOf(header) + rows).joinToString("\r\n") { row -> row.joinToString(";", transform = ::cell) }
}

private fun PortfolioSummary.portfolioNames(productId: String): String {
    val parts = portfolios.mapNotNull { part -> part.summary.products.firstOrNull { it.id == productId }?.let { part.name to it } }
    // Donde ya se vendió todo no cuenta, salvo que se haya vendido en todas.
    val names = parts.filter { (_, held) -> held.units.signum() > 0 || held.valueMinor > 0L }.ifEmpty { parts }.map { it.first }
    return if (names.size < 2) names.joinToString() else names.dropLast(1).joinToString() + " y " + names.last()
}

private fun euros(minor: Long): BigDecimal = BigDecimal.valueOf(minor, 2)

private fun hundredths(rate: BigDecimal): BigDecimal = rate.movePointRight(2).setScale(2, RoundingMode.HALF_UP)

private fun cell(value: Any?): String = when (value) {
    null -> ""
    is BigDecimal -> (if (value.signum() == 0) BigDecimal.ZERO else value.stripTrailingZeros()).toPlainString().replace('.', ',')
    else -> {
        // Una hoja de cálculo ejecutaría como fórmula un nombre que empiece así.
        val text = value.toString().let { if (it.trimStart().firstOrNull() in FORMULA_STARTS) "'$it" else it }
        "\"" + text.replace("\"", "\"\"") + "\""
    }
}

private val FORMULA_STARTS = setOf('=', '+', '-', '@')
