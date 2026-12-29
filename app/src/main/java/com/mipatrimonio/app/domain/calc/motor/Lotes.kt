package com.mipatrimonio.app.domain.calc.motor

internal data class Evento(val fecha: Int, val unidades: Double, val coste: Double, val compra: Movimiento? = null)
internal data class Paso(val fecha: Int, val coste: Double, val salidaTotal: Boolean)

internal fun orden(tipo: String) = when (tipo) {
    "compra" -> 0
    "comision" -> 1
    "dividendo" -> 2
    "venta" -> 3
    "traspaso_salida" -> 4
    "traspaso_entrada" -> 5
    "ajuste" -> 6
    else -> 9
}

internal val Movimiento.neto get() = when (tipo) {
    "compra" -> importe - comision
    "venta" -> importe + comision
    else -> importe
}

internal fun MotorEntrada.expandir() = movimientos.flatMap { m ->
    if (m.tipo != "traspaso") listOf(m) else listOf(m.copy(tipo = "traspaso_salida"),
        m.copy(tipo = "traspaso_entrada", producto = m.destino, unidades = m.unidadesDestino))
}.groupBy { it.producto }

internal class Lotes {
    val eventos = mutableListOf<Evento>()
    val flujos = mutableListOf<Flujo>()
    val vendidas = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Movimiento, Boolean>())
    val pasos = mutableListOf<Paso>()
    private val vivos = ArrayDeque<Evento>()
    var realizado = 0.0
    var comisiones = 0.0
    var vendido = 0.0

    private fun proporcion(m: Movimiento, puntos: List<Valoracion>): List<Evento> {
        var coste = vivos.suma { it.coste }
        if (coste <= 1e-9) {
            val ap = interpola(puntos.filter { it.aportado != null }, m.fecha) { it.aportado!! }
            if (ap != null && ap > 0) {
                vivos.clear()
                vivos.add(Evento(m.fecha, 0.0, ap))
                coste = ap
            }
        }
        val base = interpola(puntos, m.fecha) { it.valor }?.takeIf { it != 0.0 } ?: coste
        val parte = if (m.total || base == 0.0) 1.0 else minOf(1.0, m.importe / base)
        fun Evento.fraccion(f: Double) = Evento(fecha, unidades * f, this.coste * f, compra)
        val trozos = vivos.map { it.fraccion(parte) }
        for (i in vivos.indices) vivos[i] = vivos[i].fraccion(1 - parte)
        vivos.removeAll { it.coste <= 1e-9 && it.unidades <= 1e-9 }
        return trozos
    }

    fun aplicar(
        m: Movimiento, p: Posicion, destino: Lotes?, avisos: MutableList<String>,
        alVender: ((VentaFifo) -> Unit)? = null,
    ) {
        val f = m.fecha
        val u = m.unidades
        val imp = m.importe
        when (m.tipo) {
            "compra" -> {
                val compra = Evento(f, u, imp, m)
                vivos.add(compra)
                eventos.add(compra)
                flujos.add(Flujo(f, -imp))
                comisiones += m.comision
            }
            "comision", "dividendo" -> {
                val gasto = m.tipo == "comision"
                if (gasto) comisiones += imp
                realizado += if (gasto) -imp else imp
                flujos.add(Flujo(f, if (gasto) -imp else imp))
            }
            "ajuste" -> {
                val antes = vivos.suma { it.unidades }
                if (antes > 1e-12) {
                    for (i in vivos.indices) vivos[i] = vivos[i].copy(unidades = vivos[i].unidades * (u / antes))
                } else if (u > 0) vivos.add(Evento(f, u, 0.0))
                eventos.add(Evento(f, u - antes, 0.0))
            }
            "venta", "traspaso_salida" -> {
                val venta = m.tipo == "venta"
                val fifo = venta || (u > 0 && vivos.any { it.unidades > 1e-9 })
                var quedan = u
                val trozos = if (!fifo) proporcion(m, p.snaps) else buildList {
                    while (quedan > 1e-9 && vivos.isNotEmpty()) {
                        val l = vivos.removeFirst()
                        val toma = minOf(quedan, l.unidades)
                        val coste = if (l.unidades == 0.0) 0.0 else l.coste * toma / l.unidades
                        add(l.copy(unidades = toma, coste = coste))
                        quedan -= toma
                        if (l.unidades - toma > 1e-9) vivos.addFirst(l.copy(unidades = l.unidades - toma, coste = l.coste - coste))
                    }
                }
                val nombre = p.cfg.corto.ifEmpty { p.cfg.nombre.ifEmpty { p.id } }
                if (fifo && quedan > 1e-6) {
                    val verbo = if (venta) "vendes" else "traspasas"
                    avisos.add("$nombre: el ${iso(f)} $verbo más unidades de las que tienes. Revisa sus operaciones.")
                }
                trozos.mapNotNullTo(vendidas) { it.compra }
                val coste = trozos.suma { it.coste }
                val salen = u - quedan
                eventos.add(Evento(f, -salen, -coste))
                flujos.add(Flujo(f, imp))
                if (venta) {
                    vendido += coste
                    realizado += imp - coste
                    alVender?.invoke(VentaFifo(m, trozos, coste, salen, if (quedan > 1e-6) quedan else 0.0))
                    return
                }
                pasos.add(Paso(f, -coste.redondea(), m.total))
                if (destino == null) {
                    avisos.add("$nombre: el traspaso del ${iso(f)} va a un producto que ya no existe o es una cuenta.")
                    return
                }
                destino.recibir(m, trozos, salen, coste)
            }
        }
    }

    private fun recibir(m: Movimiento, trozos: List<Evento>, salen: Double, coste: Double) {
        val u = m.unidadesDestino
        val base = if (salen > 1e-12) salen else coste
        for (t in trozos) {
            val peso = if (base == 0.0) 1.0 / trozos.size else (if (salen > 1e-12) t.unidades else t.coste) / base
            var i = vivos.size
            while (i > 0 && vivos[i - 1].fecha > t.fecha) i--
            vivos.add(i, t.copy(unidades = u * peso, compra = null))
        }
        if (trozos.isEmpty() && u != 0.0) vivos.add(Evento(m.fecha, u, 0.0))
        eventos.add(Evento(m.fecha, u, coste))
        flujos.add(Flujo(m.fecha, -m.importe))
        pasos.add(Paso(m.fecha, coste.redondea(), false))
    }
}

internal data class VentaFifo(
    val movimiento: Movimiento, val compras: List<Evento>, val coste: Double,
    val unidades: Double, val faltan: Double,
)
