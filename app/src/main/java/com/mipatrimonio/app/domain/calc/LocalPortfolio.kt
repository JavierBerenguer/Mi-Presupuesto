package com.mipatrimonio.app.domain.calc

import java.math.BigDecimal
import java.math.BigDecimal.ZERO
import java.math.MathContext.DECIMAL128
import java.time.LocalDate

internal data class LocalValuation(val date: LocalDate, val value: BigDecimal, val contributed: BigDecimal?)
internal data class LocalAsset(
    val market: Boolean,
    val broker: String,
    val price: BigDecimal?,
    val valuations: List<LocalValuation>,
)

internal data class LocalHolding(
    val id: String,
    val value: BigDecimal,
    val contributed: BigDecimal,
    val realized: BigDecimal,
    val units: BigDecimal,
    val price: BigDecimal?,
)

internal data class LocalPortfolio(
    val holdings: List<LocalHolding>,
    val brokers: Map<String, List<LocalHolding>>,
)

private val PositionMovement.trade get() = tipo == "compra" || tipo == "venta"
internal val PositionMovement.economic get() = when (tipo) {
    "compra" -> importe - comision
    "venta" -> importe + comision
    "traspaso" -> importe
    else -> ZERO
}

internal fun calculateLocalPortfolio(
    assets: Map<String, LocalAsset>,
    movements: List<PositionMovement>,
    brokers: Map<String, String>,
): LocalPortfolio {
    val positions = calculatePositions(assets.keys, movements)
    val byProduct = movements.sortedWith(movementOrder)
        .flatMap { op -> listOfNotNull(op.producto, op.destino).map { it to op } }
        .groupBy({ it.first }, { it.second })
    val parts = mutableMapOf<String, MutableList<LocalHolding>>()
    val holdings = assets.map { (id, asset) ->
        val changes = byProduct[id].orEmpty()
        val moves = changes.filter { it.trade || it.tipo == "traspaso" || it.tipo == "ajuste" }
        val position = positions.getValue(id)
        val snapshots = asset.valuations.sortedBy { it.date }
        val quoted = asset.market && (asset.price != null || snapshots.isEmpty())
        val empty = LocalHolding(id, ZERO, ZERO, ZERO, ZERO, null)
        val holding = if (quoted) {
            if (moves.isEmpty()) return@map empty
            // Como la web: la última anotada ese día, sea compra o venta.
            val last = movements.lastOrNull { it.producto == id && it.trade && it.unidades > ZERO && it.economic > ZERO }
            val price = asset.price ?: last?.let { it.economic.divide(it.unidades, DECIMAL128) }
            position.quoted(id, price ?: return@map empty)
        } else {
            val bought = moves.any { it.tipo == "compra" }
            if (!bought && snapshots.isEmpty() && moves.none { it.tipo == "traspaso" && it.destino == id }) {
                return@map empty
            }
            val annotated = if (bought) null else snapshots.lastOrNull { it.contributed != null }?.contributed
            val value = when {
                moves.isEmpty() -> snapshots.last().value
                moves.any { it.trade && it.unidades <= ZERO ||
                    it.tipo == "traspaso" && (it.unidades <= ZERO || it.unidadesDestino <= ZERO) } ->
                    manualCapital(id, moves, snapshots.lastOrNull())
                else -> manualPrice(id, moves, snapshots) * position.unidades.max(ZERO)
            }
            LocalHolding(id, value, annotated ?: position.aportado, position.realizado, position.unidades, null)
        }
        val split = splitHolding(holding, asset, changes, brokers)
        for ((broker, row) in split) parts.getOrPut(broker) { mutableListOf() }.add(row)
        holding
    }
    return LocalPortfolio(holdings, if (parts.size > 1) parts else emptyMap())
}

private fun FifoPosition.quoted(id: String, price: BigDecimal) =
    LocalHolding(id, unidades * price, aportado, realizado, unidades, price)

