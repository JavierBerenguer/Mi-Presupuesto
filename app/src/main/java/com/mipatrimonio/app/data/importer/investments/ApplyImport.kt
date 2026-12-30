package com.mipatrimonio.app.data.importer.investments

import com.mipatrimonio.app.data.sync.ESTIMATED_UNITS
import java.math.BigDecimal
import java.time.LocalDate
import com.mipatrimonio.app.domain.calc.motor.orden

internal val ordenImportacion = compareBy<Registro>({ it.str("fecha") }, {
    orden(if (it["tipo"] == "traspaso") "traspaso_salida" else it.str("tipo"))
})

/** Dividendos y comisiones se guardan sin unidades, aunque el archivo las traiga. */
private val sinUnidades = setOf("dividendo", "comision")

private fun Registro.firma() = listOf(this["producto"], this["fecha"], this["tipo"],
    (if (this["tipo"] in sinUnidades) BigDecimal.ZERO else num("unidades")).red(4), num("importe").red())

internal suspend fun PlanImportacion.aplicar(respuestas: Map<String, Registro>): ResultadoImportacion {
    movimientos.removeAll {
        (it["origen"] == "myinvestor" && (it["producto"] in sustituir || it["destino"] in sustituir)) ||
            (it["origen"] == "myinvestor-traspaso" && it["paraTraspaso"] in sustituir)
    }
    val sustituidos = inicio.movimientos.size - movimientos.size
    val firmas = movimientos.mapTo(mutableSetOf()) { it.firma() }
    val anotadas = movimientos.filter { it["tipo"] == "compra" }.mapTo(mutableSetOf()) { it["id"] }
    val delArchivo = pendientes.mapTo(mutableSetOf()) { it.firma() }
    val fechas = fondos.associateWith { it.fechas(respuestas[it.ref]) }
    val apartar = fechas.filterValues { it != null }.keys.map { it.pid }.toSet()
    for (m in pendientes.sortedWith(ordenImportacion)) {
        if (m["_traspaso"] == true && m["producto"] in apartar) continue
        val estado = emparejar(m, anotadas, delArchivo) ?: if (m.firma() in firmas) "repetido" else try {
            val guardado = guardar(m)
            if (m["tipo"] == "traspaso") firmas += guardado.firma()
            "nuevo"
        } catch (e: IllegalArgumentException) {
            error(m["fila"], e.message.orEmpty())
            "error"
        }
        filas += m.fila() + mapOf("cuenta" to m["cuenta"], "estado" to estado)
    }
    val traspasos = fondos.map { fondo -> resolverTraspaso(fondo, respuestas[fondo.ref], fechas[fondo]) }
    val valores = inicio.valoraciones.associateBy { it["producto"] to it["fecha"] }.toMutableMap()
    for (s in saldos) {
        val fecha = s.str("fecha")
        val fallo = errorFecha(fecha)
        if (fallo != null) {
            error(s["fila"], fallo)
            continue
        }
        val clave = s["producto"] to s["fecha"]
        valores[clave] = (valores[clave] ?: mapOf("id" to id(), "producto" to s["producto"], "fecha" to fecha)) +
            ("valor" to s["importe"])
        filas += s.fila() + mapOf("estado" to "nuevo", "marcas" to emptyList<String>())
    }
    val cartera = CarteraImportacion(productos.values.toList(), movimientos.sortedBy { it.str("fecha") },
        valores.values.sortedWith(compareBy({ it.str("producto") }, { it.str("fecha") })))
    val nuevas = filas.filter { it["estado"] == "nuevo" }
    val informe = mapOf("añadidos" to nuevas.count { it["tipo"] != "saldo" },
        "repetidos" to filas.count { it["estado"] == "repetido" }, "saldos" to nuevas.count { it["tipo"] == "saldo" },
        "sustituidos" to sustituidos, "completados" to filas.count { it["estado"] == "completado" },
        "errores" to errores.sortedWith(compareBy({ it["fila"] is String }, { it.str("fila").padStart(6, '0') })),
        "avisos" to avisos,
        "productosNuevos" to nuevos, "traspasosMyInvestor" to traspasos,
        "filas" to filas.sortedByDescending { it.str("fecha") }.map {
            it + ("productoNombre" to productos.getValue(it.str("producto")).nombre())
        })
    return ResultadoImportacion(cartera, informe)
}

/** Las del móvil: el archivo puede calcular sus unidades con otro precio al volver a importarlo. */
private val anotadasAMano = setOf("movil", "notificacion")
private val margenUnidades = BigDecimal("0.02")

/**
 * Una compra que ya estaba anotada es la misma aunque sus unidades no coincidan: si no las tenía (un aviso del banco)
 * o se estimaron con el cierre, recibe las del archivo. Cada una de [anotadas] se empareja una sola vez, y la que coincide exactamente con otra fila
 * [delArchivo] se deja para ella.
 */
private fun PlanImportacion.emparejar(m: Registro, anotadas: MutableSet<Any?>, delArchivo: Set<Any?>): String? {
    if (m["tipo"] != "compra") return null
    val sinUnidades = m + ("unidades" to null)
    val iguales = movimientos.indices.filter {
        movimientos[it]["id"] in anotadas && (movimientos[it] + ("unidades" to null)).firma() == sinUnidades.firma()
    }
    val unidades = m.num("unidades")
    fun distancia(i: Int) = (movimientos[i].num("unidades") - unidades).abs()
    val i = iguales.filter { i ->
        val guardadas = movimientos[i].num("unidades")
        guardadas.signum() == 0 || movimientos[i].firma() == m.firma() ||
            movimientos[i].firma() !in delArchivo && (movimientos[i]["unidadesEstimadas"] == true ||
                movimientos[i]["origen"] in anotadasAMano && distancia(i) <= guardadas * margenUnidades)
    }.minByOrNull(::distancia) ?: return null
    anotadas -= movimientos[i]["id"]
    val previa = movimientos[i]
    if (unidades.signum() <= 0 || previa.num("unidades").signum() != 0 && previa["unidadesEstimadas"] != true) return "repetido"
    movimientos[i] = previa - ESTIMATED_UNITS + ("unidades" to unidades.red(8))
    return "completado"
}

