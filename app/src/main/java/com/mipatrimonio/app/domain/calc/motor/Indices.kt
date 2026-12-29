package com.mipatrimonio.app.domain.calc.motor

import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sqrt

internal fun indiceTwr(valores: Curva, flujos: DoubleArray): List<Double> {
    var anterior = 0.0
    var nivel = 100.0
    return valores.mapIndexed { i, v ->
        if (v != null) {
            if (anterior <= 1) {
                if (flujos[i] > 0) nivel *= maxOf(v / flujos[i], 0.05)
            } else nivel *= 1 + maxOf((v - flujos[i]) / anterior - 1, -0.95)
            anterior = v
        }
        nivel
    }
}

internal class Indices(private val c: Calculo, soloPosiciones: Boolean = false) {
    private val n = c.fechas.size
    private val diario = DoubleArray(n)
    val flujos = c.productos.associateWith { DoubleArray(n) }
    val manuales = c.productos.associateWith { mutableListOf<Flujo>() }
    val cartera: List<Double>
    val referencias = mutableListOf<Campos>()
    val fichas = mutableListOf<Campos>()
    val riesgo = mutableListOf<Campos>()
    var tuTir: Double? = null

    init {
        for (p in c.productos) {
            val flujo = flujos.getValue(p)
            for ((f, v) in p.lotes.flujos) if (f in c.eje) {
                diario[f - c.eje.first] -= v
                flujo[f - c.eje.first] -= v
            }
            p.enIndice = p.movs.any { it.tipo == "compra" || it.tipo == "traspaso_entrada" }
        }
        for (p in c.productos) if (!p.cotiza && !p.enIndice) {
            val puntos = p.snaps.filter { it.aportado != null }
            if (puntos.zipWithNext().any { (a, b) -> abs(b.aportado!! - a.aportado!!) > 0.004 }) {
                var anterior = 0.0
                for (s in puntos) {
                    val delta = s.aportado!! - anterior
                    anterior = s.aportado
                    if (s.fecha !in c.eje || abs(delta) <= 0.004) continue
                    if (delta > 0) p.enIndice = true
                    val i = s.fecha - c.eje.first
                    flujos.getValue(p)[i] += delta
                    diario[i] += delta
                    manuales.getValue(p).add(Flujo(s.fecha, delta))
                }
            }
            if (!p.enIndice) c.avisos.add("${p.cfg.corto}: no entra en la rentabilidad de la cartera porque no tiene ninguna entrada de dinero ni aportado conocido")
        }
        val inv = c.productos.filter { it.enIndice }
        val valores = List(n) { i -> inv.fold(0.0) { a, p -> a + (p.serie[i] ?: 0.0) } }
        val indice = indiceTwr(valores, DoubleArray(n) { i -> inv.suma { flujos.getValue(it)[i] } })
        val factor = 100.0 / indice.first()
        cartera = indice.map { it * factor }
        if (!soloPosiciones) {
            comparar()
            referencias()
        }
    }

    private fun porPesos(datos: Any?): Curva? {
        val pesos = (datos as? Map<*, *>)?.values?.map { it.numero() ?: return null } ?: return null
        val total = pesos.suma { it }
        if (total == 0.0) return null
        val precios = datos.keys.map { id -> c.productos.find { it.id == id }?.nav?.takeIf { it.isNotEmpty() } ?: return null }
        val inicio = (0 until n).firstOrNull { i -> precios.all { (it[i] ?: 0.0) != 0.0 } } ?: return null
        val ultimos = DoubleArray(precios.size)
        return List(n) { i ->
            if (i < inicio) return@List null
            var s = 0.0
            for (k in pesos.indices) {
                val v = precios[k][i] ?: 0.0
                if (v != 0.0) ultimos[k] = v
                s += (pesos[k] / total) * ultimos[k] / precios[k][inicio]!!
            }
            (s * 100).redondea(4)
        }
    }

    private fun metricas(idx: Curva, rf: Double? = null): Campos? {
        val puntos = idx.indices.filter { (idx[it] ?: 0.0) != 0.0 }
        if (puntos.size < 30) return null
        val a = puntos.first()
        val b = puntos.last()
        val anos = (b - a) / 365.25
        val ratio = idx[b]!! / idx[a]!!
        val cagr = if (anos > 0.15) ratio.pow(1 / anos) - 1 else null
        val diarios = mutableListOf<Double>()
        var anterior = 0.0
        var pico = 0.0
        var caida = 0.0
        for (i in puntos) {
            val v = idx[i]!!
            pico = maxOf(pico, v)
            caida = minOf(caida, v / pico - 1)
            if (Math.floorMod(c.eje.first + i + 3, 7) >= 5) continue
            if (anterior != 0.0) diarios.add(v / anterior - 1)
            anterior = v
        }
        val vol = if (diarios.size > 20) {
            val media = diarios.suma { it } / diarios.size
            sqrt(diarios.suma { (it - media).pow(2) } / (diarios.size - 1)) * sqrt(252.0)
        } else null
        return mapOf("rentTotal" to (ratio - 1).redondea(4), "cagr" to cagr?.redondea(4),
            "vol" to vol?.redondea(4), "maxDD" to caida.redondea(4),
            "sharpe" to if (rf != null && cagr != null && vol != null && vol != 0.0) ((cagr - rf) / vol).redondea(4) else null,
            "desde" to c.fechas[a], "hasta" to c.fechas[b])
    }

