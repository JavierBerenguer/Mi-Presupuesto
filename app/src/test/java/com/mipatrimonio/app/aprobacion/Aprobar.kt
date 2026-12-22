package com.mipatrimonio.app.aprobacion

import java.lang.reflect.Array as ReflectArray
import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.time.temporal.TemporalAccessor
import org.json.JSONArray
import org.json.JSONObject

object Aprobar {
    fun verificar(
        nombre: String,
        actual: Any?,
        carpeta: Path = rutaAprobados(),
    ) {
        verificar(nombre, actual, carpeta, System.getenv("APROBAR") == "1")
    }

    fun textoJson(valor: Any?): String = buildString {
        escribirJson(valor, nivel = 0)
        append('\n')
    }

    internal fun verificar(
        nombre: String,
        actual: Any?,
        carpeta: Path,
        regenerar: Boolean,
    ) {
        require(NOMBRE_VALIDO.matches(nombre)) {
            "El nombre de aprobación solo puede contener letras, números, guiones y guiones bajos: $nombre"
        }

        Files.createDirectories(carpeta)
        val aprobado = carpeta.resolve("$nombre.aprobado.json")
        val recibido = carpeta.resolve("$nombre.recibido.json")
        val contenidoActual = textoJson(actual)

        if (regenerar) {
            escribir(aprobado, contenidoActual)
            Files.deleteIfExists(recibido)
            return
        }

        if (!Files.exists(aprobado)) {
            escribir(recibido, contenidoActual)
            throw AssertionError(
                "Falta ${aprobado.fileName}. Se guardó el resultado en $recibido. " +
                    "Ejecuta la prueba con APROBAR=1 para aceptarlo.",
            )
        }

        val contenidoAprobado = normalizarSaltos(Files.readString(aprobado, StandardCharsets.UTF_8))
        if (contenidoAprobado == contenidoActual) {
            Files.deleteIfExists(recibido)
            return
        }

        escribir(recibido, contenidoActual)
        throw AssertionError(
            "La aprobación $nombre ha cambiado. Se guardó el resultado en $recibido. " +
                primeraDiferencia(contenidoAprobado, contenidoActual),
        )
    }

    private fun rutaAprobados(): Path {
        val desdeRaiz = Path.of("app", "src", "test", "resources", "aprobacion", "aprobados")
        return if (Files.isDirectory(Path.of("app", "src", "test"))) {
            desdeRaiz
        } else {
            Path.of("src", "test", "resources", "aprobacion", "aprobados")
        }
    }

    private fun escribir(ruta: Path, contenido: String) {
        Files.writeString(ruta, contenido, StandardCharsets.UTF_8)
    }

    private fun normalizarSaltos(texto: String): String = texto
        .replace("\r\n", "\n")
        .replace('\r', '\n')

    private fun primeraDiferencia(esperado: String, actual: String): String {
        val lineasEsperadas = esperado.split('\n')
        val lineasActuales = actual.split('\n')
        val indice = (0 until maxOf(lineasEsperadas.size, lineasActuales.size))
            .firstOrNull { lineasEsperadas.getOrNull(it) != lineasActuales.getOrNull(it) }
            ?: return "El contenido es distinto."
        val esperada = lineasEsperadas.getOrNull(indice)?.let(::mostrarLinea) ?: "<fin del archivo>"
        val recibida = lineasActuales.getOrNull(indice)?.let(::mostrarLinea) ?: "<fin del archivo>"
        return "Primera diferencia en la línea ${indice + 1}: esperado $esperada; recibido $recibida."
    }

    private fun mostrarLinea(linea: String): String = escaparCadena(linea)

    private fun StringBuilder.escribirJson(valor: Any?, nivel: Int) {
        when {
            valor == null || valor === JSONObject.NULL -> append("null")
            valor is JSONObject -> escribirObjeto(
                valor.keys().asSequence().sorted().map { clave -> clave to valor.opt(clave) }.toList(),
                nivel,
            )
            valor is Map<*, *> -> {
                val entradas = valor.entries
                    .map { (clave, contenido) -> clave.toString() to contenido }
                    .sortedBy { it.first }
                require(entradas.map { it.first }.distinct().size == entradas.size) {
                    "Dos claves del mapa producen el mismo nombre JSON"
                }
                escribirObjeto(entradas, nivel)
            }
            valor is JSONArray -> escribirLista(
                List(valor.length()) { indice -> valor.opt(indice) },
                nivel,
            )
            valor is Iterable<*> -> escribirLista(valor.toList(), nivel)
            valor is Sequence<*> -> escribirLista(valor.toList(), nivel)
            valor.javaClass.isArray -> escribirLista(
                List(ReflectArray.getLength(valor)) { indice -> ReflectArray.get(valor, indice) },
                nivel,
            )
            valor is Boolean -> append(valor)
            valor is String -> append(escaparCadena(valor))
            valor is Char -> append(escaparCadena(valor.toString()))
            valor is Enum<*> -> append(escaparCadena(valor.name))
            valor is TemporalAccessor -> append(escaparCadena(valor.toString()))
            valor is BigDecimal -> append(decimalEstable(valor))
            valor is BigInteger -> append(valor.toString())
            valor is Double -> append(decimalFlotante(valor))
            valor is Float -> append(decimalFlotante(valor.toDouble()))
            valor is Number -> append(BigDecimal(valor.toString()).toPlainString())
            else -> error(
                "No se puede convertir ${valor.javaClass.name} a JSON estable; " +
                    "usa un Map, una lista, JSONObject o JSONArray.",
            )
        }
    }

    private fun StringBuilder.escribirObjeto(entradas: List<Pair<String, Any?>>, nivel: Int) {
        if (entradas.isEmpty()) {
            append("{}")
            return
        }
        append("{\n")
        entradas.forEachIndexed { indice, (clave, valor) ->
            indentar(nivel + 1)
            append(escaparCadena(clave)).append(": ")
            escribirJson(valor, nivel + 1)
            if (indice != entradas.lastIndex) append(',')
            append('\n')
        }
        indentar(nivel)
        append('}')
    }

    private fun StringBuilder.escribirLista(valores: List<Any?>, nivel: Int) {
        if (valores.isEmpty()) {
            append("[]")
            return
        }
        append("[\n")
        valores.forEachIndexed { indice, valor ->
            indentar(nivel + 1)
            escribirJson(valor, nivel + 1)
            if (indice != valores.lastIndex) append(',')
            append('\n')
        }
        indentar(nivel)
        append(']')
    }

    private fun StringBuilder.indentar(nivel: Int) {
        repeat(nivel * 2) { append(' ') }
    }

    private fun decimalFlotante(valor: Double): String {
        if (!valor.isFinite()) return "null"
        return decimalEstable(BigDecimal.valueOf(valor).setScale(6, RoundingMode.HALF_EVEN))
    }

    private fun decimalEstable(valor: BigDecimal): String = if (valor.signum() == 0) {
        "0"
    } else {
        valor.stripTrailingZeros().toPlainString()
    }

    private fun escaparCadena(valor: String): String = buildString {
        append('"')
        valor.forEach { caracter ->
            when (caracter) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (caracter.code < 0x20) {
                    append("\\u")
                    append(caracter.code.toString(16).padStart(4, '0'))
                } else {
                    append(caracter)
                }
            }
        }
        append('"')
    }

    private val NOMBRE_VALIDO = Regex("[A-Za-z0-9][A-Za-z0-9_-]*")
}
