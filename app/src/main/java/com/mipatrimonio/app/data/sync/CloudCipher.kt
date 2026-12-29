package com.mipatrimonio.app.data.sync

import android.util.JsonReader
import android.util.JsonToken
import java.io.StringReader
import java.math.BigDecimal
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.Normalizer
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoField
import java.util.Base64
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import org.json.JSONArray
import org.json.JSONObject

internal class CloudCipher(val key: ByteArray) {
    init {
        require(key.size == 32)
    }

    fun encrypt(table: String, row: JSONObject): JSONObject = verified {
        require(!row.has("cifrado"))
        val result = copyRow(row)
        val encrypted = JSONObject()
        for (column in columns[table].orEmpty()) {
            if (!row.has(column)) continue
            val raw = row.get(column)
            val value = when {
                raw is String && column in decimals -> raw.toBigDecimal()
                column in timestamps && raw !== JSONObject.NULL -> utc(raw as String)
                else -> raw
            }
            val iv = ByteArray(12).also(random::nextBytes)
            val cipher = aes(key, iv, Cipher.ENCRYPT_MODE, aad(table, row, column))
            val payload = cipher.doFinal(json(value).toByteArray())
            encrypted.put(column, "v1." + Base64.getEncoder().encodeToString(iv + payload))
            result.put(column, JSONObject.NULL)
        }
        if (encrypted.length() > 0) result.put("cifrado", encrypted)
        result
    }

    fun decrypt(table: String, row: JSONObject, active: Boolean): JSONObject = verified {
        val result = copyRow(row)
        val encrypted = if (row.isNull("cifrado")) JSONObject() else row.getJSONObject("cifrado")
        result.remove("cifrado")
        val fields = columns[table].orEmpty()
        require(encrypted.keys().asSequence().all { it in fields })
        for (column in fields) {
            val value = when {
                !row.isNull(column) -> {
                    require(!active && !encrypted.has(column))
                    row.get(column)
                }
                encrypted.has(column) -> {
                    val bytes = unpack(encrypted.getString(column))
                    val plain = open(key, bytes, aad(table, row, column))
                    parseJson(plain.decodeToString(throwOnInvalidSequence = true))
                }
                else -> defaultValue(table, column)
            }
            result.put(column, value)
        }
        result
    }

    companion object {
        private val random = SecureRandom()
        private const val PREFIX = "mipatrimonio|v1"
        private const val ITERATIONS = 600_000
        private const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
        private val timestamps = setOf("saldo_fecha", "redondeo_liquidado_en")
        private val seconds = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss", Locale.ROOT)
        private val decimals = setOf(
            "importe", "importe_origen", "importe_destino", "unidades", "unidades_destino", "comision",
            "retencion", "saldo", "saldo_inicial", "valor", "aportado", "precio", "limite",
            "ultimo_redondeo_estimado", "ultimo_redondeo_real", "redondeo_pendiente",
        )
        val columns = mapOf(
            "perfiles" to setOf("nombre"),
            "cuentas_app" to setOf(
                "nombre", "corto", "entidad", "tipo", "moneda", "color", "liquidez", "saldo", "saldo_fecha",
                "saldo_inicial", "historial", "parte_patrimonio", "multiplicador_redondeo", "redondeo_liquidado_en",
                "ultimo_redondeo_estimado", "ultimo_redondeo_real", "redondeo_pendiente",
            ),
            "saldos_cuenta" to setOf("saldo"),
            "apuntes" to setOf("tipo", "importe", "moneda", "fecha", "descripcion", "comercio", "notas", "origen"),
            "transferencias" to setOf("importe_origen", "importe_destino", "fecha", "descripcion"),
            "ordenes_permanentes" to setOf(
                "tipo", "importe", "moneda", "descripcion", "comercio", "unidades", "comision", "retencion",
                "fecha_inicio", "periodo_cantidad", "periodo_unidad", "fecha_fin", "recordatorio",
                "recordatorio_dias", "generada_hasta",
            ),
            "categorias" to setOf("nombre", "color_argb", "icono", "tipo_inversion"),
            "presupuestos" to setOf(
                "nombre", "periodo", "limite", "moneda", "fecha_inicio", "fecha_fin", "umbral_alerta_porcentaje",
            ),
            "productos" to setOf("nombre", "corto", "tipo", "fuente", "codigo", "moneda", "identificador", "extra"),
            "movimientos" to setOf(
                "fecha", "tipo", "unidades", "importe", "comision", "retencion", "nota", "unidades_destino",
                "total", "origen", "extra",
            ),
            "valoraciones" to setOf("valor", "aportado"),
            "precios" to setOf("precio", "moneda", "fuente"),
            "ajustes_cartera" to setOf("titular", "moneda", "datos"),
            "resumen_cartera" to setOf("datos"),
            "proveedores_datos" to setOf("clave"),
        )

        private fun defaultValue(table: String, column: String): Any = when ("$table.$column") {
            "cuentas_app.liquidez" -> true
            "cuentas_app.historial" -> JSONArray()
            "cuentas_app.parte_patrimonio" -> 10000
            "cuentas_app.saldo_inicial", "cuentas_app.multiplicador_redondeo", "cuentas_app.redondeo_pendiente",
            "movimientos.unidades", "movimientos.importe" -> 0
            "productos.moneda" -> "EUR"
            "productos.extra", "movimientos.extra" -> JSONObject()
            "movimientos.origen" -> "escritorio"
            "apuntes.descripcion", "apuntes.comercio", "apuntes.notas", "transferencias.descripcion",
            "presupuestos.nombre", "ordenes_permanentes.descripcion", "ordenes_permanentes.comercio" -> ""
            "ordenes_permanentes.recordatorio" -> "NO"
            "presupuestos.umbral_alerta_porcentaje" -> 90
            else -> JSONObject.NULL
        }

        fun identifiers(table: String) = when (table) {
            "precios" -> listOf("producto_id", "fecha")
            "ajustes_cartera", "resumen_cartera" -> listOf("perfil_id")
            "proveedores_datos" -> listOf("proveedor")
            else -> listOf("id")
        }

        private fun aad(table: String, row: JSONObject, column: String): String {
            val id = identifiers(table).joinToString("/") {
                val part = row.get(it) as String
                require(part.isNotEmpty() && '|' !in part)
                if (table == "proveedores_datos") part else part.lowercase()
            }
            return "$PREFIX|$table|$id|$column"
        }

        private fun utc(text: String): String {
            val date = if (text.length == 10) {
                LocalDate.parse(text).atStartOfDay().atOffset(ZoneOffset.UTC)
            } else {
                val parsed = DateTimeFormatter.ISO_DATE_TIME.parse(text.replace(' ', 'T'))
                if (parsed.isSupported(ChronoField.OFFSET_SECONDS)) {
                    OffsetDateTime.from(parsed).withOffsetSameInstant(ZoneOffset.UTC)
                } else LocalDateTime.from(parsed).atOffset(ZoneOffset.UTC)
            }
            val micros = date.nano / 1000
            val fraction = when {
                micros == 0 -> ""
                else -> "." + micros.toString().padStart(6, '0')
            }
            return date.format(seconds) + fraction + "+00:00"
        }

        fun deviceCode(id: String, der: ByteArray): String {
            val hash = MessageDigest.getInstance("SHA-256")
            hash.update("$PREFIX|dispositivo|$id|".toByteArray())
            val first = ByteBuffer.wrap(hash.digest(der)).long
            return buildString {
                for (shift in 59 downTo 4 step 5) append(ALPHABET[(first ushr shift).toInt() and 31])
            }
        }

        fun openEnvelope(password: String, envelope: String): ByteArray = verified {
            val bytes = unpack(envelope)
            require(bytes.size == 76)
            val text = Normalizer.normalize(password, Normalizer.Form.NFC)
            require(text.codePointCount(0, text.length) >= 12)
            val spec = PBEKeySpec(text.toCharArray(), bytes.copyOf(16), ITERATIONS, 256)
            try {
                val secret = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
                try {
                    open(secret, bytes.copyOfRange(16, bytes.size), "$PREFIX|clave|$ITERATIONS")
                } finally {
                    secret.fill(0)
                }
            } finally {
                spec.clearPassword()
            }
        }

        private fun unpack(value: String): ByteArray {
            require(value.startsWith("v1."))
            return Base64.getDecoder().decode(value.substring(3))
        }

        private fun aes(key: ByteArray, iv: ByteArray, mode: Int, aad: String) =
            Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
                updateAAD(aad.toByteArray())
            }

