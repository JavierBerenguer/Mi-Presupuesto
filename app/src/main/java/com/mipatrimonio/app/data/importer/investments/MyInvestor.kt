package com.mipatrimonio.app.data.importer.investments

import java.math.BigDecimal
import java.time.LocalDate

internal data class FondoMI(
    val pid: String, val ref: String, val isin: String, val lotes: List<Registro>, val precios: PreciosImportacion,
) {
    fun fechas(r: Registro?): List<String>? {
        if (r == null || r.str("origen") in listOf("", "ninguno")) return null
        val fechas = r["fechas"] as? List<*>
        return lotes.indices.map {
            val f = if (fechas == null) r["fecha"] else fechas.getOrNull(it)
            if (f == "estimar") "estimar" else leeFecha(f) ?: return null
        }
    }
}

private fun PreciosImportacion.valorExtracto(lotes: List<Lote>): Pair<BigDecimal?, Boolean> {
    val normales = lotes.mapNotNull { (fecha, coste, valor) ->
        val vl = get(fecha) ?: return@mapNotNull null
        if (vl.signum() <= 0 || coste.signum() <= 0 || valor.signum() <= 0) null
        else coste.entre(vl * valor)
    }
    var mejor = keys.maxOrNull()?.let { get(it) }
    var aciertos = 0
    var error = BigDecimal.ZERO
    for (dia in keys.sortedDescending()) {
        val vl = getValue(dia)
        var suma = BigDecimal.ZERO
        var n = 0
        for (ratio in normales) {
            val e = (ratio * vl - BigDecimal.ONE).abs()
            if (e < BigDecimal("0.005")) {
                suma += e
                n++
            }
        }
        if (n > aciertos || n == aciertos && suma < error) {
            mejor = vl
            aciertos = n
            error = suma
        }
    }
    return mejor?.takeIf { it.signum() > 0 } to (aciertos > 0)
}

internal suspend fun PlanImportacion.extracto(nombre: String, datos: ByteArray) {
    val isin = Regex("[A-Z]{2}[A-Z0-9]{9}[0-9]").find(nombre.uppercase())?.value
        ?: return error(nombre, "No encuentro el ISIN en el nombre del archivo. Descárgalo otra vez de MyInvestor sin cambiarle el nombre (lleva el ISIN del fondo).")
    val (lotes, reembolsos) = leerCsvMyInvestor(datos)
    if (lotes.isEmpty() && reembolsos.isEmpty()) return error(nombre, "No parece un extracto «Plusvalías y minusvalías» de MyInvestor, o está vacío.")
    val pid = resolver(nombre, isin, "", "fondo") ?: return
    val p = productos.getValue(pid)
    if (p["fuente"] == "manual") return error(nombre, "«${p.nombre()}» se valora a mano: el extracto de MyInvestor necesita un fondo con precio en internet.")
    val precios = serie(pid)
    val (vl, cuadran) = precios.valorExtracto(lotes)
    val inicio = precios.keys.minOrNull()?.let { LocalDate.parse(it).minusDays(7).toString() }
    val base = mapOf("fila" to nombre, "producto" to pid, "origen" to "myinvestor", "marcas" to emptyList<String>())
    val transferidos = mutableListOf<Registro>()
    var faltan = 0
    for ((fecha, coste, valor) in lotes) {
        val compra = precios[fecha]?.takeIf { it.signum() > 0 && coste.signum() > 0 }
        val normales = compra?.let { coste.entre(it) }
        val estimadas = vl?.takeIf { valor.signum() > 0 }?.let { valor.entre(it) }
        val transferido = estimadas != null && if (normales == null) inicio != null && fecha < inicio
            else cuadran && (normales.entre(estimadas) - BigDecimal.ONE).abs() > BigDecimal("0.02")
        if (normales == null && !transferido) faltan++
        val unidades = if (transferido) estimadas else normales ?: estimadas
        val nota = if (transferido) "MyInvestor · traspaso: participaciones estimadas con el valor de mercado" else "MyInvestor"
        val m = base + mapOf("tipo" to "compra", "fecha" to fecha, "importe" to coste,
            "unidades" to (unidades ?: BigDecimal.ZERO).red(6), "_traspaso" to transferido, "nota" to nota)
        pendientes += m
        if (transferido) transferidos += m
    }
    for ((fecha, importe) in reembolsos) {
        val ganancia = importe.signum() > 0
        val concepto = if (ganancia) "Plusvalía" else "Pérdida"
        pendientes += base + mapOf(
            "tipo" to if (ganancia) "venta" else "comision", "fecha" to fecha,
            "importe" to importe.abs(), "unidades" to BigDecimal.ZERO,
            "nota" to "$concepto de un reembolso (MyInvestor no da la fecha de venta)",
        )
    }
    if (faltan > 0) avisos += "$isin: $faltan compras sin valor liquidativo de ese día; sus unidades se han estimado con el valor del extracto."
    if (transferidos.isNotEmpty()) fondos += FondoMI(pid, referencias[pid] ?: pid, isin, transferidos, precios)
    sustituir += pid
}

