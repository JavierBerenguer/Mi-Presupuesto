package com.mipatrimonio.app.data.sync

import com.mipatrimonio.app.data.db.SyncMovimientoEntity
import com.mipatrimonio.app.data.db.SyncValoracionEntity
import com.mipatrimonio.app.data.prices.DEFAULT_CLASSES
import com.mipatrimonio.app.domain.calc.LocalAsset
import com.mipatrimonio.app.domain.calc.LocalHolding
import com.mipatrimonio.app.domain.calc.LocalValuation
import com.mipatrimonio.app.domain.calc.PositionMovement
import com.mipatrimonio.app.domain.calc.calculateLocalPortfolio
import com.mipatrimonio.app.domain.calc.completeUnits
import com.mipatrimonio.app.domain.model.MoneyMath
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate

private fun Long.euros() = BigDecimal.valueOf(this, 2)
private fun BigDecimal.minor() = MoneyMath.toMinor(this, "EUR")
private fun Long.rate(cost: Long) = if (cost > 0) euros().divide(cost.euros(), 4, RoundingMode.HALF_EVEN) else BigDecimal.ZERO

internal fun localPortfolioSummary(
    market: PortfolioMarket,
    rows: List<SyncMovimientoEntity>,
    valuations: List<SyncValoracionEntity>,
    institutions: Map<String, String?>,
    missingClose: (LocalDate, String) -> String,
    now: Instant = Instant.now(),
): PortfolioSummary {
    val catalog = market.products.filter { it.deletedAt == null && it.perfilId == LOCAL_PROFILE }.associateBy { it.id }
    val prices = market.prices.filter { it.productoId in catalog }.associateBy { it.productoId }
    val closes = market.closes.groupBy { it.productoId }.mapValues { (_, entries) ->
        entries.mapNotNull { row ->
            val day = runCatching { LocalDate.parse(row.fecha) }.getOrNull() ?: return@mapNotNull null
            row.precioEur.toBigDecimalOrNull()?.let { day to it }
        }.toMap()
    }
    val points = valuations.filter { it.perfilId == LOCAL_PROFILE }.groupBy { it.productoId }
    val names = mutableMapOf<String, String>()
    fun broker(name: String?): String {
        val clean = name.orEmpty().trim().replace(Regex("\\s+"), " ")
        return names.getOrPut(clean.lowercase()) { clean }
    }
    val assets = catalog.mapValues { (id, item) ->
        val quoted = !item.fuente.isNullOrBlank() && !item.fuente.equals("manual", true)
        val price = prices[id]?.precioEur?.toBigDecimalOrNull()?.takeIf { it.signum() > 0 }
        LocalAsset(quoted, broker(item.entidad), price, points[id].orEmpty().mapNotNull { point ->
            val value = point.valorMinor ?: return@mapNotNull null
            LocalValuation(LocalDate.parse(point.fecha), value.euros(), point.aportadoMinor?.euros())
        })
    }
    val warnings = mutableSetOf<String>()
    val brokers = mutableMapOf<String, String>()
    val movements = rows.sortedWith(compareBy({ it.fecha }, { it.id })).mapNotNull { row ->
        if (row.deletedAt != null || row.perfilId != LOCAL_PROFILE) return@mapNotNull null
        val item = catalog[row.productoId] ?: return@mapNotNull null
        val op = PositionMovement(
            row.id, item.id, LocalDate.ofEpochDay(row.fecha), row.tipo, row.importeMinor.euros(),
            row.unidades.toBigDecimal(), (row.comisionMinor ?: 0L).euros(), row.destinoId,
            row.unidadesDestino?.toBigDecimal() ?: BigDecimal.ZERO, origen = row.origen,
        )
        brokers[row.id] = broker(institutions[row.cuentaId])
        op.completeUnits(assets.getValue(item.id).market, closes[item.id].orEmpty()) ?: run {
            warnings += missingClose(op.fecha, item.corto?.takeIf { it.isNotBlank() } ?: item.nombre)
            op
        }
    }
    val result = calculateLocalPortfolio(assets, movements, brokers)
    fun summary(holdings: List<LocalHolding>, part: Boolean): PortfolioSummary {
        val total = holdings.sumOf { it.value.minor() }
        val products = holdings.map { row ->
            val item = catalog.getValue(row.id)
            val value = row.value.minor()
            val cost = row.contributed.minor()
            // La web publica valor menos coste en el catálogo, pero omite la ganancia desconocida en cada cartera.
            val gain = if (part && cost <= 0L) 0L else value - cost
            PortfolioProduct(
                row.id, item.nombre, market.productTypes[item.tipo] ?: item.tipo, value, cost, gain, gain.rate(cost),
                null, row.units, row.price?.minor(), PortfolioSummaryParser.weight(value, total), row.price,
            )
        }
        val classes = products.groupBy { row ->
            val item = catalog.getValue(row.id)
            item.clase?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_CLASSES[item.tipo] ?: "Otros"
        }.map { (name, members) ->
            val amount = members.sumOf { it.valueMinor }
            PortfolioClass(name, amount, PortfolioSummaryParser.weight(amount, total))
        }.filter { it.valueMinor != 0L }.sortedByDescending { it.valueMinor }
        val known = products.filter { it.contributedMinor > 0L }
        val cost = known.sumOf { it.contributedMinor }
        val gain = known.sumOf { it.gainMinor }
        val quotes = holdings.filter { it.price != null }.mapNotNull { prices[it.id] }
        return PortfolioSummary(
            now.toString(), "EUR",
            PortfolioTotal(total, cost, gain, gain.rate(cost), null, holdings.sumOf { it.realized.minor() }),
            classes, products, warnings.toList(),
            localPricesAt = quotes.mapNotNull { runCatching { Instant.parse(it.descargadoAt) }.getOrNull() }.maxOrNull(),
            localMarketDates = quotes.associate { it.productoId to LocalDate.parse(it.fecha) },
        )
    }
    val portfolios = result.brokers.map { (name, rows) ->
        Portfolio(name.ifBlank { "Sin cartera" }, summary(rows, true))
    }.sortedByDescending { it.summary.total.valueMinor }
    return summary(result.holdings, false).copy(portfolios = portfolios)
}
