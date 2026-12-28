package com.mipatrimonio.app.domain.calc

import java.math.BigDecimal
import java.math.BigDecimal.ONE
import java.math.BigDecimal.ZERO
import java.math.MathContext.DECIMAL128
import java.math.RoundingMode
import java.time.LocalDate

data class PositionMovement(
    val id: String,
    val producto: String,
    val fecha: LocalDate,
    val tipo: String,
    val importe: BigDecimal,
    val unidades: BigDecimal = ZERO,
    val comision: BigDecimal = ZERO,
    val destino: String? = null,
    val unidadesDestino: BigDecimal = ZERO,
    val total: Boolean = false,
    val origen: String? = null,
)

/** Lo que mueve la operación en el producto, sin la comisión. */
internal val PositionMovement.economic get() = when (tipo) {
    "compra" -> importe - comision
    "venta" -> importe + comision
    "traspaso" -> importe
    else -> ZERO
}

data class FifoPosition(
    val unidades: BigDecimal = ZERO,
    val aportado: BigDecimal = ZERO,
    val realizado: BigDecimal = ZERO,
    val costeVendido: BigDecimal = ZERO,
    val flujos: List<Pair<LocalDate, BigDecimal>> = emptyList(),
)

/** Devuelve null solo si la compra necesita un cierre y no lo hay. */
fun PositionMovement.completeUnits(
    market: Boolean,
    closes: Map<LocalDate, BigDecimal>,
): PositionMovement? {
    if (!market || tipo != "compra" || unidades.signum() != 0 ||
        (origen != "movil" && origen != "notificacion")
    ) return this
    val price = (0L..5L).firstNotNullOfOrNull { offset ->
        closes[fecha.minusDays(offset)]?.takeIf { it > ZERO }
    } ?: return null
    return copy(unidades = (importe - comision).divide(price, 10, RoundingMode.HALF_EVEN))
}

private val movementTypes = listOf("compra", "comision", "dividendo", "venta", "traspaso", "ajuste")
internal val movementOrder = compareBy<PositionMovement>({ it.fecha }, { movementTypes.indexOf(it.tipo) })
internal val lotThreshold = BigDecimal("1e-9")
private val adjustmentThreshold = BigDecimal("1e-12")

fun calculatePositions(
    products: Set<String>,
    movements: List<PositionMovement>,
): Map<String, FifoPosition> {
    val books = products.associateWith { PositionBook() }
    val ordered = movements.groupBy { it.producto }.values.flatten()
        .sortedWith(movementOrder)
    for (movement in ordered) {
        val book = books[movement.producto] ?: continue
        book.applyMovement(movement, books[movement.destino])
    }
    return books.mapValues { it.value.position() }
}

private data class Lot(val date: LocalDate, var units: BigDecimal, var cost: BigDecimal)

private class PositionBook {
    private val lots = ArrayDeque<Lot>()
    private val flows = mutableListOf<Pair<LocalDate, BigDecimal>>()
    private var units = ZERO
    private var cost = ZERO
    private var realized = ZERO
    private var soldCost = ZERO

    fun position() = FifoPosition(units, cost, realized, soldCost, flows)

    fun applyMovement(m: PositionMovement, destination: PositionBook?) {
        when (m.tipo) {
            "compra" -> {
                lots.addLast(Lot(m.fecha, m.unidades, m.importe))
                units += m.unidades
                cost += m.importe
                flows.add(m.fecha to -m.importe)
            }
            "venta" -> {
                val sold = withdraw(m.unidades).sumOf { it.cost }
                cost -= sold
                soldCost += sold
                realized += m.importe - sold
                flows.add(m.fecha to m.importe)
            }
            "dividendo", "comision" -> {
                val amount = if (m.tipo == "dividendo") m.importe else -m.importe
                realized += amount
                flows.add(m.fecha to amount)
            }
            "ajuste" -> {
                val previous = lots.sumOf { it.units }
                if (previous > adjustmentThreshold) {
                    for (lot in lots) lot.units = (lot.units * m.unidades).divide(previous, DECIMAL128)
                } else if (m.unidades > ZERO) {
                    lots.addLast(Lot(m.fecha, m.unidades, ZERO))
                }
                units += m.unidades - previous
            }
            "traspaso" -> transfer(m, destination)
        }
    }

    private fun withdraw(requested: BigDecimal): List<Lot> {
        val parts = mutableListOf<Lot>()
        var remaining = requested
        while (remaining > lotThreshold && lots.isNotEmpty()) {
            val lot = lots.first()
            val taken = minOf(remaining, lot.units)
            val share = when {
                taken.signum() == 0 -> ZERO
                taken.compareTo(lot.units) == 0 -> lot.cost
                else -> (lot.cost * taken).divide(lot.units, DECIMAL128)
            }
            parts.add(Lot(lot.date, taken, share))
            remaining -= taken
            lot.units -= taken
            lot.cost -= share
            if (lot.units <= lotThreshold) lots.removeFirst()
        }
        units -= requested - remaining
        return parts
    }

    private fun withdrawByCost(m: PositionMovement): List<Lot> {
        val total = lots.sumOf { it.cost }
        val fraction = if (m.total || total.signum() == 0) ONE else minOf(ONE, m.importe.divide(total, DECIMAL128))
        val parts = lots.map { lot ->
            val part = Lot(lot.date, lot.units * fraction, lot.cost * fraction)
            lot.units -= part.units
            lot.cost -= part.cost
            part
        }
        lots.removeAll { it.units <= lotThreshold && it.cost <= lotThreshold }
        return parts
    }

    private fun transfer(m: PositionMovement, destination: PositionBook?) {
        val byUnits = m.unidades > ZERO && lots.any { it.units > lotThreshold }
        val parts = if (byUnits) withdraw(m.unidades) else withdrawByCost(m)
        val transferredCost = parts.sumOf { it.cost }
        cost -= transferredCost
        flows.add(m.fecha to m.importe)
        if (destination == null) return

        val useUnits = byUnits && parts.sumOf { it.units } > adjustmentThreshold
        val base = if (useUnits) parts.sumOf { it.units } else transferredCost
        for (part in parts) {
            val weight = if (base.signum() == 0) ONE.divide(parts.size.toBigDecimal(), DECIMAL128)
            else (if (useUnits) part.units else part.cost).divide(base, DECIMAL128)
            destination.lots.addLast(Lot(part.date, m.unidadesDestino * weight, part.cost))
        }
        if (parts.isEmpty() && m.unidadesDestino.signum() != 0) {
            destination.lots.addLast(Lot(m.fecha, m.unidadesDestino, ZERO))
        }
        destination.lots.sortBy { it.date }
        destination.units += m.unidadesDestino
        destination.cost += transferredCost
        destination.flows.add(m.fecha to -m.importe)
    }
}