private fun manualPrice(id: String, moves: List<PositionMovement>, snapshots: List<LocalValuation>): BigDecimal {
    val lastTrade = moves.lastOrNull { it.trade }?.fecha
    var units = ZERO
    var index = 0
    var price: BigDecimal? = null
    for (point in snapshots) {
        if (lastTrade != null && point.date < lastTrade) continue
        while (index < moves.size && moves[index].fecha <= point.date) {
            val op = moves[index++]
            units = when (op.tipo) {
                "compra" -> units + op.unidades
                "venta" -> units - op.unidades
                "traspaso" -> if (id == op.destino) units + op.unidadesDestino else units - op.unidades
                else -> op.unidades
            }
        }
        if (units > ZERO) price = point.value.divide(units, DECIMAL128)
    }
    if (price != null) return price
    if (lastTrade != null) {
        val trades = moves.filter { it.trade && it.fecha == lastTrade }
        return trades.sumOf { it.economic }.divide(trades.sumOf { it.unidades }, DECIMAL128)
    }
    val transfer = moves.firstOrNull { it.tipo == "traspaso" && it.importe > ZERO } ?: return ZERO
    return transfer.importe.divide(if (id == transfer.destino) transfer.unidadesDestino else transfer.unidades, DECIMAL128)
}

private fun manualCapital(id: String, moves: List<PositionMovement>, point: LocalValuation?): BigDecimal {
    var capital = point?.value ?: ZERO
    for ((date, day) in moves.groupBy { it.fecha }) {
        if (point != null && date <= point.date) continue
        val before = capital.max(ZERO)
        var sales = ZERO
        for (op in day) {
            when (op.tipo) {
                "compra" -> capital += op.economic
                "venta" -> sales += op.economic
                "traspaso" -> capital += if (op.destino == id) op.importe else -op.importe
            }
        }
        capital -= sales
        // Con valor anotado cada venta se compara por separado con el valor del día anterior.
        val soldOut = if (point == null) before > ZERO && sales >= before
            else day.any { it.tipo == "venta" && it.economic >= before }
        if (soldOut || day.any { it.tipo == "traspaso" && it.producto == id && it.total }) capital = ZERO
    }
    return capital.max(ZERO)
}

private fun splitHolding(
    whole: LocalHolding,
    asset: LocalAsset,
    changes: List<PositionMovement>,
    brokers: Map<String, String>,
): Map<String, LocalHolding> {
    val own = asset.broker
    if (!asset.market) return mapOf(own to whole)
    fun broker(op: PositionMovement) = brokers[op.id].orEmpty().ifBlank { own }
    val owners = changes.filter { it.trade || it.tipo == "ajuste" || it.tipo == "traspaso" && it.producto == whole.id }
        .map(::broker).toSet()
    val known = owners.filter { it.isNotBlank() }
    if (known.size <= 1) return mapOf((known.firstOrNull() ?: own) to whole)
    val balances = owners.associateWith { ZERO }.toMutableMap()
    var negative = false
    val adjusted = changes.map { op ->
        val key = broker(op)
        val previous = balances[key] ?: ZERO
        val units = when (op.tipo) {
            "compra" -> previous + op.unidades
            "venta" -> previous - op.unidades
            "ajuste" -> previous + op.unidades - balances.values.sumOf { it }
            else -> return@map op
        }
        balances[key] = units
        if (units < -lotThreshold) negative = true
        if (op.tipo == "ajuste") op.copy(unidades = units.max(ZERO)) else op
    }
    val largest = owners.sorted().maxBy { balances.getValue(it) }
    if (whole.price == null || negative || changes.any { it.tipo == "traspaso" }) return mapOf(own.ifBlank { largest } to whole)
    val principal = own.takeIf { it in owners } ?: largest
    return adjusted.groupBy { broker(it).takeIf { key -> key in owners } ?: principal }.mapValues { (_, ops) ->
        calculatePositions(setOf(whole.id), ops).getValue(whole.id).quoted(whole.id, whole.price)
    }
}
