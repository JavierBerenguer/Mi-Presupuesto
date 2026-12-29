package com.mipatrimonio.app.domain.calc.motor

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate

data class InformeRenta(
    val ano: String, val anos: List<String>, val ventas: List<VentaRenta>, val rescates: List<VentaRenta>,
    val cobros: List<CobroRenta>, val retenciones: List<RetencionRenta>, val avisoRetenciones: String?,
    val comisiones: List<GastoRenta>, val gastosAlquiler: List<GastoRenta>,
    val totales: TotalesRenta, val avisos: List<String>,
)

data class VentaRenta(
    val producto: String, val nombre: String, val isin: String, val tipo: String, val fecha: String,
    val unidades: BigDecimal?, val transmision: BigDecimal, val retencion: BigDecimal,
    val adquisicion: BigDecimal?, val ganancia: BigDecimal, val compras: List<CompraRenta>, val avisos: List<String>,
)

data class CompraRenta(val fecha: String, val unidades: BigDecimal, val coste: BigDecimal)
data class GastoRenta(val producto: String, val nombre: String, val importe: BigDecimal)
data class CobroRenta(
    val producto: String, val nombre: String, val clase: String, val cobros: Int,
    val importe: BigDecimal, val bruto: BigDecimal, val retencion: BigDecimal,
)
data class RetencionRenta(
    val id: String, val fecha: String, val producto: String, val nombre: String, val tipo: String,
    val clase: String, val importe: BigDecimal, val retencion: BigDecimal?, val falta: Boolean,
)
data class TotalesRenta(
    val ganancias: BigDecimal, val perdidas: BigDecimal, val saldo: BigDecimal,
    val transmision: BigDecimal, val adquisicion: BigDecimal, val dividendos: BigDecimal,
    val intereses: BigDecimal, val alquileres: BigDecimal, val gastosAlquiler: BigDecimal,
    val comisiones: BigDecimal, val rescates: BigDecimal, val retenciones: BigDecimal,
)

private const val DIVIDENDOS = "Dividendos y cupones"
private const val INTERESES = "Intereses"
private const val ALQUILERES = "Alquileres"
private val patronIsin = Regex("[A-Z]{2}[A-Z0-9]{9}[0-9]")
private fun Producto.isinDe() = listOfNotNull(ficha["isin"] as? String, identificador)
    .map { it.trim().uppercase() }.firstOrNull(patronIsin::matches).orEmpty()

private fun Producto.nombreFiscal() = nombre.ifEmpty { corto.ifEmpty { id } }.limpio()
private fun fechaEs(fecha: String) = fecha.split('-').reversed().joinToString("/")
private fun sumaMeses(fecha: String, meses: Int) = LocalDate.parse(fecha).plusMonths(meses.toLong()).toString()
private fun Movimiento.ano() = iso(fecha).take(4)
private fun Movimiento.esCobroOVenta() = tipo == "venta" || tipo == "dividendo"
private fun MotorEntrada.anosConDatos() = movimientos.filter {
    it.esCobroOVenta() || it.tipo == "comision" || it.tipo == "traspaso"
}.map { it.ano() }.distinct().sortedDescending()

private fun MotorEntrada.anoPorDefecto(anos: List<String>): String {
    val actual = iso(hoy).take(4)
    return anos.firstOrNull { it < actual } ?: anos.firstOrNull() ?: actual
}

private fun MotorEntrada.ventasDelAno(ano: String): List<VentaRenta> {
    val grupos = expandir()
    val posiciones = productos.map { Posicion(it.copy(tipoDetalle = ""), grupos[it.id].orEmpty(), emptyList()) }
        .filter { it.inversion }.associateBy { it.id }
    val operaciones = grupos.filterKeys { it in posiciones }.values.flatten().filter { it.tipo != "traspaso_entrada" }
    val avisosMotor = mutableListOf<String>()
    val ventas = mutableMapOf<String, MutableList<VentaRenta>>()
    for (m in operaciones.sortedWith(compareBy({ it.fecha }, { orden(it.tipo) }))) {
        val p = posiciones.getValue(m.producto)
        p.lotes.aplicar(m, p, posiciones[m.destino]?.lotes, avisosMotor) { venta ->
            if (m.ano() == ano) ventas.getOrPut(p.id) { mutableListOf() }.add(venta.linea(p))
        }
    }
    return posiciones.keys.flatMap { ventas[it].orEmpty() }
}

