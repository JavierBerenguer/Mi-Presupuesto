package com.mipatrimonio.app.data.importer.investments

import java.math.BigDecimal
import java.time.LocalDate
import java.math.MathContext
import java.math.RoundingMode
import java.util.UUID
import com.mipatrimonio.app.domain.model.MoneyMath

internal typealias Registro = Map<String, Any?>
internal typealias PreciosImportacion = Map<String, BigDecimal>
internal data class CarteraImportacion(
    val productos: List<Registro>, val movimientos: List<Registro>, val valoraciones: List<Registro>,
)
internal data class ResultadoImportacion(val cartera: CarteraImportacion, val previa: Registro)

internal interface MercadoImportacion {
    suspend fun buscar(identificador: String): Registro?
    suspend fun serie(producto: Registro, fresca: Boolean): PreciosImportacion
    suspend fun cambio(moneda: String, fresca: Boolean): PreciosImportacion
}

internal suspend fun importarInversiones(
    cartera: CarteraImportacion, mercado: MercadoImportacion, cuentas: List<Registro>?,
    myInvestor: Boolean, archivos: List<Pair<String, ByteArray>>, texto: String?,
    respuestas: Map<String, Registro> = emptyMap(),
    nuevoId: () -> String = { UUID.randomUUID().toString() },
    hoy: LocalDate = LocalDate.now(),
): ResultadoImportacion {
    val plan = PlanImportacion(cartera, mercado, nuevoId, hoy)
    if (myInvestor) {
        archivos.forEach { (nombre, datos) -> plan.extracto(nombre, datos) }
    } else {
        val filas = if (archivos.isEmpty()) leerTabla("pegado.csv", texto.orEmpty().trim().toByteArray())
        else archivos.flatMap { (nombre, datos) ->
            try {
                leerTabla(nombre, datos)
            } catch (e: IllegalArgumentException) {
                throw IllegalArgumentException("$nombre: ${e.message}")
            }
        }
        plan.tabla(filas, cuentas)
    }
    return plan.aplicar(respuestas)
}

internal fun Registro.str(k: String) = this[k]?.toString()?.trim().orEmpty()
internal fun Registro.num(k: String) = this[k]?.toString()?.toBigDecimal() ?: BigDecimal.ZERO
internal fun Registro.nombre() = str("corto").ifEmpty { str("nombre") }
internal fun String.limpio() = replace("<", "").replace(">", "").trim().take(200)
internal fun BigDecimal.red(n: Int = 2) = setScale(n, RoundingMode.HALF_EVEN)
internal fun BigDecimal.entre(d: BigDecimal) = divide(d, MathContext.DECIMAL128)
internal fun BigDecimal.fmt(n: Int = 4) = MoneyMath.formatNumber(this, 0, n).replace(' ', '\u00a0')
internal fun String.diaMes() = split("-").reversed().joinToString("/")
internal val soloSaldo = setOf("efectivo", "deuda")
internal fun PreciosImportacion.precio(fecha: String, margen: Int = 7): BigDecimal? {
    val dia = LocalDate.parse(fecha)
    for (i in 0L..margen.toLong()) {
        get(dia.minusDays(i).toString())?.let { return it.takeUnless { v -> v.signum() == 0 } }
    }
    return null
}

