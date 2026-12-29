package com.mipatrimonio.app.domain.calc.motor

internal val Posicion.nombre get() = cfg.corto.ifEmpty { cfg.nombre.ifEmpty { id } }

internal fun Calculo.detalle(indices: Indices, serie: List<Double>, aportado: Double): Campos = buildMap {
    put("version", 1)
    put("fecha", fechas.last())
    val nombres = todos.associate { it.id to it.nombre }.toMutableMap()
    for (r in indices.fichas) nombres[r["id"].toString()] = r["nombre"].toString()
    put("nombres", nombres)
    val patrimonio = if (todos.isEmpty()) null else todos.suma { it.valor }.redondea()
    put("patrimonio", patrimonio)
    put("mes", meses(indices, nombres))
    fondo()?.let { put("fondo", it) }
    val hitos = (entrada.ajustes.hitos as? List<*>).orEmpty().mapNotNull { h ->
        val importe = h.numero()?.takeIf { it.isFinite() } ?: return@mapNotNull null
        mapOf("importe" to importe.redondea(), "fecha" to fechas.getOrNull(serie.indexOfFirst { it >= importe }))
    }
    if (hitos.isNotEmpty()) put("hitos", hitos)
    val (compras, ritmo) = aportaciones()
    if (patrimonio != null) put("proyeccion", mapOf("valor" to patrimonio, "aportado" to aportado, "ritmoMensual" to ritmo))
    if (compras != null) put("aportaciones", compras)
    put("anual", anual(indices))
    if (indices.fichas.isNotEmpty() || indices.riesgo.isNotEmpty())
        put("indexado", mapOf("tuTir" to indices.tuTir, "referencias" to indices.fichas, "riesgo" to indices.riesgo))
    dividendos()?.let { put("dividendos", it) }
    comisiones()?.let { put("comisiones", it) }
    reparto()?.let { put("reparto", it) }
    if (productos.isNotEmpty()) {
        val semanas = (fechas.lastIndex downTo 0 step 7).reversed().toList()
        put("fichas", mapOf("fechas" to semanas.map { fechas[it] }, "productos" to productos.map { ficha(it, semanas) }))
    }
}

/** Lo que se cuenta como dinero disponible si no se dice otra cosa. */
internal fun esMonetario(vararg textos: String?) = textos.any { it?.contains("monetari", true) == true }

private fun Calculo.fondo(): Campos? {
    val liquidos = todos.filter { p ->
        p.valor > 0 && (p.cfg.liquidez ?: (p.cfg.tipo == "efectivo" || esMonetario(p.clase, p.cfg.nombre, p.tipo)))
    }.sortedByDescending { it.valor }
    val c = entrada.ajustes.colchon as? Map<*, *>
    val fijo = c?.get("modo") == "importe"
    val meses = if (fijo) null else c?.get("meses").numero()
    val gasto = if (fijo) null else c?.get("gastoMensual").numero()
    val importe = (if (fijo) c?.get("importe").numero() else if (meses != null && gasto != null) meses * gasto else null)
        ?.takeIf { it.isFinite() }?.redondea()
    val objetivo = if (importe == null || importe <= 0) null else mapOf("importe" to importe,
        "modo" to if (fijo) "importe" else "meses", "gastoMensual" to gasto?.redondea(), "meses" to meses?.redondea(4))
    if (liquidos.isEmpty() && objetivo == null) return null
    return mapOf("liquidez" to liquidos.suma { it.valor }.redondea(), "objetivo" to objetivo,
        "cuentas" to liquidos.map { mapOf("id" to it.id, "valor" to it.valor) })
}

private fun Calculo.aportaciones(): Pair<Campos?, Double> {
    val importes = mutableMapOf<String, MutableMap<String, Double>>()
    val lista = mutableListOf<Campos>()
    for (p in productos) {
        val acc = mutableMapOf<String, Double>()
        importes[p.id] = acc
        val compras = p.movs.filter { it.tipo == "compra" }
        for (m in if (p.cotiza) compras.sortedBy { it.fecha } else compras) {
            val imp = m.importe.redondea()
            if (imp == 0.0) continue
            val f = iso(m.fecha)
            val mes = f.take(7)
            acc[mes] = (acc[mes] ?: 0.0) + imp
            val valor = if (!p.cotiza || m in p.lotes.vendidas) null else (m.unidades * (p.precios[p.fechaPrecio] ?: 0.0)).redondea()
            lista.add(mapOf("id" to p.id, "fecha" to f, "importe" to imp, "valor" to valor))
        }
    }
    if (lista.isEmpty()) return null to 0.0
    val meses = importes.values.flatMap { it.keys }.distinct().sorted()
    val series = importes.mapValues { (_, acc) -> meses.map { (acc[it] ?: 0.0).redondea() } }
    val total = meses.indices.map { i -> series.values.suma { it[i] }.redondea() }
    val ultimos = total.takeLast(12)
    return mapOf("meses" to meses, "total" to total,
        "productos" to series.filterValues { s -> s.any { it != 0.0 } }.map { mapOf("id" to it.key, "importes" to it.value) },
        "lista" to lista.sortedByDescending { it["fecha"].toString() }) to (ultimos.suma { it } / ultimos.size).redondea()
}