internal fun Registro.fila() = listOf("fila", "fecha", "producto", "tipo", "unidades", "importe", "marcas")
    .associateWith { this[it] }

private fun PlanImportacion.errorFecha(fecha: String): String? {
    val d = LocalDate.parse(fecha)
    return when {
        d > hoy -> "La fecha ${fecha.diaMes()} es futura."
        d.year !in 1950..2100 -> "La fecha ${fecha.diaMes()} parece un error."
        else -> null
    }
}

private fun PlanImportacion.disponible(pid: String, fecha: String): BigDecimal {
    var uds = BigDecimal.ZERO
    for (m in movimientos.filter { it.str("fecha") <= fecha && (it["producto"] == pid || it["destino"] == pid) }
        .sortedWith(ordenImportacion)) {
        if (m["destino"] == pid) uds += m.num("unidadesDestino")
        else when (m["tipo"]) {
            "ajuste" -> uds = m.num("unidades")
            "compra" -> uds += m.num("unidades")
            "venta", "traspaso" -> uds -= m.num("unidades")
        }
    }
    return uds
}

internal fun PlanImportacion.guardar(m: Registro): Registro {
    val pid = m.str("producto")
    val p = productos.getValue(pid)
    val nombre = p.nombre()
    val tipo = m.str("tipo")
    val fecha = m.str("fecha")
    val traspaso = tipo == "traspaso"
    val cotiza = p["fuente"] != "manual" || p["tipo"] == "private_equity"
    val destino = productos[m["destino"]]
    val fallos = mutableListOf<String>()
    when {
        traspaso -> for (producto in listOfNotNull(p, destino)) {
            if (producto["tipo"] in soloSaldo) fallos += "«${producto.nombre()}» es una cuenta o una deuda: no se puede traspasar. Un traspaso es entre fondos, planes de pensiones u otros productos de inversión."
            if (producto["tipo"] == "private_equity") fallos += "Private equity no admite traspasos."
        }
        tipo == "ajuste" -> if (p["fuente"] == "manual") fallos += "«$nombre» se valora a mano: no tiene unidades que cuadrar."
        p["tipo"] == "efectivo" && tipo != "dividendo" -> fallos += "«$nombre» es una cuenta: se sigue con saldos. Como operación solo se le pueden anotar los intereses que te paga."
        p["tipo"] == "deuda" -> fallos += "«$nombre» se sigue con saldos, no con operaciones."
    }
    errorFecha(fecha)?.let { fallos += it }
    val importe = m.num("importe")
    var u = if (tipo in sinUnidades) BigDecimal.ZERO else m.num("unidades")
    if (tipo == "ajuste") {
        if (m["unidades"] == null) fallos += "Falta cuántas unidades tienes según tu banco."
    } else {
        if (importe.signum() <= 0) fallos += if (traspaso) "El importe traspasado tiene que ser mayor que 0." else "El importe tiene que ser mayor que 0."
        if (cotiza && tipo == "compra" && u.signum() <= 0) fallos += "Cuántas unidades compraste tiene que ser mayor que 0."
        if (tipo == "venta" && u.signum() < 0) fallos += "Cuántas unidades vendiste no puede ser menor que 0."
        if (traspaso && cotiza && u.signum() == 0 && fallos.isEmpty()) fallos += "Faltan las unidades que salen."
        if (traspaso && destino?.get("fuente") != "manual" && m.num("unidadesDestino").signum() == 0 && fallos.isEmpty()) fallos += "Faltan las unidades que entran en el destino."
        if (m.num("comision").signum() > 0 && m.num("comision") >= importe) fallos += "La comisión no puede ser mayor que el importe total."
    }
    require(fallos.isEmpty()) { fallos.joinToString(" ") }
    val guardado = m.filterKeys { it in campos }.filterValues { it != null }.toMutableMap()
    if (cotiza && (traspaso || tipo == "venta" && u.signum() > 0)) {
        val hay = disponible(pid, fecha)
        if (u > hay && u - hay <= maxOf(BigDecimal("0.0001"), hay.movePointLeft(6))) u = hay
        require(u <= hay + BigDecimal("1e-9")) {
            "El ${fecha.diaMes()} solo tenías ${hay.fmt(8)} unidades de «$nombre» y estás " +
                if (traspaso) "traspasando ${u.fmt(8)}." else "vendiendo ${u.fmt(8)}."
        }
        if (traspaso && (u - hay).abs() <= BigDecimal("1e-9")) guardado["total"] = true
    }
    guardado["id"] = id()
    guardado["unidades"] = u.red(8)
    guardado["importe"] = if (tipo == "ajuste") BigDecimal.ZERO else importe.red()
    if (traspaso) guardado["unidadesDestino"] = m.num("unidadesDestino").red(8)
    if (m.num("comision").signum() == 0 || tipo == "ajuste") guardado.remove("comision")
    val nota = m.str("nota").limpio()
    if (nota.isNotBlank()) guardado["nota"] = nota
    else if (tipo == "ajuste") guardado["nota"] = "Mi Patrimonio calculaba ${disponible(pid, fecha).fmt(8)}"
    movimientos += guardado
    return guardado
}

private val campos = setOf("producto", "fecha", "tipo", "comision", "retencion", "destino", "cuenta_id",
    "origen", "paraTraspaso", "fechaEstimada")