private fun VentaFifo.linea(p: Posicion): VentaRenta {
    val fecha = iso(movimiento.fecha)
    val retencion = movimiento.retencion ?: BigDecimal.ZERO
    val bruto = movimiento.importe.toBigDecimal() + retencion
    val lotes = compras.map { CompraRenta(iso(it.fecha), it.unidades.redondea(6).toBigDecimal(), it.coste.redondea().toBigDecimal()) }
    val cantidad = (unidades + faltan).takeUnless { it == 0.0 }?.redondea(6)?.toBigDecimal()
    val pension = p.cfg.tipo == "pension"
    val ganancia = (bruto - BigDecimal(coste)).setScale(2, RoundingMode.HALF_EVEN)
    val avisos = mutableListOf<String>()
    if (!pension) {
        when {
            lotes.isEmpty() && cantidad == null -> avisos += "Solo está anotada la ganancia, sin unidades ni coste (así da MyInvestor algunos reembolsos): suma tal cual. Compruébala con el informe fiscal de tu banco."
            lotes.isEmpty() -> avisos += "No hay compras anotadas de las que salga esta venta: su ganancia es lo cobrado tal cual. Revísala con el informe de tu banco."
            faltan > 0 -> avisos += "Vendes más de lo que tenías anotado: falta alguna compra y la ganancia no es fiable."
        }
        if (lotes.any { it.coste.signum() <= 0 }) avisos += "Parte de lo vendido no tiene coste anotado (viene de cuadrar unidades o de un traspaso sin coste). Revisa su valor de adquisición."
        if (ganancia.signum() < 0) p.avisoRecompra(fecha)?.let { avisos += it }
    }
    return VentaRenta(p.id, p.cfg.nombreFiscal(), p.cfg.isinDe(), p.tipo, fecha, cantidad, bruto, retencion,
        if (lotes.isEmpty() && !pension) null else coste.redondea().toBigDecimal(), ganancia, lotes, avisos)
}

private fun Posicion.avisoRecompra(fecha: String): String? {
    val meses = when (cfg.tipo) {
        "etf", "accion" -> 2
        "fondo" -> 12
        else -> return null
    }
    val intervalo = sumaMeses(fecha, -meses)..sumaMeses(fecha, meses)
    if (movs.none { it.tipo == "compra" && iso(it.fecha) != fecha && iso(it.fecha) in intervalo }) return null
    val plazo = if (meses == 2) "dos meses" else "un año"
    val regla = if (meses == 2) plazo else "doce meses"
    return "Compraste el mismo producto en el $plazo anterior o posterior a esta venta con pérdida: puede que esa pérdida no se pueda compensar todavía (regla de los $regla). Revísalo."
}

private fun Movimiento.detalle(p: Producto): RetencionRenta {
    val clase = when {
        tipo == "venta" -> "Venta"
        p.tipo == "efectivo" || p.tipo == "p2p" -> INTERESES
        p.tipo == "inmueble" -> ALQUILERES
        else -> DIVIDENDOS
    }
    val falta = retencion == null && (tipo == "dividendo" || p.tipo == "fondo" || p.tipo == "pension")
    return RetencionRenta(id, iso(fecha), producto, p.nombreFiscal(), tipo, clase, importe.toBigDecimal(), retencion, falta)
}

