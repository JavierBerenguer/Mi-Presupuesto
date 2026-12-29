package com.mipatrimonio.app.domain.calc.motor

import java.lang.reflect.Modifier

private fun camposRenta(value: Any?): Any? = when (value) {
    null, is String, is Boolean -> value
    is Number -> value.toString().toBigDecimal().stripTrailingZeros()
    is Map<*, *> -> value.mapValues { camposRenta(it.value) }
    is List<*> -> value.map(::camposRenta)
    else -> value.javaClass.declaredFields.filterNot { Modifier.isStatic(it.modifiers) }.associate {
        it.isAccessible = true
        it.name to camposRenta(it.get(value))
    }
}

@Suppress("UNCHECKED_CAST")
fun compararRenta(casos: List<Campos>): List<String> = buildList {
    fun Campos.filas(k: String) = getValue(k) as List<Campos>
    fun Campos.str(k: String) = this[k]?.toString().orEmpty()
    fun Campos.num(k: String) = this[k].numero() ?: 0.0
    require(casos.isNotEmpty())
    for (caso in casos) {
        val entrada = MotorEntrada(dia(caso.str("hoy")), caso.filas("productos").map {
            Producto(it.str("id"), it.str("nombre"), it.str("tipo"), it.str("corto"),
                ficha = mapOf("isin" to it["isin"]), identificador = it.str("identificador"))
        }, caso.filas("movimientos").map {
            Movimiento(it.str("producto"), dia(it.str("fecha")), it.str("tipo"), it.num("unidades"),
                it.num("importe"), it.num("comision"), it.str("cuenta_id"), it.str("id"),
                it.str("destino"), it.num("unidadesDestino"), it["total"] == true, it.str("retencion").toBigDecimalOrNull())
        })
        for (prueba in caso.filas("informes")) {
            val nombre = "${caso["nombre"]}/${prueba["ano"]}"
            val informe = informeRenta(entrada, prueba["ano"] as String?)
            if (camposRenta(prueba["informe"]) != camposRenta(informe)) {
                val detalles = diferencias(nombre, prueba["informe"], camposRenta(informe))
                addAll(detalles.ifEmpty { listOf("$nombre diferencia numérica") })
            }
            val web = prueba.str("csv")
            val app = csvTexto(informe)
            if (web != app) add("$nombre CSV desde carácter ${web.commonPrefixWith(app).length}")
        }
    }
}
