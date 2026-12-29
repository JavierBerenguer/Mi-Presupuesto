package com.mipatrimonio.app.domain.calc.motor

import java.math.BigDecimal
import java.math.RoundingMode

internal class Posicion(val cfg: Producto, val movs: List<Movimiento>, val snaps: List<Valoracion>) {
    val id = cfg.id
    val lotes = Lotes()
    val inversion = cfg.tipo != "efectivo" && cfg.tipo != "deuda"
    val divisa = cfg.cuentaApp && cfg.moneda.trim().uppercase() != "EUR"
    private val etiquetas = tipos(cfg.tipo)
    val tipo = cfg.tipoDetalle.ifEmpty { etiquetas.first }
    val clase = cfg.clase ?: etiquetas.second
    val fuente = when (cfg.fuente) {
        "morningstar" -> "Morningstar"
        "yahoo" -> "Yahoo Finance"
        "coingecko" -> "CoinGecko"
        "manual" -> "Valor anotado a mano"
        else -> cfg.fuente
    }
    var cotiza = cfg.fuente != "manual"
    var precios: Serie = emptyMap()
    var fechaPrecio: Int? = null
    var serie: Curva = emptyList()
    var serieAp: Curva = emptyList()
    var nav: Curva = emptyList()
    var cambios: Curva = emptyList()
    var desde = 0
    var unidades = 0.0
    var precio: Double? = null
    var medio: Double? = null
    val valor get() = serie.lastOrNull() ?: 0.0
    var aportado: Double? = null
    var plusvalia: Double? = null
    var rentabilidad: Double? = null
    var tasa: Double? = null
    var realizado = 0.0
    var enIndice = false
    val flujos get() = lotes.flujos.map { it.copy(importe = it.importe.redondea()) }

    fun preparar(corte: Int, datos: Serie, avisos: MutableList<String>): Boolean {
        fun omitir(texto: String): Boolean {
            avisos.add("${cfg.corto}: $texto")
            return false
        }
        if (!inversion) return snaps.isNotEmpty() || omitir("todavía no tiene ningún saldo anotado.")
        val nombre = cfg.corto
        if (cotiza) {
            precios = datos
            val inicio = datos.keys.minOrNull()
            val huecos = movs.filter { it.tipo in listOf("compra", "venta") && it.unidades > 0 && it.neto > 0 &&
                (inicio == null || it.fecha < inicio) }.associate { it.fecha to it.neto / it.unidades }
            if (huecos.isNotEmpty() && (inicio != null || snaps.isEmpty())) {
                if (inicio != null) {
                    val fecha = iso(inicio).split("-").reversed().joinToString("/")
                    avisos.add("$nombre: $fuente no tiene precios antes del $fecha; hasta entonces lo valoro al precio de tus compras y ventas. Comprueba su código si no cuadra.")
                } else avisos.add("$nombre: no encuentro su precio en $fuente; lo valoro al precio de tus compras y ventas. Comprueba el identificador o anota su valor a mano.")
                precios = huecos + datos
            }
            if (precios.isEmpty()) {
                if (snaps.isEmpty()) return omitir("no encuentro su precio en $fuente. Comprueba el identificador o mete su valor a mano.")
                avisos.add("$nombre: no encuentro su precio en $fuente; uso los valores que has anotado a mano.")
                cotiza = false
            }
        }
        if (cotiza) {
            if (lotes.eventos.isEmpty()) return omitir("no tiene compras anotadas, lo dejo fuera.")
            fechaPrecio = precios.keys.filter { it in (corte - 3650)..corte }.maxOrNull()
            fechaPrecio?.let { if (corte - it > 7) avisos.add("$nombre: el último precio que tengo es del ${iso(it)}.") }
        } else if (snaps.isEmpty()) {
            if (movs.any { it.tipo == "compra" }) avisos.add("$nombre: lo valoro a su precio de compra hasta que anotes su valor")
            else if (movs.none { it.tipo == "traspaso_entrada" }) return omitir("todavía no tiene ningún valor anotado.")
        }
        return true
    }

    fun metricas(corte: Int) {
        realizado = lotes.realizado.redondea()
        val ap = aportado
        if (ap == null || ap <= 0) {
            aportado = null
            return
        }
        aportado = ap.redondea()
        plusvalia = (valor - ap).redondea()
        rentabilidad = ((valor - ap) / ap).redondea(4)
        tasa = tir(lotes.flujos + Flujo(corte, valor))?.redondea(4)
    }

