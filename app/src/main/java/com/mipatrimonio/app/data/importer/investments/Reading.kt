package com.mipatrimonio.app.data.importer.investments

import com.mipatrimonio.app.data.importer.CsvParser
import com.mipatrimonio.app.domain.model.MoneyMath
import java.math.BigDecimal
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.text.Normalizer
import java.time.DateTimeException
import java.time.LocalDate

internal const val MAX_IMPORT_BYTES = 5 * 1024 * 1024

private val sinonimos = linkedMapOf(
    "fecha" to listOf("fecha", "date", "fecha operacion", "fecha valor", "fecha ejecucion"),
    "identificador" to listOf("identificador", "isin", "ticker", "simbolo", "codigo", "id"),
    "nombre" to listOf("nombre", "producto", "descripcion", "name"),
    "tipo_producto" to listOf("tipo producto", "clase", "tipo de producto"),
    "tipo_movimiento" to listOf("tipo movimiento", "movimiento", "operacion", "tipo"),
    "unidades" to listOf("unidades", "participaciones", "titulos", "acciones", "cantidad", "units"),
    "importe" to listOf("importe", "importe eur", "total", "amount", "importe total"),
    "moneda" to listOf("moneda", "divisa", "currency"),
    "comision" to listOf("comision", "comisiones", "fee", "gastos"),
    "retencion" to listOf("retencion", "tax", "withholding"),
    "nota" to listOf("nota", "notas", "comentario", "observaciones"),
    "cuenta" to listOf("cuenta", "cuenta liquidez", "cuenta de liquidez", "account"),
)

private fun aliases(vararg groups: String) = buildMap {
    for (group in groups) {
        val names = group.split('|')
        for (name in names) put(name, names.first().replace(' ', '_'))
    }
}

internal val TIPO_MOV = aliases(
    "compra|suscripcion|buy|aportacion", "venta|reembolso|sell", "dividendo|cupon|dividend|interes",
    "comision|fee|custodia", "saldo|valor|valoracion", "traspaso salida|traspaso de salida|traspaso origen",
    "traspaso entrada|traspaso de entrada|traspaso destino", "ajuste|ajuste de participaciones",
)

internal val TIPO_PROD = aliases(
    "fondo|fondo de inversion", "etf|etp", "accion|acciones", "cripto|criptomoneda",
    "commodity|materia prima|oro", "bono|renta fija", "pension|plan de pensiones",
    "efectivo|cuenta|cuenta corriente", "inmueble|piso|vivienda", "deuda|prestamo|hipoteca", "otro",
    "p2p|prestamos p2p|crowdfunding|crowdlending", "private equity",
)

private val spaces = Regex("""\s+""")

internal fun sinTildes(v: Any?) = Normalizer.normalize(v?.toString().orEmpty(), Normalizer.Form.NFKD)
    .filter { it.code < 128 }.replace('_', ' ').trim().lowercase().replace(spaces, " ")

private fun decode(bytes: ByteArray): String {
    require(bytes.size <= MAX_IMPORT_BYTES) { "El archivo supera los 5 MB." }
    for (charset in listOf(Charsets.UTF_8, charset("windows-1252"))) {
        try {
            return charset.newDecoder().decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
        } catch (_: CharacterCodingException) {
            continue
        }
    }
    return bytes.toString(Charsets.ISO_8859_1)
}

// CsvParser conserva columnas repetidas en headers. Por registro, las líneas dentro de
// comillas no alteran el número de fila y no se pierde el primer valor de una columna.
private fun csv(text: String, separator: Char): Sequence<Pair<Int, List<String>>> = sequence {
    var start = 0
    var row = 1
    var quoted = false
    var fieldStart = true
    for (i in 0..text.length) {
        val c = text.getOrNull(i)
        if (c == null || c == '\n' && !quoted) {
            if (i > start) {
                val fields = CsvParser.parse(text.substring(start, i), separator).headers
                if (fields.any { it.isNotBlank() }) yield(row to fields)
            }
            row++
            start = i + 1
            fieldStart = true
        } else {
            if (c == '"' && (quoted || fieldStart)) quoted = !quoted
            fieldStart = c == separator || c == '"' && !quoted
        }
    }
}