internal fun Calculo.periodos(digitos: Int): List<IntRange> {
    val inicios = fechas.indices.filter { it == 0 || !fechas[it].regionMatches(0, fechas[it - 1], 0, digitos) }
    return inicios.mapIndexed { i, a -> a until (inicios.getOrNull(i + 1) ?: fechas.size) }
}

private fun Calculo.anual(indices: Indices): Campos {
    val tramos = periodos(4)
    val filas = productos.filter { it.enIndice }.map { p ->
        val flujo = indices.flujos.getValue(p)
        val indice = indiceTwr(p.serie, flujo)
        val inicio = p.serie.indexOfFirst { it != null }
        val desde = mutableListOf<String?>()
        val vendido = mutableListOf<Boolean>()
        val valores = tramos.map { r ->
            val fin = inicio in 0 until r.first && r.all { (p.serie[it] ?: 0.0) == 0.0 && flujo[it] == 0.0 }
            vendido.add(fin)
            desde.add(if (inicio in r) fechas[inicio] else null)
            if (inicio !in 0..r.last || fin) null else {
                val base = if (inicio in r) 100.0 else indice[r.first - 1]
                (indice[r.last] / base - 1).redondea(4)
            }
        }
        mapOf("id" to p.id, "valores" to valores, "desde" to desde, "vendido" to vendido)
    }
    return mapOf("anos" to tramos.map { fechas[it.first].take(4).toInt() }, "productos" to filas,
        "parcial" to tramos.map { it.first == 0 || it.last == fechas.lastIndex },
        "cartera" to tramos.map { (indices.cartera[it.last] / (indices.cartera.getOrNull(it.first - 1) ?: 100.0) - 1).redondea(4) })
}

private fun Calculo.dividendos(): Campos? {
    val porId = activos.associateBy { it.id }
    val cobros = entrada.movimientos.filter { it.tipo == "dividendo" && it.producto in porId }
        .sortedWith(compareBy({ it.fecha }, { it.producto }, { it.importe }))
    if (cobros.isEmpty()) return null
    fun List<Movimiento>.importe() = fold(0.0) { a, m -> a + m.importe }
    val anos = cobros.groupBy { iso(it.fecha).take(4).toInt() }.mapValues { it.value.importe() }
    val grupos = cobros.groupBy { it.producto }
    val ultimos = grupos.mapValues { it.value.filter { m -> m.fecha > eje.last - 365 }.importe() }
    val total = ultimos.values.suma { it }
    val base = ultimos.filterValues { it != 0.0 }.keys.suma { porId.getValue(it).valor }
    fun tasa(v: Double, b: Double?) = if (b == null || b == 0.0) null else (v / b).redondea(4)
    return mapOf("total" to anos.values.suma { it }.redondea(), "ultimos12" to total.redondea(),
        "rentabilidad" to tasa(total, base),
        "porAno" to (anos.keys.first()..fechas.last().take(4).toInt()).map { listOf(it.toString(), (anos[it] ?: 0.0).redondea()) },
        "productos" to grupos.entries.sortedByDescending { it.value.importe() }.map { (id, lista) ->
            val p = porId.getValue(id)
            val u = ultimos.getValue(id)
            mapOf("id" to id, "total" to lista.importe().redondea(), "ultimos12" to u.redondea(), "cobros" to lista.size,
                "ultimo" to iso(lista.last().fecha), "sobreValor" to tasa(u, p.valor), "sobreCoste" to tasa(u, p.aportado))
        })
}

private fun Calculo.comisiones(): Campos? {
    var base = 0.0
    val lineas = productos.filter { (it.cfg.ter ?: 0.0) != 0.0 && it.valor != 0.0 }.map { p ->
        base += p.valor
        mapOf("nombre" to p.cfg.corto, "ter" to p.cfg.ter, "valor" to p.valor, "anual" to (p.valor * p.cfg.ter!!).redondea())
    }
    if (lineas.isEmpty()) return null
    val anual = lineas.suma { it["anual"].numero()!! }.redondea()
    return mapOf("anual" to anual, "base" to base.redondea(), "terPonderado" to if (base == 0.0) null else (anual / base).redondea(4),
        "lineas" to lineas.map { it + ("ter" to it["ter"].numero()?.redondea(4)) })
}
