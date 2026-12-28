package com.mipatrimonio.app.domain.calc.motor

import kotlin.math.abs
import kotlin.math.floor

/** Los grupos «por tipo», en el orden en que se enseñan. */
val TIPOS_REPARTO = listOf(
    "Renta variable", "Renta fija", "Mixtos", "Monetario", "Efectivo", "Criptoactivos", "Materias primas", "Inmuebles",
    "P2P y crowdfunding", "Private equity", "Planes de pensiones", "Otros")

/** Un producto o una cuenta con valor, para elegir qué entra en el reparto objetivo. */
data class CandidatoReparto(val id: String, val nombre: String, val tipo: String, val valor: Double, private val siempre: Boolean?) {
    fun grupo(porProducto: Boolean) = if (porProducto) nombre else tipo

    /** Lo invertido a largo plazo cuenta; las cuentas, solo si su grupo tiene un % o si se pide contarlo todo. */
    fun cuentaPorDefecto(porProducto: Boolean, conPeso: Set<String>, conEfectivo: Boolean) = conEfectivo ||
        (!porProducto && "Efectivo" in conPeso) || (siempre ?: (grupo(porProducto) in conPeso))
}

private fun Posicion.candidato() =
    CandidatoReparto(id, nombre, tipoReparto(), valor, if (inversion) cfg.largoPlazo else null)

fun candidatosReparto(entrada: MotorEntrada): List<CandidatoReparto> =
    entrada.calcular()?.activos.orEmpty().filter { it.valor > 0 }.map { it.candidato() }

internal fun tipoTexto(texto: String): String? {
    val reglas = listOf(
        "monetari|money market|liquidez" to "Monetario",
        "mixt|allocation|multiactivo" to "Mixtos",
        "^rf\\b|renta fija|bond|bonos|fixed income|deuda" to "Renta fija",
        "private[ _]equity" to "Private equity",
        "^rv\\b|renta variable|equity|acciones|bolsa|stock" to "Renta variable",
        "inmobiliari|property|real estate|inmueble" to "Inmuebles",
        "commodit|materias primas|metales|oro\\b|gold" to "Materias primas",
        "cripto|crypto" to "Criptoactivos",
        "efectivo|^cuentas?\\b" to "Efectivo",
        "p2p|crowdfunding" to "P2P y crowdfunding",
        "jubilaci|pensi" to "Planes de pensiones"
    )
    if (texto in TIPOS_REPARTO) return texto
    return reglas.find { Regex(it.first, RegexOption.IGNORE_CASE).containsMatchIn(texto) }?.second
}

private fun Posicion.tipoReparto() = when (cfg.tipo) {
    "cripto" -> "Criptoactivos"
    "efectivo" -> "Efectivo"
    "inmueble" -> "Inmuebles"
    "p2p" -> "P2P y crowdfunding"
    "commodity" -> "Materias primas"
    "bono" -> "Renta fija"
    "accion" -> "Renta variable"
    "private_equity" -> "Private equity"
    else -> tipoTexto(clase) ?: tipoTexto(tipo) ?: when (cfg.tipo) {
        "etf" -> "Renta variable"
        "pension" -> "Planes de pensiones"
        else -> "Otros"
    }
}

private data class Grupo(val nombre: String, val objetivo: Double, var valor: Double = 0.0,
                         val productos: MutableList<String> = mutableListOf())

internal fun Calculo.reparto(): Campos? {
    val o = entrada.ajustes.objetivoReparto as? Map<*, *> ?: return null
    val originales = o["pesos"] as? Map<*, *> ?: return null
    if (originales.isEmpty()) return null
    val producto = o["por"] == "producto"
    val pesos = mutableMapOf<String, Double>()
    for ((k, v) in originales) {
        if (v !is Number || !v.toDouble().isFinite()) continue
        val nombre = k.toString().limpio()
        if (producto) pesos[nombre] = v.toDouble() else {
            val tipo = tipoTexto(nombre) ?: "Otros"
            val centimos = ((pesos[tipo] ?: 0.0) + v.toDouble()) * 100
            val entero = floor(centimos)
            pesos[tipo] = (entero + if (centimos - entero >= 0.5) 1 else 0) / 100
        }
    }
    val conPeso = pesos.filterValues { it > 0 }.keys
    val cuenta = o["cuenta"] as? Map<*, *>
    val grupos = mutableMapOf<String, Grupo>()
    fun grupo(k: String) = grupos.getOrPut(k) { Grupo(k, pesos[k] ?: 0.0) }
    val fuera = mutableListOf<String>()
    for (p in activos) {
        if (p.valor <= 0) continue
        val candidato = p.candidato()
        val k = candidato.grupo(producto)
        val incluir = cuenta?.get(p.id) as? Boolean ?: candidato.cuentaPorDefecto(producto, conPeso, o["conEfectivo"] == true)
        if (incluir) {
            grupo(k).valor += p.valor
            grupo(k).productos.add(p.nombre)
        } else fuera.add(p.nombre)
    }
    pesos.keys.forEach { grupo(it) }
    val total = grupos.values.suma { it.valor }
    val vigilar = o["vigilar"].numero()?.takeIf { it.isFinite() && it != 0.0 } ?: 3.0
    val rebalancear = o["rebalancear"].numero()?.takeIf { it.isFinite() && it != 0.0 } ?: 5.0
    val filas = grupos.values.sortedWith(compareByDescending<Grupo> { it.objetivo }.thenByDescending { it.valor }).map {
        val ahora = if (total == 0.0) 0.0 else it.valor / total * 100
        val d = ahora - it.objetivo
        val estado = when {
            abs(d) <= vigilar -> "ok"
            abs(d) <= rebalancear -> "vigilar"
            else -> "rebalancear"
        }
        mapOf("valor" to it.valor.redondea(), "ahora" to ahora.redondea(4), "objetivo" to it.objetivo.redondea(4),
            "desviacion" to d.redondea(4), "nombre" to it.nombre, "estado" to estado, "productos" to it.productos)
    }
    return mapOf("por" to if (producto) "producto" else "clase", "total" to total.redondea(),
        "vigilar" to vigilar.redondea(4), "rebalancear" to rebalancear.redondea(4), "filas" to filas, "fuera" to fuera)
}
