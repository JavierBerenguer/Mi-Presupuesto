package com.mipatrimonio.app.domain.calc.motor

import java.time.LocalDate

typealias Campos = Map<String, Any?>
typealias Serie = Map<Int, Double>

data class MotorEntrada(
    val hoy: Int,
    val productos: List<Producto>,
    val movimientos: List<Movimiento> = emptyList(),
    val valoraciones: List<Valoracion> = emptyList(),
    val traspasosCartera: List<Envio> = emptyList(),
    val ajustes: Ajustes = Ajustes(),
    val precios: Map<String, Serie> = emptyMap(),
    val cambios: Map<String, Serie> = emptyMap(),
    val referencias: Map<String, Serie> = emptyMap()
)

data class Ajustes(val hitos: Any? = null, val colchon: Any? = null,
                   val objetivoReparto: Any? = null, val comparador: Any? = null)

data class Producto(
    val id: String, val nombre: String, val tipo: String,
    val corto: String = nombre.limpio().ifEmpty { id }.take(24),
    val fuente: String = "manual", val clase: String? = null, val entidad: String = "",
    val moneda: String = "EUR", val codigo: String = "", val tipoDetalle: String = "",
    val cuentaApp: Boolean = false, val cuentaAppId: String = "", val archivada: Boolean = false,
    val liquidez: Boolean? = null, val ter: Double? = null, val largoPlazo: Boolean = true, val parte: Int = 10000, val ficha: Campos = emptyMap(),
    /** Países y sectores, puestos a mano o descargados, con la forma de `extra`. */
    val expoManual: Any? = null, val exposicion: Any? = null, val identificador: String? = null
)

data class Movimiento(
    val producto: String, val fecha: Int, val tipo: String, val unidades: Double, val importe: Double,
    val comision: Double = 0.0, val cuenta: String = "",
    val id: String = "", val destino: String = "", val unidadesDestino: Double = 0.0,
    val total: Boolean = false, val retencion: java.math.BigDecimal? = null
)

data class Valoracion(val producto: String, val fecha: Int, val valor: Double, val aportado: Double? = null)
data class Envio(val producto: String, val fecha: Int, val desde: String, val hasta: String, val unidades: Double)

/** Las fechas se expresan en días desde 1970-01-01. */
fun dia(iso: String) = LocalDate.parse(iso).toEpochDay().toInt()
internal fun iso(dia: Int) = LocalDate.ofEpochDay(dia.toLong()).toString()
internal fun String.limpio() = replace("<", "").replace(">", "")
internal fun Any?.numero() = ((this as? Number)?.toDouble() ?: (this as? String)?.toDoubleOrNull())
    ?.takeIf { it.isFinite() }