internal data class Lote(val fecha: String, val coste: BigDecimal, val valor: BigDecimal)

private val miles = Regex("""-?\d{1,3}(?:\.\d{3})+""")
private val fechaFiscal = Regex("""(\d{1,2})[/-](\d{1,2})[/-](\d{4})""")

private fun numeroEs(value: String): BigDecimal {
    val s = value.trim().filterNot { it in " \u00a0€" }
    val decimal = if (',' in s || miles.matches(s)) s.replace(".", "").replace(',', '.') else s
    return decimal.toBigDecimalOrNull()?.takeIf { it.scale() in -324..324 } ?: BigDecimal.ZERO
}

private fun euros(value: BigDecimal) = MoneyMath.toDecimal(MoneyMath.toMinor(value, "EUR"), "EUR")

internal fun leerCsvMyInvestor(contenido: ByteArray): Pair<List<Lote>, List<Pair<String, BigDecimal>>> {
    val text = decode(contenido).replace("\r\n", "\n").replace('\r', '\n')
    val sep = if (text.count { it == ';' } >= text.count { it == ',' }) ';' else ','
    val rows = csv(text, sep).iterator()
    val lots = mutableListOf<Lote>()
    val sales = mutableListOf<Pair<String, BigDecimal>>()
    if (!rows.hasNext()) return lots to sales
    val headers = rows.next().second.map { it.trim().lowercase() }
    fun column(default: Int, vararg names: String) =
        headers.indexOfFirst { header -> names.any { it in header } }.takeIf { it >= 0 } ?: default
    val date = column(0, "fecha")
    val cost = column(1, "inversion", "inversión", "coste")
    val value = column(2, "valor")
    for ((_, cells) in rows) {
        if (cells.size <= maxOf(date, cost, value)) continue
        val (d, m, y) = fechaFiscal.find(cells[date])?.destructured ?: continue
        val day = "$y-${m.padStart(2, '0')}-${d.padStart(2, '0')}"
        val paid = numeroEs(cells[cost])
        val market = numeroEs(cells[value])
        if (paid.signum() <= 0 && market.signum() <= 0) {
            val result = numeroEs(cells.getOrNull(3).orEmpty())
            if (result.signum() != 0) sales += day to euros(result)
        } else {
            lots += Lote(day, euros(paid), euros(market))
        }
    }
    return lots.sortedBy { it.fecha } to sales
}

internal typealias InvestmentRows = List<Pair<Int, Map<String, Any?>>>

internal class InvestmentTable(private val excel: Boolean) {
    private var columns: Map<String, Int>? = null
    private val rows = mutableListOf<Pair<Int, Map<String, Any?>>>()

    fun add(row: Int, values: Map<Int, Any>) {
        if (values.values.none { it.toString().isNotBlank() }) return
        val index = columns
        if (index != null) {
            rows += row to index.mapValues { values[it.value] }
            return
        }
        val header = values.mapValues { sinTildes(it.value) }.toSortedMap()
        val found = mutableMapOf<String, Int>()
        for ((key, names) in sinonimos) {
            header.entries.firstOrNull { it.value in names && it.key !in found.values }?.let { found[key] = it.key }
        }
        val missing = listOf("fecha", "tipo_movimiento", "importe") - found.keys
        require(missing.isEmpty()) {
            "No encuentro las columnas ${missing.joinToString()}. La primera fila tiene que ser la " +
                "cabecera de la plantilla: ${sinonimos.keys.joinToString(";")}"
        }
        columns = found
    }

    fun finish(): InvestmentRows {
        require(columns != null) { "No hay ninguna fila con datos." }
        require(rows.isNotEmpty()) {
            if (excel) "La hoja «Movimientos» está vacía: solo tiene la cabecera. Las filas de la hoja " +
                "«Ejemplo» son de muestra y no se importan; escribe tus operaciones en «Movimientos», " +
                "debajo de la cabecera, guarda el archivo y vuelve a subirlo."
            else "Solo hay cabecera: escribe tus operaciones debajo, una por fila."
        }
        return rows
    }
}

