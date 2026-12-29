package com.mipatrimonio.app.domain.calc.motor

import kotlin.math.abs

internal typealias Curva = List<Double?>

internal fun interpola(puntos: List<Valoracion>, f: Int, dato: (Valoracion) -> Double): Double? {
    var previo: Valoracion? = null
    for (p in puntos) {
        if (p.fecha == f) return dato(p)
        if (p.fecha > f) {
            val a = previo ?: return null
            return dato(a) + (dato(p) - dato(a)) * ((f - a.fecha).toDouble() / (p.fecha - a.fecha))
        }
        previo = p
    }
    return previo?.let(dato)
}

internal fun Serie.rellenar(eje: IntRange): Curva {
    val fechas = keys.sorted()
    var i = 0
    var ultimo: Double? = null
    return eje.map { f ->
        while (i < fechas.size && fechas[i] <= f) ultimo = get(fechas[i++])
        ultimo
    }
}

private fun List<Valoracion>.diaria(eje: IntRange, dato: (Valoracion) -> Double?): Curva {
    var i = 0
    return eje.map { f ->
        while (i < lastIndex && this[i + 1].fecha < f) i++
        val a = getOrNull(i) ?: return@map null
        if (f < a.fecha) return@map null
        val v = dato(a) ?: return@map null
        val b = getOrNull(i + 1) ?: return@map v
        val w = dato(b) ?: return@map v
        if (f == a.fecha) v else v + (w - v) * ((f - a.fecha).toDouble() / (b.fecha - a.fecha))
    }
}

private fun Posicion.acumular(eje: IntRange, dato: (Evento) -> Double): DoubleArray {
    val serie = DoubleArray(eje.last - eje.first + 1)
    for (e in lotes.eventos) {
        if (cotiza || e.fecha in eje) serie[e.fecha.coerceIn(eje) - eje.first] += dato(e)
    }
    for (i in 1..serie.lastIndex) serie[i] += serie[i - 1]
    return serie
}

internal fun Posicion.cotizada(eje: IntRange) {
    val u = acumular(eje) { it.unidades }
    val ap = acumular(eje) { it.coste }
    val inicio = u.indexOfFirst { it > 1e-9 }.coerceAtLeast(0)
    val precios = precios.rellenar(eje)
    var ultimo: Double? = null
    serie = precios.mapIndexed { i, v ->
        if (v != null && v != 0.0) ultimo = v
        if (i < inicio) null else ultimo?.let { (u[i] * it).redondea() }
    }
    serieAp = ap.mapIndexed { i, v -> if (i < inicio) null else v.redondea() }
    nav = precios.map { it?.redondea(4) }
    unidades = u.last().redondea(6)
    aportado = ap.last().redondea()
    desde = lotes.eventos.minOf { it.fecha }
    if (cfg.tipo !in listOf("fondo", "pension")) {
        precio = (this.precios[fechaPrecio] ?: 0.0).redondea(4)
        if (u.last() != 0.0) medio = (ap.last().redondea() / u.last()).redondea(4)
    } else if (unidades != 0.0 && ap.last().redondea() > 0 && movs.any { it.tipo == "compra" && it.importe.redondea() != 0.0 }) {
        medio = (ap.last().redondea() / unidades).redondea(4)
    }
}

private fun Posicion.aportadoManual(): List<Valoracion> {
    val puntos = snaps.filter { it.aportado != null }.toMutableList()
    val fechas = snaps.map { it.fecha }.toSet()
    for (paso in lotes.pasos) {
        val f = paso.fecha
        if (f in fechas) continue
        val antes = interpola(puntos, f) { it.aportado!! } ?: continue
        val nuevo = if (paso.salidaTotal) 0.0 else maxOf(0.0, antes + paso.coste)
        if (puntos.none { it.fecha == f - 1 }) puntos.add(Valoracion(id, f - 1, 0.0, antes.redondea()))
        puntos.add(Valoracion(id, f, 0.0, nuevo.redondea()))
        puntos.sortBy { it.fecha }
    }
    return puntos
}

internal fun Posicion.manual(eje: IntRange, incompletos: Set<String>, avisos: MutableList<String>) {
    val eventos = lotes.eventos
    val cambia = movs.any { orden(it.tipo) in listOf(0, 3, 4, 5, 6) }
    val fiable = movs.all {
        when (orden(it.tipo)) {
            0, 3 -> it.unidades > 0
            4, 5 -> it.id !in incompletos && it.unidades > 0 && it.unidadesDestino > 0
            else -> true
        }
    }
    serie = when {
        !cambia && snaps.isNotEmpty() -> snaps.diaria(eje) { it.valor }.map { it?.redondea() }
        fiable -> conUnidades(eje)
        else -> sinUnidades(eje, avisos)
    }
    desde = serie.indexOfFirst { it != null }.takeIf { it >= 0 }?.plus(eje.first)
        ?: movs.minOfOrNull { it.fecha } ?: eje.first
    val puntos = aportadoManual()
    val sinCompras = movs.none { it.tipo == "compra" }
    if (eventos.isNotEmpty() && !(sinCompras && puntos.isNotEmpty())) {
        val ordenados = eventos.sortedWith(compareBy({ it.fecha }, { it.unidades }, { it.coste }))
        var i = 0
        var total = 0.0
        serieAp = eje.map { f ->
            while (i < ordenados.size && ordenados[i].fecha <= f) total += ordenados[i++].coste
            total.redondea()
        }
        aportado = (total + ordenados.drop(i).suma { it.coste }).redondea()
        desde = minOf(desde, ordenados.first().fecha)
    } else {
        serieAp = (if (cambia) puntos else snaps).diaria(eje) { it.aportado }.map { it?.redondea() }
        aportado = (if (sinCompras) puntos else snaps).lastOrNull()?.aportado
    }
}

