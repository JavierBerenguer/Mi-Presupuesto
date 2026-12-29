package com.mipatrimonio.app.domain.calc.motor

import kotlin.math.abs

private class Diario(val p: Posicion, val eje: IntRange) {
    private val n = p.serie.size
    private val invertido = DoubleArray(n)
    private val compras = DoubleArray(n)
    private val ventas = DoubleArray(n)
    private val rendimientos = DoubleArray(n)
    private val mercado = DoubleArray(n)
    private val nuevo = DoubleArray(n)
    val sinCuenta = DoubleArray(n)
    val sinMercado = DoubleArray(n)

    fun inversion(euros: Set<String>, manuales: List<Flujo>) {
        for (m in p.movs) {
            if (m.fecha !in eje) continue
            val i = m.fecha - eje.first
            val sin = m.cuenta !in euros
            val v = m.importe
            when (m.tipo) {
                "compra" -> {
                    compras[i] += v
                    invertido[i] += v
                    if (sin) sinCuenta[i] += v
                }
                "venta" -> {
                    ventas[i] += v
                    invertido[i] -= v
                    if (sin) sinCuenta[i] -= v
                }
                "traspaso_entrada" -> invertido[i] += v
                "traspaso_salida" -> invertido[i] -= v
                "dividendo" -> {
                    rendimientos[i] += v
                    if (sin) sinMercado[i] += v
                }
                "comision" -> if (sin) sinMercado[i] -= v
            }
        }
        for ((f, v) in manuales) {
            val i = f - eje.first
            invertido[i] += v
            sinCuenta[i] += v
            if (v > 0) compras[i] += v else ventas[i] -= v
        }
    }

    fun cuenta(entrada: MotorEntrada, euros: Set<String>, divisas: Set<String>) {
        val id = p.cfg.cuentaAppId
        val propios = mutableSetOf<String>()
        if (id in euros) for (m in entrada.movimientos) {
            if (m.fecha !in eje || m.cuenta != id || m.producto.substringBefore("__", "") != p.id.substringBefore("__", "")) continue
            val i = m.fecha - eje.first
            when (m.tipo) {
                "compra" -> {
                    invertido[i] -= m.importe
                    ventas[i] += m.importe
                }
                "venta" -> {
                    invertido[i] += m.importe
                    compras[i] += m.importe
                }
                "dividendo", "comision" -> {
                    mercado[i] += m.efecto(10000)
                    propios.add(m.id)
                }
            }
        }
        for (m in p.movs) {
            if (m.fecha !in eje || m.tipo !in listOf("dividendo", "comision")) continue
            val i = m.fecha - eje.first
            if (id.isEmpty() || (m.id !in propios && p.cfg.moneda.uppercase() == "EUR")) mercado[i] += m.efecto(10000)
            if (m.tipo == "dividendo" && (id.isEmpty() || m.cuenta.ifEmpty { id } !in divisas)) rendimientos[i] += m.importe
        }
    }

    fun acumular() {
        var visto = false
        var sumaNuevo = 0.0
        var sumaMercado = 0.0
        for (i in p.serie.indices) {
            val v = p.serie[i]
            if (!visto && v != null) {
                visto = true
                if (p.aportado == null) sumaNuevo += v - invertido[i] - mercado[i]
            }
            nuevo[i] = sumaNuevo.redondea()
            if (p.inversion) continue
            val cambio = p.cambios.getOrNull(i)
            val anterior = p.cambios.getOrNull(i - 1)
            if (cambio != null && anterior != null && anterior != 0.0 && cambio != 0.0)
                mercado[i] += (p.serie[i - 1] ?: 0.0) * (cambio / anterior - 1)
            sumaMercado += mercado[i]
            mercado[i] = sumaMercado.redondea()
        }
    }

    fun componente(r: IntRange): Componente? {
        fun DoubleArray.diferencia() = r.suma { this[it] - (getOrNull(it - 1) ?: 0.0) }.redondea()
        val a = p.serie.getOrNull(r.first - 1) ?: 0.0
        val b = p.serie[r.last] ?: 0.0
        val inv = r.suma { invertido[it] }.redondea()
        val alta = nuevo.diferencia()
        val mer = if (p.inversion) (b - a - inv - alta).redondea() else mercado.diferencia()
        val ahorro = if (p.inversion) 0.0 else (b - a - inv - mer - alta).redondea()
        val c = r.suma { compras[it] }.redondea()
        val v = r.suma { ventas[it] }.redondea()
        val cobros = r.suma { rendimientos[it] }.redondea()
        if (listOf(a, b, inv, alta, mer, ahorro, c, v, cobros).none { abs(it) > 0.004 }) return null
        return Componente(p.id, a, b, ahorro, mer, alta, if (p.inversion) c else 0.0, if (p.inversion) v else 0.0, cobros)
    }
}

private data class Componente(val id: String, val inicio: Double, val fin: Double, val ahorro: Double,
                              val mercado: Double, val nuevo: Double, val compras: Double, val ventas: Double,
                              val rendimientos: Double) {
    fun datos() = mapOf("id" to id, "inicio" to inicio, "fin" to fin, "ahorro" to ahorro,
        "mercado" to mercado, "nuevo" to nuevo, "compras" to compras, "ventas" to ventas)
}

internal fun Calculo.meses(indices: Indices, nombres: MutableMap<String, String>): List<Campos> {
    val cuentas = entrada.productos.filter { it.cuentaApp && it.cuentaAppId.isNotEmpty() }
    val (eur, div) = cuentas.partition { it.moneda.trim().uppercase() == "EUR" }
    val euros = eur.map { it.cuentaAppId }.toSet()
    val divisas = div.map { it.cuentaAppId }.toSet()
    val diarios = todos.map { p ->
        val d = Diario(p, eje)
        if (p.inversion) d.inversion(euros, indices.manuales.getValue(p))
        else if (p.cfg.tipo == "efectivo") d.cuenta(entrada, euros, divisas)
        d.acumular()
        d
    }
    val inv = diarios.filter { it.p.inversion }
    return periodos(7).map { r ->
        val filas = diarios.mapNotNull { it.componente(r) }.toMutableList()
        val fuera = -inv.flatMap { d -> r.map { d.sinCuenta[it] } }.suma { it }.redondea()
        val mer = inv.flatMap { d -> r.map { d.sinMercado[it] } }.suma { it }.redondea()
        if (abs(fuera) > 0.004 || abs(mer) > 0.004) {
            nombres["fuera_cuentas"] = "Fuera de tus cuentas"
            filas.add(Componente("fuera_cuentas", 0.0, 0.0, (-fuera - mer).redondea(), mer, 0.0, 0.0, 0.0, 0.0))
        }
        val base = indices.cartera[maxOf(0, r.first - 1)]
        mapOf("mes" to fechas[r.first].take(7), "inicio" to filas.suma { it.inicio }.redondea(),
            "fin" to filas.suma { it.fin }.redondea(), "ahorro" to filas.suma { it.ahorro }.redondea(),
            "mercado" to filas.suma { it.mercado }.redondea(), "nuevo" to filas.suma { it.nuevo }.redondea(),
            "compras" to filas.suma { it.compras }.redondea(), "ventas" to filas.suma { it.ventas }.redondea(),
            "rendimientos" to filas.suma { it.rendimientos }.redondea(),
            "rentabilidad" to if (base == 0.0) null else (indices.cartera[r.last] / base - 1).redondea(4),
            "componentes" to filas.map { it.datos() })
    }
}