    private fun comparar() {
        val monetario = c.productos.find { it.nav.isNotEmpty() && "${it.tipo} ${it.clase} ${it.cfg.nombre}".contains("monetari", true) }
        val rf = monetario?.let { porPesos(mapOf(it.id to 1)) }?.let { metricas(it)?.get("cagr").numero() }
        for (fila in (c.entrada.ajustes.comparador as? List<*>).orEmpty()) {
            if (fila !is Map<*, *>) continue
            val real = fila["real"] == true
            val idx = if (real) cartera else porPesos(fila["pesos"])
            if (idx == null) {
                c.avisos.add("Comparador: no puedo construir '${fila["nombre"] ?: "None"}'.")
                continue
            }
            val datos = metricas(idx, rf) ?: continue
            riesgo.add(datos + mapOf("real" to real, "nombre" to fila["nombre"]?.toString()?.limpio()))
        }
    }

    private fun referencias() {
        val conFlujos = c.productos.filter { it.lotes.flujos.isNotEmpty() }
        if (conFlujos.isEmpty() || diario.all { it == 0.0 }) return
        val flujos = diario.indices.filter { diario[it] != 0.0 }.map { Flujo(c.eje.first + it, -diario[it]) }
        fun tasa(valor: Double) = tir(flujos + Flujo(c.eje.last, valor.redondea()))?.redondea(4)
        fun agregar(id: String, nombre: String, detalle: String, vararg piezas: Pair<String, Double>) {
            val precios = piezas.map { c.entrada.referencias[it.first].orEmpty().rellenar(c.eje) }
            val primeros = precios.map { serie -> serie.firstOrNull { (it ?: 0.0) != 0.0 } ?: return }
            val unidades = DoubleArray(piezas.size)
            var anterior = primeros
            var antes = false
            var nivel = 100.0
            val indice = List(n) { i ->
                val hoy = precios.mapIndexed { k, s -> s[i]?.takeIf { it != 0.0 } ?: primeros[k] }
                if (i > 0) nivel *= piezas.indices.suma { piezas[it].second * hoy[it] / anterior[it] }
                anterior = hoy
                if (diario[i] != 0.0) {
                    if (precios.any { it[i] == null }) antes = true
                    for (k in piezas.indices) unidades[k] += diario[i] * piezas[k].second / hoy[k]
                }
                nivel.redondea(4)
            }
            val ref = mapOf("id" to id, "nombre" to nombre)
            referencias.add(ref + ("indice" to indice))
            fichas.add(ref + mapOf("detalle" to detalle, "tir" to tasa(piezas.indices.suma { unidades[it] * anterior[it] }),
                "aviso" to if (antes) "Tienes aportaciones anteriores a los precios de esta referencia: para esas se usa su primer precio conocido." else null))
        }
        agregar("mundo", "MSCI World", "ETF iShares Core MSCI World (IWDA), en euros: unas 1 400 empresas de 23 países desarrollados.", MUNDO to 1.0)
        agregar("sp500", "S&P 500", "ETF iShares Core S&P 500 (SXR8), en euros: las 500 mayores empresas de EE. UU.", SP500 to 1.0)
        agregar("6040", "Cartera 60/40", "60 % MSCI World (IWDA) y 40 % bonos globales cubiertos a euros (EUNA), sin rebalancear.", MUNDO to 0.6, BONOS to 0.4)
        agregar("sinriesgo", "Sin riesgo", "ETF monetario del euro (XEON): lo que da el dinero aparcado, sin sustos.", MONETARIO to 1.0)
        if (referencias.isNotEmpty()) tuTir = tasa(conFlujos.suma { it.valor })
    }
}

private const val MUNDO = "IWDA.AS"
private const val SP500 = "SXR8.DE"
private const val BONOS = "EUNA.DE"
private const val MONETARIO = "XEON.DE"

/** Lo que hay que descargar para comparar la cartera. */
val REFERENCIAS = listOf(MUNDO, SP500, BONOS, MONETARIO)