internal suspend fun PlanImportacion.resolverTraspaso(f: FondoMI, r: Registro?, fechas: List<String>?): Registro {
    val previo = inicio.movimientos.firstOrNull { it["destino"] == f.pid && it["origen"] == "myinvestor" }
    val estado = mutableMapOf<String, Any?>("ref" to f.ref, "isin" to f.isin, "lotes" to f.lotes.size,
        "coste" to f.lotes.sumOf { it.num("importe") }.red(), "unidades" to f.lotes.sumOf { it.num("unidades") }.red(6),
        "sugerencia" to previo?.let { mapOf("origen" to it["producto"], "fecha" to if (it["fechaEstimada"] == true) "estimar" else it["fecha"]) },
        "detalle" to f.lotes.map { listOf(it["fecha"], it["importe"], it["unidades"]) },
        "respuesta" to r, "hecho" to false, "error" to null, "aviso" to null,
        "nombre" to productos.getValue(f.pid).nombre(),
        "origenes" to productos.values.filter { it["id"] != f.pid && it["tipo"] !in soloSaldo }
            .map { mapOf("id" to (referencias[it.str("id")] ?: it["id"]), "nombre" to it.nombre()) })
    if (fechas == null || r == null) return estado
    // La pantalla nombra los fondos nuevos por su referencia: su id cambia si se repite la vista previa.
    val origen = r.str("origen").let { ref -> referencias.entries.firstOrNull { it.value == ref }?.key ?: ref }
    val precios = if (origen in productos) serie(origen) else emptyMap()
    val avisos = linkedSetOf<String>()
    try {
        val grupos = f.lotes.zip(fechas).groupBy { (lote, dia) ->
            val estimada = dia == "estimar"
            val fecha = if (!estimada) dia else requireNotNull(estimar(precios, f.precios, lote)) {
                "No puedo estimar la fecha del traspaso del lote del ${lote.str("fecha").diaMes()} (${lote.num("importe").fmt()} €): faltan precios. Pon la fecha a mano."
            }
            fecha to estimada
        }
        val hechos = grupos.keys.sortedWith(compareBy({ it.first }, { it.second })).map { clave ->
            val (fecha, estimada) = clave
            if (estimada) avisos += "Fecha estimada: ${fecha.diaMes()}. Es el día en que más cuadran los precios de los dos fondos, pero puede no ser el bueno: compruébala en el historial de órdenes de MyInvestor."
            traspasar(origen, f, grupos.getValue(clave).map { it.first }, fecha, estimada, precios, avisos)
        }
        estado["hecho"] = true
        estado["fechas"] = hechos.map { it["fecha"] }
        estado["aviso"] = avisos.joinToString(" ").ifEmpty { null }
        for (m in hechos) {
            val marcas = mutableListOf("traspaso desde " + productos.getValue(origen)["nombre"])
            if (m["fechaEstimada"] == true) marcas += "fecha estimada"
            filas += m.fila() + mapOf("fila" to f.isin, "producto" to f.pid, "unidades" to m["unidadesDestino"],
                "marcas" to marcas, "estado" to "nuevo")
        }
    } catch (e: IllegalArgumentException) {
        estado["error"] = e.message
        for (m in f.lotes.sortedBy { it.str("fecha") }) {
            guardar(m)
            filas += m.fila() + mapOf("marcas" to listOf("traspaso"), "estado" to "nuevo")
        }
    }
    return estado
}

private fun estimar(origen: PreciosImportacion, destino: PreciosImportacion, lote: Registro): String? {
    val fecha = lote.str("fecha")
    val u = lote.num("importe").entre(origen.precio(fecha) ?: return null)
    if (u.signum() == 0 || lote.num("unidades").signum() == 0) return null
    return destino.keys.filter { it >= fecha }.sorted().mapNotNull { dia ->
        val vo = origen.precio(dia) ?: return@mapNotNull null
        dia to ((lote.num("unidades") * destino.getValue(dia)).entre(u * vo) - BigDecimal.ONE).abs()
    }.minByOrNull { it.second }?.first
}