fun informeRenta(entrada: MotorEntrada, ano: String? = null): InformeRenta {
    val anos = entrada.anosConDatos()
    val ejercicio = ano ?: entrada.anoPorDefecto(anos)
    val productos = entrada.productos.associateBy { it.id }
    val (planes, ordinarias) = entrada.ventasDelAno(ejercicio).partition { productos.getValue(it.producto).tipo == "pension" }
    val ventas = ordinarias.sortedWith(compareBy({ it.fecha }, { it.nombre }))
    val rescates = planes.sortedBy { it.fecha }
    val movimientos = entrada.movimientos.filter { it.ano() == ejercicio }
    val avisos = mutableListOf<String>()
    val retenciones = mutableListOf<RetencionRenta>()
    val gastos = mutableMapOf<String, BigDecimal>()
    for (m in movimientos) {
        val p = productos[m.producto] ?: continue
        when (m.tipo) {
            "venta", "dividendo" -> retenciones += m.detalle(p)
            "comision" -> gastos[p.id] = (gastos[p.id] ?: BigDecimal.ZERO) + m.importe.toBigDecimal()
            "traspaso" -> {
                val destino = productos[m.destino]
                if (p.tipo != destino?.tipo || (p.tipo != "fondo" && p.tipo != "pension")) {
                    val nombre = destino?.nombreFiscal() ?: m.destino.limpio()
                    avisos += "Traspaso del ${fechaEs(iso(m.fecha))} de ${p.nombreFiscal()} a $nombre: sin pasar por Hacienda solo se puede traspasar entre fondos de inversión o entre planes de pensiones. Si en realidad vendiste y compraste, anótalo como una venta y una compra."
                }
            }
        }
    }
    val cobros = retenciones.filter { it.tipo == "dividendo" }.groupBy { it.producto }.map { (id, filas) ->
        val neto = filas.sumOf { it.importe }
        val retenido = filas.sumOf { it.retencion ?: BigDecimal.ZERO }
        CobroRenta(id, filas.first().nombre, filas.first().clase, filas.size, neto, neto + retenido, retenido)
    }.sortedByDescending { it.bruto }
    val (alquiler, comisiones) = gastos.filterValues { it.signum() != 0 }.map { (id, importe) ->
        GastoRenta(id, productos.getValue(id).nombreFiscal(), importe)
    }.sortedByDescending { it.importe }.partition { productos.getValue(it.producto).tipo == "inmueble" }
    fun bruto(clase: String) = cobros.filter { it.clase == clase }.sumOf { it.bruto }
    val totales = TotalesRenta(
        ventas.sumOf { it.ganancia.max(BigDecimal.ZERO) }, ventas.sumOf { it.ganancia.min(BigDecimal.ZERO) },
        ventas.sumOf { it.ganancia }, ventas.sumOf { it.transmision }, ventas.sumOf { it.adquisicion ?: BigDecimal.ZERO },
        bruto(DIVIDENDOS), bruto(INTERESES), bruto(ALQUILERES), alquiler.sumOf { it.importe },
        comisiones.sumOf { it.importe }, rescates.sumOf { it.transmision },
        movimientos.filter { it.esCobroOVenta() }.sumOf { it.retencion ?: BigDecimal.ZERO },
    )
    if (alquiler.isNotEmpty() || cobros.any { it.clase == ALQUILERES }) {
        avisos += "Los alquileres van en su propio apartado de la Renta (rendimientos del capital inmobiliario), con sus gastos deducibles, la amortización y las reducciones que te correspondan: aquí solo tienes lo cobrado y lo gastado que anotaste."
    }
    val aviso = when (val n = retenciones.count { it.falta }) {
        0 -> null
        1 -> "1 cobro o venta sin retención anotada"
        else -> "$n cobros o ventas sin retención anotada"
    }
    if (aviso != null) avisos += aviso
    if (rescates.isNotEmpty()) avisos += "Lo que rescatas de un plan de pensiones no es una ganancia patrimonial: tributa como rendimiento del trabajo (todo lo que sacas, no solo lo ganado). Va aparte."
    return InformeRenta(ejercicio, anos, ventas, rescates, cobros, retenciones.sortedBy { it.fecha },
        aviso, comisiones, alquiler, totales, avisos)
}

fun csvTexto(inf: InformeRenta): String = buildString {
    fun fila(vararg campos: Any?) {
        append(campos.joinToString(";") { campo ->
            val texto = when (campo) {
                null -> ""
                is BigDecimal -> campo.setScale(2, RoundingMode.HALF_EVEN).toPlainString().replace('.', ',')
                else -> campo.toString()
            }
            if (texto.any { it in ";\"\r\n" }) "\"" + texto.replace("\"", "\"\"") + "\"" else texto
        }).append("\r\n")
    }
    fila("Resumen para la Renta ${inf.ano} (orientativo, hecho con Mi Patrimonio: compruébalo con tu banco)")
    fila()
    fila("Ventas", "ISIN", "Tipo", "Fecha de venta", "Fechas de compra", "Unidades",
        "Valor de transmisión bruto", "Retención", "Valor de adquisición", "Ganancia o pérdida", "Revisar")
    for (v in inf.ventas) {
        val fechas = v.compras.map { it.fecha }.toSortedSet().joinToString(", ", transform = ::fechaEs)
        fila(v.nombre, v.isin, v.tipo, fechaEs(v.fecha), fechas,
            v.unidades?.stripTrailingZeros()?.toPlainString()?.replace('.', ','),
            v.transmision, v.retencion, v.adquisicion, v.ganancia, v.avisos.joinToString(" "))
    }
    val t = inf.totales
    fila("Total", "", "", "", "", "", t.transmision, inf.ventas.sumOf { it.retencion }, t.adquisicion, t.saldo, "")
    fila()
    fila("Dividendos, cupones, intereses y alquileres", "Clase", "Cobros", "Neto", "Bruto", "Retención")
    for (x in inf.cobros) fila(x.nombre, x.clase, x.cobros, x.importe, x.bruto, x.retencion)
    fila("Total de retenciones del año", "", "", "", "", t.retenciones)
    fun gastos(titulo: String, lista: List<GastoRenta>) {
        if (lista.isEmpty()) return
        fila()
        fila(titulo, "Importe")
        for (x in lista) fila(x.nombre, x.importe)
    }
    gastos("Comisiones pagadas aparte", inf.comisiones)
    gastos("Gastos de inmuebles anotados", inf.gastosAlquiler)
    if (inf.rescates.isNotEmpty()) {
        fila()
        fila("Rescates de planes de pensiones (rendimiento del trabajo)", "Fecha", "Importe")
        for (v in inf.rescates) fila(v.nombre, fechaEs(v.fecha), v.transmision)
    }
    if (inf.avisos.isNotEmpty()) {
        fila()
        for (aviso in inf.avisos) fila(aviso)
    }
}
