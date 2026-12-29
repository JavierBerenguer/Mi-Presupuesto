package com.mipatrimonio.app.domain.calc.motor

import kotlin.math.abs

@Suppress("UNCHECKED_CAST")
private fun Any?.mapa() = this as Campos
private fun Campos.filas(k: String) = (this[k] as? List<*>).orEmpty().map { it.mapa() }
private fun Campos.texto(k: String) = this[k]?.toString().orEmpty()
private fun Campos.num(k: String) = this[k].numero() ?: 0.0
private fun Campos.fecha() = dia(texto("fecha"))

private fun Campos.producto(): Producto {
    val nombre = texto("nombre")
    val id = texto("id")
    return Producto(id, nombre, texto("tipo"), this["corto"]?.toString() ?: nombre.limpio().ifEmpty { id }.take(24),
        this["fuente"]?.toString() ?: "manual", this["clase"]?.toString(), texto("entidad"),
        texto("moneda").ifEmpty { "EUR" }, texto("codigo"), texto("tipoDetalle"),
        this["cuentaApp"] == true, texto("cuentaAppId"), this["archivada"] == true,
        this["liquidez"] as? Boolean, this["ter"].numero(), this["largoPlazo"] != false, this["parte"].numero()?.toInt() ?: 10000,
        filterKeys { it in listOf("isin", "indice", "gestora", "politica", "mercado", "papel", "indiceDetalle") },
        this["expoManual"], this["exposicion"])
}

private fun Campos.entrada(series: List<Serie>): MotorEntrada {
    val cfg = getValue("cfg").mapa()
    fun datos(k: String) = getValue(k).mapa().mapValues { series[(it.value as Number).toInt()] }
    return MotorEntrada(dia(texto("hoy")), cfg.filas("productos").map { it.producto() },
        cfg.filas("movimientos").map { m ->
            Movimiento(m.texto("producto"), m.fecha(), m.texto("tipo"), m.num("unidades"), m.num("importe"),
                m.num("comision"), m.texto("cuenta_id"), m.texto("id"),
                m.texto("destino"), m.num("unidadesDestino"), m["total"] == true)
        },
        cfg.filas("valoraciones").map { Valoracion(it.texto("producto"), it.fecha(), it.num("valor"), it["aportado"].numero()) },
        cfg.filas("traspasosCartera").map { Envio(it.texto("producto"), it.fecha(), it.texto("desde"), it.texto("hasta"), it.num("unidades")) },
        Ajustes(cfg["hitos"], cfg["colchon"], cfg["objetivoReparto"], cfg["comparador"]),
        datos("precios"), datos("cambios"), datos("referencias"))
}

fun diferencias(ruta: String, web: Any?, app: Any?): List<String> = buildList { comparar(ruta, web, app) }

private fun MutableList<String>.comparar(ruta: String, web: Any?, app: Any?) {
    when {
        web is Map<*, *> && app is Map<*, *> -> {
            for (k in web.keys + app.keys) {
                when {
                    k !in web -> add("$ruta.$k web=<ausente> app=${app[k]}")
                    k !in app -> add("$ruta.$k web=${web[k]} app=<ausente>")
                    else -> comparar("$ruta.$k", web[k], app[k])
                }
            }
        }
        web is List<*> && app is List<*> -> {
            comparar("$ruta.longitud", web.size, app.size)
            for (i in 0 until minOf(web.size, app.size)) comparar("$ruta[$i]", web[i], app[i])
        }
        web is Number && app is Number -> {
            val a = web.toDouble()
            val b = app.toDouble()
            val tolerancia = maxOf(1e-9, 1e-9 * maxOf(abs(a), abs(b)))
            if (!a.isFinite() || !b.isFinite() || abs(a - b) > tolerancia)
                add("$ruta web=$web app=$app")
        }
        web != app -> add("$ruta web=$web app=$app")
    }
}

fun compararCasos(raiz: Campos, filtro: String?): List<String> {
    val series = raiz.filas("series").map { s -> s.entries.associate { dia(it.key) to (it.value as Number).toDouble() } }
    val errores = mutableListOf<String>()
    for (caso in raiz.filas("casos")) {
        val nombre = caso.texto("nombre")
        if (filtro == null || nombre.contains(filtro)) errores += diferencias(nombre, caso.getValue("resumen"), calcularResumen(caso.entrada(series)))
    }
    return errores
}
