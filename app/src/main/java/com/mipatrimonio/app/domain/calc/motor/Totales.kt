package com.mipatrimonio.app.domain.calc.motor

internal fun Calculo.serieTotal(): List<Double> {
    val extras = otros + deudas
    return fechas.indices.map { i ->
        var valor = productos.suma { it.serie[i] ?: 0.0 }
        for (p in extras) valor += p.serie[i] ?: 0.0
        valor.redondea()
    }
}

internal fun Calculo.comparables(lista: List<Posicion>, inversion: List<Double>): Campos {
    val comparables = lista.filter { it.enIndice && it.lotes.flujos.isNotEmpty() }
    val flujos = comparables.flatMap { it.flujos }.map { it.copy(fecha = minOf(it.fecha, eje.last)) }
        .sortedWith(compareBy({ it.fecha }, { it.importe }))
    val serie = fechas.indices.map { i -> comparables.suma { it.serie[i] ?: 0.0 }.redondea() }
    return buildMap {
        put("flujos", flujos.map { listOf(iso(it.fecha), it.importe) })
        if (serie.indices.any { serie[it] != inversion[it] }) put("serieComparable", serie)
    }
}

private fun Calculo.clases(cuentas: List<Posicion>, valor: Double): List<Campos> {
    val restar = mutableMapOf<String, Double>()
    val grupos = mutableMapOf<String, Double>()
    for (p in cuentas) {
        val k = p.clase.ifEmpty { "Otros" }.trim().lowercase()
        restar[k] = (restar[k] ?: 0.0) + p.valor
    }
    for (p in activos) {
        val k = p.clase.ifEmpty { "Otros" }
        grupos[k] = (grupos[k] ?: 0.0) + p.valor
    }
    return grupos.entries.sortedByDescending { it.value }.map { (k, v) ->
        val neto = (v.redondea() - (restar[k.trim().lowercase()] ?: 0.0)).redondea()
        mapOf("clase" to k, "valor" to neto, "peso" to if (valor == 0.0) 0.0 else neto / valor)
    }
}

internal fun Calculo.resumen(): Campos {
    val serie = serieTotal()
    val cuentas = activos.filter { it.id.startsWith("cuenta_app:") }
    val valor = (serie.last() - cuentas.suma { it.valor }).redondea()
    val inversion = serie.mapIndexed { i, v ->
        cuentas.fold(v) { s, p -> s - (p.serie[i] ?: 0.0) }.redondea()
    }
    val aportado = productos.suma { it.aportado ?: 0.0 }.redondea()
    var conocido = 0.0
    var valorTir = 0.0
    for (p in productos) {
        if (p.aportado != null) conocido += p.valor
        if (p.lotes.flujos.isNotEmpty()) valorTir += p.valor
    }
    val ganancia = (conocido - aportado).redondea()
    val tasa = tir(productos.flatMap { it.lotes.flujos } + Flujo(eje.last, valorTir))
    val indices = Indices(this)
    val generado = iso(entrada.hoy) + "T00:00:00+00:00"
    val total = mapOf("valor" to valor, "aportado" to aportado,
        "ganancia" to if (ganancia != 0.0) ganancia else valor - aportado,
        "rentabilidad" to if (aportado == 0.0) 0.0 else (ganancia / aportado).redondea(4),
        "tir" to tasa?.redondea(4), "realizado" to activos.suma { it.realizado }.redondea()) + comparables(productos, inversion)
    return buildMap {
        put("version", 1)
        put("generado", generado)
        put("moneda", "EUR")
        put("preciosActualizados", generado)
        put("serie", mapOf("fechas" to fechas, "inversion" to inversion))
        put("total", total)
        put("porClase", clases(cuentas, valor))
        put("productos", activos.filterNot { it.id.startsWith("cuenta_app:") }.map { it.resumen(valor) })
        if (indices.referencias.isNotEmpty()) put("comparacion", mapOf("version" to 2, "referencias" to indices.referencias))
        put("detalle", detalle(indices, serie, aportado))
        val grupos = carteras()
        if (grupos.size >= 2) put("carteras", grupos)
        put("avisos", avisos.map { it.limpio() })
    }
}