    fun resumen(total: Double): Campos = buildMap {
        put("id", id)
        put("nombre", cfg.nombre.ifEmpty { cfg.corto })
        put("tipo", tipo)
        put("valor", valor)
        put("aportado", aportado ?: 0.0)
        put("ganancia", plusvalia?.takeIf { it != 0.0 } ?: (valor - (aportado ?: 0.0)))
        put("rentabilidad", rentabilidad ?: 0.0)
        put("tir", tasa)
        put("unidades", unidades)
        put("precio", precio)
        put("peso", if (total == 0.0) 0.0 else valor / total)
        composicion()?.let { put("reparto", it) }
    }
}

fun claseDeTipo(tipo: String) = tipos(tipo).second

private fun tipos(tipo: String) = when (tipo) {
    "fondo" -> "Fondo de inversión" to "Fondos"
    "etf" -> "ETF" to "Renta variable"
    "accion" -> "Acción" to "Renta variable"
    "cripto" -> "Criptomoneda" to "Criptoactivos"
    "commodity" -> "Materia prima" to "Materias primas"
    "bono" -> "Bono" to "Renta fija"
    "pension" -> "Plan de pensiones" to "Jubilación"
    "efectivo" -> "Cuenta / efectivo" to "Efectivo"
    "inmueble" -> "Inmueble" to "Inmuebles"
    "deuda" -> "Deuda / préstamo" to "Deudas"
    "p2p" -> "Préstamos P2P / crowdfunding" to "P2P y crowdfunding"
    "private_equity" -> "Private equity" to "Private equity"
    else -> "Otro" to "Otros"
}

internal fun Movimiento.efecto(parte: Int): Double {
    val v = when (tipo) {
        "venta", "dividendo" -> importe
        "compra", "comision" -> -importe
        else -> 0.0
    }
    if (parte == 10000) return v
    return (BigDecimal.valueOf(v) * parte.toBigDecimal()).movePointLeft(4).setScale(2, RoundingMode.HALF_UP).toDouble()
}

internal fun Posicion.saldo(e: MotorEntrada, eje: IntRange, avisos: MutableList<String>): Boolean {
    val moneda = cfg.moneda
    if (divisa) {
        val datos = e.cambios[moneda.uppercase()].orEmpty()
        val fecha = datos.keys.filter { it <= eje.last }.maxOrNull()
        if (fecha == null) {
            avisos.add("${cfg.corto}: no hay cambio de $moneda a EUR para valorar la cuenta.")
            return false
        }
        if (eje.last - fecha > 5) avisos.add("${cfg.corto}: el último cambio de $moneda a EUR es del ${iso(fecha)}.")
        cambios = datos.rellenar(eje)
    }
    val ops = if (!cfg.cuentaApp || divisa || cfg.cuentaAppId.isEmpty()) emptyList() else
        e.movimientos.filter { it.cuenta == cfg.cuentaAppId && it.producto.substringBefore("__", "") == id.substringBefore("__", "") }
            .sortedWith(compareBy({ it.fecha }, { it.id }))
    val efectos = mutableMapOf<Int, Double>()
    for (m in ops) efectos[m.fecha] = (efectos[m.fecha] ?: 0.0) + m.efecto(cfg.parte)
    val primero = snaps.first()
    val anteriores = ops.takeWhile { it.fecha <= primero.fecha }
    desde = anteriores.firstOrNull()?.fecha ?: primero.fecha
    var v = primero.valor - anteriores.suma { it.efecto(cfg.parte) }
    if (anteriores.isNotEmpty() && v < 0)
        avisos.add("${cfg.corto}: su saldo reconstruido antes del ${iso(primero.fecha)} es negativo; revisa sus operaciones si no tenías descubierto")
    val valores = snaps.associate { it.fecha to it.valor }
    val signo = if (cfg.tipo == "deuda") -1 else 1
    serie = eje.map { f ->
        if (f < desde) return@map null
        v = valores[f] ?: (v + (efectos[f] ?: 0.0))
        val cambio = if (divisa) cambios[f - eje.first] ?: return@map null else 1.0
        (signo * v * cambio).redondea()
    }
    if (signo > 0) alquiler(eje.last)?.let { realizado = (it.getValue("cobrado") - it.getValue("gastos")).redondea() }
    return true
}

internal fun Posicion.alquiler(corte: Int): Map<String, Double>? {
    val datos = mutableMapOf("cobrado" to 0.0, "gastos" to 0.0, "cobrado12" to 0.0, "gastos12" to 0.0)
    var hay = false
    for (m in movs) {
        val k = when (m.tipo) {
            "dividendo" -> "cobrado"
            "comision" -> "gastos"
            else -> continue
        }
        hay = true
        datos[k] = datos.getValue(k) + m.importe
        if (m.fecha > corte - 365) datos[k + "12"] = datos.getValue(k + "12") + m.importe
    }
    return if (hay) datos.mapValues { it.value.redondea() } else null
}
