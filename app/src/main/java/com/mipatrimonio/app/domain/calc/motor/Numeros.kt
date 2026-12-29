package com.mipatrimonio.app.domain.calc.motor

import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.abs
import kotlin.math.pow

internal fun Double.redondea(n: Int = 2) =
    if (this == 0.0) this else BigDecimal(this).setScale(n, RoundingMode.HALF_EVEN).toDouble()

internal inline fun <T> Iterable<T>.suma(valor: (T) -> Double): Double {
    var total = 0.0
    var error = 0.0
    for (x in this) {
        val v = valor(x)
        val nuevo = total + v
        error += if (abs(total) >= abs(v)) (total - nuevo) + v else (v - nuevo) + total
        total = nuevo
    }
    return total + error
}

internal data class Flujo(val fecha: Int, val importe: Double)

internal fun tir(flujos: List<Flujo>): Double? {
    val lista = flujos.filter { it.importe != 0.0 }
    if (lista.none { it.importe > 0 } || lista.none { it.importe < 0 }) return null
    val inicio = lista.minOf { it.fecha }
    if (lista.all { it.fecha == inicio }) return null   // todo el mismo día: aún no hay tasa que calcular
    fun van(tasa: Double): Double {
        var s = 0.0
        for (f in lista) s += f.importe / (1 + tasa).pow((f.fecha - inicio) / 365.0)
        return s
    }
    var bajo = -0.9999
    var alto = 10.0
    var vb = van(bajo)
    val va = van(alto)
    if (!vb.isFinite() || !va.isFinite() || vb * va > 0) return null
    repeat(200) {
        val medio = (bajo + alto) / 2
        val v = van(medio)
        if (abs(v) < 1e-7) return medio
        if (vb * v <= 0) alto = medio else {
            bajo = medio
            vb = v
        }
    }
    return (bajo + alto) / 2
}