private fun Posicion.conUnidades(eje: IntRange): Curva {
    val u = acumular(eje) { it.unidades }
    unidades = u.last().redondea(6)
    val puntos = sortedMapOf<Int, Double>()
    val exactos = mutableMapOf<Int, Double>()
    val ops = movs.filter { it.tipo in listOf("compra", "venta") && it.unidades > 0 }
    for ((f, lista) in ops.groupBy { it.fecha }) {
        puntos[f] = lista.fold(0.0) { a, m -> a + m.neto } / lista.fold(0.0) { a, m -> a + m.unidades }
    }
    for (s in snaps) {
        val cantidad = u.getOrNull(s.fecha - eje.first) ?: continue
        if (cantidad > 0) {
            puntos[s.fecha] = s.valor / cantidad
            exactos[s.fecha] = s.valor
        }
    }
    for (m in movs.sortedBy { it.fecha }) {
        if (orden(m.tipo) in 4..5 && (puntos.isEmpty() || puntos.firstKey() > m.fecha) && m.unidades > 0 && m.neto > 0)
            puntos[m.fecha] = m.neto / m.unidades
    }
    val precios = puntos.map { Valoracion(id, it.key, it.value) }.diaria(eje) { it.valor }
    nav = precios.map { it?.redondea(4) }
    val inicio = lotes.eventos.firstOrNull { it.unidades > 1e-9 }?.fecha?.takeIf { it in eje } ?: Int.MAX_VALUE
    return precios.mapIndexed { i, v ->
        val f = i + eje.first
        exactos[f]?.redondea() ?: if (f < inicio || v == null) null else (maxOf(0.0, u[i]) * v).redondea()
    }
}

private fun Posicion.sinUnidades(eje: IntRange, avisos: MutableList<String>): Curva {
    val cambios = mutableMapOf<Int, Double>()
    val ventas = mutableMapOf<Int, Double>()
    val vaciados = mutableSetOf<Int>()
    for (m in movs) {
        val f = m.fecha
        val cambio = when (orden(m.tipo)) {
            0, 5 -> m.neto
            3, 4 -> -m.neto
            else -> continue
        }
        cambios[f] = (cambios[f] ?: 0.0) + cambio
        if (m.tipo == "venta") ventas[f] = (ventas[f] ?: 0.0) + m.neto
        if (m.tipo == "traspaso_salida" && m.total) vaciados.add(f)
    }
    fun aviso(f: Int) {
        avisos.add("${cfg.corto}: la venta del ${iso(f)} supera su valor estimado; lo dejo provisionalmente en 0 hasta la próxima valoración")
    }
    val inicio = cambios.filterValues { abs(it) > 1e-12 }.keys.minOrNull() ?: Int.MAX_VALUE
    var capital = 0.0
    if (snaps.isEmpty()) return eje.map { f ->
        val anterior = maxOf(0.0, capital)
        capital += cambios[f] ?: 0.0
        if (f in vaciados) capital = 0.0
        else if (anterior > 0 && (ventas[f] ?: 0.0) >= anterior - 1e-9) {
            capital = 0.0
            aviso(f)
        }
        if (f < inicio) null else maxOf(0.0, capital).redondea()
    }
    val acumulado = eje.map { capital += cambios[it] ?: 0.0; capital }
    fun saldo(f: Int) = acumulado[f.coerceIn(eje) - eje.first]
    val valores = snaps.associate { it.fecha to it.valor }
    val anclas = valores.toSortedMap()
    if (inicio < anclas.firstKey()) anclas[inicio] = maxOf(0.0, saldo(inicio))
    for (f in vaciados) anclas[f] = 0.0
    fun calcular(): Curva {
        val puntos = anclas.entries.toList()
        var i = 0
        return eje.map { f ->
            while (i < puntos.lastIndex && puntos[i + 1].key <= f) i++
            val (a, v) = puntos[i]
            if (f < a) return@map null
            var valor = v + saldo(f) - saldo(a)
            if (i < puntos.lastIndex) {
                val (b, w) = puntos[i + 1]
                valor += (w - v - (saldo(b) - saldo(a))) * ((f - a).toDouble() / (b - a))
            }
            maxOf(0.0, valor)
        }
    }
    var curva = calcular()
    for (m in movs.sortedBy { it.fecha }) {
        if (m.tipo != "venta" || m.fecha in valores || m.fecha !in eje) continue
        val antes = curva.getOrNull(m.fecha - eje.first - 1) ?: continue
        if (m.neto >= antes - 1e-9) {
            anclas[m.fecha] = 0.0
            aviso(m.fecha)
            curva = calcular()
        }
    }
    return curva.map { it?.redondea() }
}