        private fun open(key: ByteArray, bytes: ByteArray, aad: String): ByteArray {
            require(bytes.size >= 28)
            val cipher = aes(key, bytes.copyOf(12), Cipher.DECRYPT_MODE, aad)
            return cipher.doFinal(bytes, 12, bytes.size - 12)
        }

        private fun copyRow(row: JSONObject) = JSONObject().apply {
            row.keys().forEach { put(it, row.get(it)) }
        }

        // Android redondea los literales decimales al construir un JSONObject desde texto.
        fun parseJson(text: String): Any = verified {
            JsonReader(StringReader("[$text]")).use { reader ->
                reader.beginArray()
                val value = reader.readValue(0)
                reader.endArray()
                require(reader.peek() == JsonToken.END_DOCUMENT)
                value
            }
        }

        private fun JsonReader.readValue(depth: Int): Any {
            require(depth <= 128)
            return when (peek()) {
                JsonToken.BEGIN_ARRAY -> {
                    beginArray()
                    val array = JSONArray()
                    while (hasNext()) array.put(readValue(depth + 1))
                    endArray()
                    array
                }
                JsonToken.BEGIN_OBJECT -> {
                    beginObject()
                    val obj = JSONObject()
                    while (hasNext()) {
                        val name = nextName()
                        require(!obj.has(name))
                        obj.put(name, readValue(depth + 1))
                    }
                    endObject()
                    obj
                }
                JsonToken.STRING -> nextString()
                JsonToken.NUMBER -> BigDecimal(nextString())
                JsonToken.BOOLEAN -> nextBoolean()
                JsonToken.NULL -> { nextNull(); JSONObject.NULL }
                else -> throw IllegalArgumentException()
            }
        }

        fun json(value: Any): String = encode(value, false)

        // Conserva la forma de los enteros de la cola anterior sin perder fracciones de alta precisión.
        fun queueJson(row: JSONObject): String = encode(row, true)

        private fun encode(value: Any, queue: Boolean): String = when (value) {
            JSONObject.NULL -> "null"
            is JSONObject -> value.keys().asSequence().joinToString(",", "{", "}") {
                JSONObject.quote(it) + ":" + encode(value.get(it), queue)
            }
            is JSONArray -> (0 until value.length()).joinToString(",", "[", "]") { encode(value.get(it), queue) }
            is String -> JSONObject.quote(value)
            is BigDecimal -> if (queue && value.stripTrailingZeros().scale() <= 0) {
                try { value.longValueExact().toString() } catch (_: ArithmeticException) { value.toString() }
            } else value.toString()
            is Boolean, is Long, is Int -> value.toString()
            else -> throw IllegalArgumentException()
        }

        private inline fun <T> verified(block: () -> T): T = try {
            block()
        } catch (_: Exception) {
            throw IllegalArgumentException()
        }
    }
}