internal class PlanImportacion(
    val inicio: CarteraImportacion, val mercado: MercadoImportacion, val id: () -> String, val hoy: LocalDate,
) {
    val productos = inicio.productos.associateBy { it.str("id") }.toMutableMap()
    val nuevos = mutableListOf<Registro>()
    val pendientes = mutableListOf<Registro>()
    val saldos = mutableListOf<Registro>()
    val errores = mutableListOf<Registro>()
    val avisos = mutableListOf<String>()
    val fondos = mutableListOf<FondoMI>()
    val sustituir = mutableSetOf<String>()
    val movimientos = inicio.movimientos.toMutableList()
    val filas = mutableListOf<Registro>()
    val referencias = mutableMapOf<String, String>()
    private val cache = mutableMapOf<Pair<String, String>, String?>()
    private val series = mutableMapOf<String, PreciosImportacion>()
    private val frescas = mutableSetOf<String>()

    fun error(fila: Any?, mensaje: String) {
        errores += mapOf("fila" to fila, "mensaje" to mensaje)
    }

    suspend fun serie(pid: String, fecha: String? = null): PreciosImportacion {
        val p = productos.getValue(pid)
        if (p["fuente"] == "manual") return emptyMap()
        val s = series.getOrPut(pid) { mercado.serie(p, false) }
        if (fecha != null && s.isNotEmpty() && s.keys.max() < fecha && frescas.add(pid)) {
            series[pid] = mercado.serie(p, true)
        }
        return series.getValue(pid)
    }

    suspend fun resolver(fila: Any, ident: String, nombre: String, tipo: String): String? {
        val key = ident.uppercase() to if (ident.isEmpty()) sinTildes(nombre) else ""
        if (key in cache) return cache[key]
        val p = inicio.productos.firstOrNull {
            if (ident.isNotEmpty()) key.first in listOf(it.str("identificador").uppercase(), it.str("codigo").uppercase())
            else key.second in listOf(sinTildes(it["nombre"]), sinTildes(it["corto"]))
        }
        val pid = p?.str("id") ?: crear(fila, ident, nombre, tipo)
        cache[key] = pid
        return pid
    }

    private suspend fun crear(fila: Any, ident: String, nombre: String, tipo: String): String? {
        val datos = mutableMapOf<String, Any?>("largoPlazo" to true)
        var r: Registro = emptyMap()
        if (tipo == "private_equity" || ident.isBlank()) {
            datos["nombre"] = nombre.ifBlank { ident }
            datos["tipo"] = tipo.ifBlank { "otro" }
            datos["fuente"] = "manual"
            datos["largoPlazo"] = tipo !in soloSaldo
            if (tipo == "private_equity") datos["identificador"] = ident
        } else {
            val encontrado = try {
                mercado.buscar(ident)
            } catch (_: java.io.IOException) {
                error(fila, "No he podido consultar «$ident» en internet ahora mismo (la conexión ha fallado o Yahoo/Morningstar no han respondido). Comprueba tu conexión y vuelve a pulsar «Previsualizar»: suele bastar con intentarlo otra vez.")
                return null
            }
            if (encontrado == null) {
                error(fila, "No encuentro «$ident» con precio en internet. Si no cotiza, créalo en Cartera con «Valor anotado a mano» y ese mismo identificador, y vuelve a importar.")
                return null
            }
            r = encontrado
            val ficha = r["ficha"] as? Map<*, *>
            datos.putAll(mapOf("nombre" to nombre.ifEmpty { r.str("nombre").ifEmpty { r.str("codigo") } },
                "tipo" to r["tipo"], "identificador" to ident, "fuente" to r["fuente"], "codigo" to r["codigo"],
                "moneda" to r.str("moneda").ifBlank { "EUR" }, "vivo" to r.str("vivo"),
                "ter" to ficha?.get("ter"), "riesgo" to ficha?.get("riesgo"),
                "clase" to (ficha?.get("clase") ?: ""), "gestora" to (ficha?.get("gestora") ?: "")))
        }
        val pid = id()
        referencias[pid] = "nuevo:${nuevos.size + 1}"
        nuevos += datos + mapOf("id" to pid, "precio" to r["precio"], "monedaPrecio" to r["moneda"],
            "fechaPrecio" to r["fecha"], "mercado" to r["mercado"])
        val producto = datos.mapValues { (_, v) -> if (v is String) v.limpio() else v }
            .filterValues { it != null && it != "" }.toMutableMap()
        require(producto.str("nombre").isNotEmpty()) { "Ponle un nombre al producto." }
        producto["id"] = pid
        producto["corto"] = producto.str("nombre").take(24).trim()
        producto.putIfAbsent("moneda", "EUR")
        producto["slot"] = (1..12).minBy { slot -> productos.values.count { it.str("slot") == slot.toString() } }
        if (producto["tipo"] == "private_equity") producto["clase"] = "Private equity"
        if ("ter" in producto) producto["ter"] = producto.num("ter").movePointLeft(2)
        productos[pid] = producto
        return pid
    }
}