private fun ByteArray.startsWith(vararg bytes: Int) =
    size >= bytes.size && bytes.indices.all { this[it] == bytes[it].toByte() }

internal fun leerTabla(nombre: String, contenido: ByteArray): InvestmentRows {
    require(contenido.size <= MAX_IMPORT_BYTES) { "El archivo supera los 5 MB." }
    require(!contenido.startsWith(0xD0, 0xCF, 0x11, 0xE0)) {
        "Es un Excel antiguo (.xls). Guárdalo como .xlsx y vuelve a elegirlo."
    }
    // Algunos gestores de archivos no dan la extensión.
    val excel = nombre.substringAfterLast('.', "").lowercase() in setOf("xlsx", "xlsm") || contenido.startsWith(0x50, 0x4B, 3, 4)
    val table = InvestmentTable(excel)
    if (excel) {
        readWorkbook(contenido, table)
    } else {
        val text = decode(contenido).replace("\r\n", "\n").replace('\r', '\n')
            .replace(Regex("(?m)^\\s*```[a-zA-Z]*\\s*$"), "").trim()
        require(text.isNotEmpty()) { "El texto está vacío." }
        val header = text.substringBefore('\n')
        val sep = listOf(';', '\t', ',').maxBy { delim -> header.count { it == delim } }
        for ((row, cells) in csv(text, sep)) table.add(row, cells.indices.associateWith { cells[it] })
    }
    return table.finish()
}

private val iso = Regex("""^(\d{4})-(\d{1,2})-(\d{1,2})""")
private val local = Regex("""^(\d{1,2})[/.-](\d{1,2})[/.-](\d{2,4})""")

internal fun leeFecha(v: Any?): String? {
    val text = v?.toString()?.trim() ?: return null
    val parts = iso.find(text)?.groupValues?.drop(1)
        ?: local.find(text)?.groupValues?.drop(1)?.reversed() ?: return null
    val year = parts.first().toInt() + if (parts.first().length == 2) 2000 else 0
    return try {
        if (year == 0) null else LocalDate.of(year, parts[1].toInt(), parts[2].toInt()).toString()
    } catch (_: DateTimeException) {
        null
    }
}

private val ambiguous = Regex("""[-+]?[1-9]\d{0,2}([.,])\d{3}""")
private val currency = Regex("EUR", RegexOption.IGNORE_CASE)

private fun clean(v: String) = v.filterNot { it.isWhitespace() || it in "€$" }
    .replace(currency, "").replace('−', '-')

private fun parse(v: String) = if (v.all { it in "0123456789.,+-" }) MoneyMath.parse(v) else null

internal fun separadorDecimal(valores: Iterable<Any?>): Char? {
    val seen = mutableSetOf<Char>()
    for (v in valores) {
        if (v !is String) continue
        val s = clean(v)
        if (ambiguous.matches(s) || parse(s.replace("%", "")) == null) continue
        val signs = s.filter { it in ".," }
        if (signs.isNotEmpty()) {
            seen += when {
                signs.length == 1 || signs.first() != signs.last() -> signs.last()
                signs.first() == '.' -> ','
                else -> '.'
            }
        }
    }
    return seen.singleOrNull()
}

internal fun leeNumero(
    v: Any?, decimal: Char? = null, dinero: Boolean = true, negativo: Boolean = true,
): BigDecimal? {
    if (v == null || v is String && v.isBlank()) return null
    val number = if (v is BigDecimal) v else {
        var s = clean(v.toString())
        val sep = ambiguous.matchEntire(s)?.groupValues?.get(1)
        if (sep != null) {
            require(decimal != (if (dinero) sep.single() else null)) {
                "El número «$v» se puede leer de dos formas. Escríbelo sin separador " +
                    "de miles o, si son decimales, con un cero más al final."
            }
            if (decimal != sep.single()) s = s.replace(sep, "")
        }
        requireNotNull(parse(s)) { "El número «$v» no se entiende." }
    }
    require(negativo || number.signum() >= 0) { "El número «$v» no puede ser negativo." }
    return number.abs()
}
