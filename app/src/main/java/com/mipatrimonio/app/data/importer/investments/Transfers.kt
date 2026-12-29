package com.mipatrimonio.app.data.importer.investments

import java.math.BigDecimal
import java.time.LocalDate
import com.mipatrimonio.app.domain.calc.motor.Movimiento
import com.mipatrimonio.app.domain.calc.motor.Posicion
import com.mipatrimonio.app.domain.calc.motor.Producto
import com.mipatrimonio.app.domain.calc.motor.dia

internal fun PlanImportacion.traspasar(
    origen: String, fondo: FondoMI, lotes: List<Registro>, fecha: String, estimada: Boolean,
    precios: PreciosImportacion, avisos: MutableSet<String>,
): Registro {
    val producto = productos[origen]
    require(producto != null && origen != fondo.pid) { "Elige como origen un fondo distinto del de destino." }
    val nombre = producto.nombre()
    val extracto = movimientos.filter { it["producto"] == origen && it["tipo"] == "compra" && it["origen"] == "myinvestor" }
        .toMutableList()
    val coste = lotes.sumOf { it.num("importe") }.red()
    val destino = lotes.sumOf { it.num("unidades") }
    var unidades = BigDecimal.ZERO
    if (extracto.isEmpty()) {
        val vivos = lotesVivos(origen, fecha)
        val total = vivos.sumOf { it.second }
        require(total.signum() > 0 || movimientos.none { it["producto"] == origen && it["tipo"] == "compra" && it.num("unidades").signum() == 0 }) {
            "«$nombre» tiene compras sin unidades: complétalas antes en su ficha."
        }
        require(total.signum() > 0) { "En Mi Patrimonio, «$nombre» no tenía nada el ${fecha.diaMes()}. Si ya lo has reimportado o borrado, elige «No está en la app»." }
        var falta = coste
        for ((u, c) in vivos) {
            if (falta <= BigDecimal("0.005")) break
            val toma = minOf(c, falta)
            unidades += if (c.signum() == 0) u else (u * toma).entre(c)
            falta -= toma
        }
        if (falta > maxOf(BigDecimal.ONE, coste * BigDecimal("0.02"))) {
            avisos += "«$nombre» solo tenía ${total.red().fmt()} € de coste en Mi Patrimonio y el traspaso es de ${coste.fmt()} €: sale todo lo que tenía. Revisa que esté completo."
        }
    } else {
        val faltantes = lotes.filter { lote ->
            val dia = lote.str("fecha")
            require(dia <= fecha) { "La fecha del traspaso (${fecha.diaMes()}) es anterior a la compra que se traspasó (${dia.diaMes()}). Revisa la fecha." }
            val valor = lote.num("importe")
            val par = extracto.firstOrNull {
                it["fecha"] == dia && (it.num("importe") - valor).abs() <= maxOf(BigDecimal("0.02"), valor.movePointLeft(3))
            }
            if (par != null) {
                unidades += par.num("unidades")
                extracto.remove(par)
            }
            par == null
        }
        for (lote in faltantes) {
            val dia = lote.str("fecha")
            val vl = requireNotNull(precios.precio(dia)) {
                "No encuentro el valor liquidativo de «$nombre» el ${dia.diaMes()}: no puedo reconstruir lo que salió de él. Elige «No está en la app»."
            }
            val u = lote.num("importe").entre(vl)
            guardar(mapOf("tipo" to "compra", "producto" to origen, "fecha" to dia, "unidades" to u,
                "importe" to lote["importe"], "origen" to "myinvestor-traspaso", "paraTraspaso" to fondo.pid,
                "nota" to "Reconstruido: se compró aquí y salió después en un traspaso (el extracto de MyInvestor ya no lo trae)"))
            unidades += u
        }
        val n = faltantes.size
        if (n > 0) avisos += "El extracto de «$nombre» ya no trae lo que salió en este traspaso: Mi Patrimonio lo ha añadido en su fecha ($n ${if (n == 1) "compra" else "compras"}) para que se vea cómo entró y salió."
    }
    val importe = fondo.precios.precio(fecha)?.let { (destino * it).red() } ?: coste
    return guardar(mapOf("tipo" to "traspaso", "producto" to origen, "destino" to fondo.pid,
        "fecha" to fecha, "unidades" to unidades, "unidadesDestino" to destino, "importe" to importe,
        "nota" to "Traspaso importado de MyInvestor", "origen" to "myinvestor", "fechaEstimada" to estimada.takeIf { it }))
}

// El motor expone los lotes consumidos por una venta. Se agota una posición desechable
// para consultar su cola FIFO sin modificar la cartera ni duplicar las reglas de Lotes.
private fun PlanImportacion.lotesVivos(pid: String, fecha: String): List<Pair<BigDecimal, BigDecimal>> {
    val posiciones = productos.values.filter { it["tipo"] !in soloSaldo }.associate {
        it.str("id") to Posicion(Producto(it.str("id"), it.nombre(), it.str("tipo")), emptyList(), emptyList())
    }
    val avisosMotor = mutableListOf<String>()
    for (m in movimientos.filter { it.str("fecha") <= fecha }.sortedWith(ordenImportacion)) {
        val p = posiciones[m["producto"]] ?: continue
        val tipo = if (m["tipo"] == "traspaso") "traspaso_salida" else m.str("tipo")
        val op = Movimiento(p.id, dia(m.str("fecha")), tipo, m.num("unidades").toDouble(),
            m.num("importe").movePointRight(2).toDouble(), destino = m.str("destino"),
            unidadesDestino = m.num("unidadesDestino").toDouble(), total = m["total"] == true)
        p.lotes.aplicar(op, p, posiciones[op.destino]?.lotes, avisosMotor)
    }
    val p = posiciones[pid] ?: return emptyList()
    val lotes = mutableListOf<Pair<BigDecimal, BigDecimal>>()
    p.lotes.aplicar(Movimiento(pid, dia(fecha), "venta", Double.MAX_VALUE, 0.0), p, null, avisosMotor) { venta ->
        venta.compras.forEach { lotes += it.unidades.toBigDecimal() to it.coste.toBigDecimal().movePointLeft(2) }
    }
    return lotes
}
