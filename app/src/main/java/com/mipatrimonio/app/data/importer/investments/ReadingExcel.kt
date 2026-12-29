package com.mipatrimonio.app.data.importer.investments

import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.util.zip.ZipInputStream

internal class InvalidWorkbook(cause: Throwable? = null) :
    IllegalArgumentException("No se ha podido leer el archivo de Excel.", cause)

internal interface WorkbookVisitor {
    fun start(tag: String, attribute: (String) -> String?) {}
    fun end(tag: String) {}
    fun text(value: String) {}
}

private const val MAX_INFLATED = 50 * 1024 * 1024

private fun unzip(content: ByteArray): Map<String, ByteArray> {
    val files = mutableMapOf<String, ByteArray>()
    val buffer = ByteArray(8192)
    var remaining = MAX_INFLATED
    ZipInputStream(content.inputStream()).use { zip ->
        while (true) {
            val name = zip.nextEntry?.name ?: break
            val keep = name in setOf("xl/workbook.xml", "xl/_rels/workbook.xml.rels", "xl/styles.xml", "xl/sharedStrings.xml") ||
                name.startsWith("xl/worksheets/") && name.endsWith(".xml")
            val output = if (keep) ByteArrayOutputStream() else null
            while (true) {
                val count = zip.read(buffer)
                if (count < 0) break
                remaining -= count
                require(remaining >= 0) { "El Excel supera los 50 MB al descomprimirlo." }
                output?.write(buffer, 0, count)
            }
            if (output != null && files.put(name, output.toByteArray()) != null) throw InvalidWorkbook()
        }
    }
    return files
}

private class Workbook : WorkbookVisitor {
    var relation: String? = null
    var use1904 = false
    var sheet: String? = null

    override fun start(tag: String, attribute: (String) -> String?) {
        when (tag) {
            "workbookPr" -> use1904 = attribute("date1904") in listOf("1", "true")
            "sheet" -> if (relation == null || attribute("name") == "Movimientos") {
                relation = attribute("id") ?: throw InvalidWorkbook()
            }
            "Relationship" -> if (attribute("Id") == relation) {
                val target = attribute("Target") ?: throw InvalidWorkbook()
                sheet = if (target.startsWith('/')) target.drop(1) else "xl/$target"
            }
        }
    }
}

private class DateStyles : WorkbookVisitor {
    private val dateFormats = (14..22).toMutableSet().apply {
        addAll(27..36)
        addAll(45..47)
        addAll(50..58)
    }
    private var inCells = false
    private var index = 0
    val styles = mutableSetOf<Int>()

    override fun start(tag: String, attribute: (String) -> String?) {
        when (tag) {
            "cellXfs" -> inCells = true
            "numFmt" -> {
                val code = attribute("formatCode").orEmpty().substringBefore(';')
                    .replace(Regex("""".*?"|\[[^\]]*\]|\\."""), "")
                if (code.any { it.lowercaseChar() in "ymdhs" }) {
                    attribute("numFmtId")?.toIntOrNull()?.let { dateFormats += it }
                }
            }
            "xf" -> if (inCells) {
                if (attribute("numFmtId")?.toIntOrNull() in dateFormats) styles += index
                index++
            }
        }
    }

    override fun end(tag: String) {
        if (tag == "cellXfs") inCells = false
    }
}

private class SharedStrings : WorkbookVisitor {
    val strings = mutableListOf<String>()
    private val value = StringBuilder()
    private var reading = false

    override fun start(tag: String, attribute: (String) -> String?) {
        if (tag == "t") reading = true
    }

    override fun text(value: String) {
        if (reading) this.value.append(value)
    }

    override fun end(tag: String) {
        if (tag == "t") reading = false
        if (tag == "si") {
            strings += value.toString()
            value.clear()
        }
    }
}

private class Sheet(
    val table: InvestmentTable,
    val use1904: Boolean,
    val dates: Set<Int>,
    val strings: List<String>,
) : WorkbookVisitor {
    private var row = 0
    private var column = 0
    private val cells = mutableMapOf<Int, Any>()
    private var type: String? = null
    private var date = false
    private var reading = false
    private val value = StringBuilder()

    override fun start(tag: String, attribute: (String) -> String?) {
        when (tag) {
            "row" -> {
                row = attribute("r")?.toIntOrNull() ?: row + 1
                column = 0
                cells.clear()
            }
            "c" -> {
                val letters = attribute("r")?.takeWhile { it in 'A'..'Z' }
                if (!letters.isNullOrEmpty()) {
                    column = letters.fold(0) { number, ch -> 26 * number + (ch - 'A') + 1 } - 1
                }
                type = attribute("t")
                date = (attribute("s")?.toIntOrNull() ?: 0) in dates
                value.clear()
            }
            "v", "t" -> reading = true
        }
    }

    override fun text(value: String) {
        if (reading) this.value.append(value)
    }

    override fun end(tag: String) {
        when (tag) {
            "v", "t" -> reading = false
            "c" -> {
                if (value.isNotEmpty()) cells[column] = cell(value.toString())
                column++
            }
            "row" -> table.add(row, cells)
        }
    }

    private fun cell(text: String): Any {
        if (type == "s") return strings.getOrNull(text.toInt()) ?: throw InvalidWorkbook()
        if (type != null && type != "n") return text
        val number = text.toBigDecimal()
        if (number.scale() !in -324..324) throw InvalidWorkbook()
        if (!date) return number
        val days = number.toLong()
        // Excel reserva el día 60 para el ficticio 29/02/1900.
        val epoch = when {
            use1904 -> LocalDate.of(1904, 1, 1)
            days < 60 -> LocalDate.of(1899, 12, 31)
            else -> LocalDate.of(1899, 12, 30)
        }
        return epoch.plusDays(days).toString()
    }
}

internal fun readWorkbook(content: ByteArray, table: InvestmentTable) {
    try {
        val parts = unzip(content)
        val workbook = Workbook()
        parseWorkbookXml(parts.getValue("xl/workbook.xml"), workbook)
        parseWorkbookXml(parts.getValue("xl/_rels/workbook.xml.rels"), workbook)
        val styles = DateStyles()
        parts["xl/styles.xml"]?.let { parseWorkbookXml(it, styles) }
        val shared = SharedStrings()
        parts["xl/sharedStrings.xml"]?.let { parseWorkbookXml(it, shared) }
        val sheet = Sheet(table, workbook.use1904, styles.styles, shared.strings)
        parseWorkbookXml(parts.getValue(workbook.sheet ?: throw InvalidWorkbook()), sheet)
    } catch (e: NumberFormatException) {
        throw InvalidWorkbook(e)
    } catch (e: IllegalArgumentException) {
        throw e
    } catch (e: Exception) {
        throw InvalidWorkbook(e)
    }
}
