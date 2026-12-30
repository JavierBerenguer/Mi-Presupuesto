package com.mipatrimonio.app.data.export

import java.io.ByteArrayOutputStream
import java.io.Writer
import java.math.BigDecimal
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** En el mismo orden que `cellXfs`. */
internal enum class XlsxStyle { TEXT, HEADING, DATE, NUMBER, PERCENT }

internal data class XlsxColumn(val title: String, val width: Int, val style: XlsxStyle = XlsxStyle.TEXT)

internal data class XlsxSheet(
    val name: String,
    val columns: List<XlsxColumn>,
    val rows: List<List<Any?>>,
    val minimumRows: Int = 1,
)

private const val SHEET_NS = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
private const val REL_NS = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
private const val PACKAGE_NS = "http://schemas.openxmlformats.org/package/2006"
private const val SHEET_TYPE = "application/vnd.openxmlformats-officedocument.spreadsheetml"

internal fun writeXlsx(sheets: List<XlsxSheet>): ByteArray {
    val output = ByteArrayOutputStream()
    ZipOutputStream(output).use { zip ->
        val writer = zip.bufferedWriter(Charsets.UTF_8)
        fun part(path: String, content: Writer.() -> Unit) {
            zip.putNextEntry(ZipEntry(path))
            writer.write("<?xml version=\"1.0\" encoding=\"UTF-8\"?>")
            writer.content()
            writer.flush()
            zip.closeEntry()
        }
        part("[Content_Types].xml") {
            write("""<Types xmlns="$PACKAGE_NS/content-types">
                <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                <Default Extension="xml" ContentType="application/xml"/>
                <Override PartName="/xl/workbook.xml" ContentType="$SHEET_TYPE.sheet.main+xml"/>
                <Override PartName="/xl/styles.xml" ContentType="$SHEET_TYPE.styles+xml"/>""")
            sheets.indices.forEach { write("""<Override PartName="/xl/worksheets/sheet${it + 1}.xml" ContentType="$SHEET_TYPE.worksheet+xml"/>""") }
            write("</Types>")
        }
        part("_rels/.rels") {
            write("""<Relationships xmlns="$PACKAGE_NS/relationships">
                <Relationship Id="rId1" Type="$REL_NS/officeDocument" Target="xl/workbook.xml"/>
                </Relationships>""")
        }
        part("xl/workbook.xml") {
            write("""<workbook xmlns="$SHEET_NS" xmlns:r="$REL_NS"><sheets>""")
            sheets.forEachIndexed { index, sheet ->
                val id = index + 1
                write("""<sheet name="${xmlText(sheet.name)}" sheetId="$id" r:id="rId$id"/>""")
            }
            write("</sheets></workbook>")
        }
        part("xl/_rels/workbook.xml.rels") {
            write("""<Relationships xmlns="$PACKAGE_NS/relationships">""")
            sheets.indices.forEach {
                val id = it + 1
                write("""<Relationship Id="rId$id" Type="$REL_NS/worksheet" Target="worksheets/sheet$id.xml"/>""")
            }
            write("""<Relationship Id="styles" Type="$REL_NS/styles" Target="styles.xml"/></Relationships>""")
        }
        part("xl/styles.xml") { write(stylesXml) }
        sheets.forEachIndexed { index, sheet ->
            part("xl/worksheets/sheet${index + 1}.xml") { writeSheet(sheet) }
        }
    }
    return output.toByteArray()
}

private fun Writer.writeSheet(sheet: XlsxSheet) {
    write("""<worksheet xmlns="$SHEET_NS"><sheetViews><sheetView workbookViewId="0">
        <pane ySplit="1" topLeftCell="A2" activePane="bottomLeft" state="frozen"/>
        <selection pane="bottomLeft" activeCell="A2" sqref="A2"/>
        </sheetView></sheetViews><cols>""")
    sheet.columns.forEachIndexed { index, column ->
        val number = index + 1
        write("""<col min="$number" max="$number" width="${column.width}" customWidth="1"/>""")
    }
    write("""</cols><sheetData><row r="1" ht="22" customHeight="1">""")
    sheet.columns.forEachIndexed { index, column -> writeCell(1, index, XlsxStyle.HEADING, column.title) }
    write("</row>")
    for (row in 2..maxOf(sheet.minimumRows, sheet.rows.size + 1)) {
        val values = sheet.rows.getOrNull(row - 2)
        write("""<row r="$row">""")
        sheet.columns.forEachIndexed { index, column ->
            writeCell(row, index, column.style, values?.get(index))
        }
        write("</row>")
    }
    write("</sheetData></worksheet>")
}

private fun Writer.writeCell(row: Int, column: Int, style: XlsxStyle, value: Any?) {
    if ((value == null || value == "") && style == XlsxStyle.TEXT) return
    val address = "${'A' + column}$row"
    val cell = "<c r=\"$address\" s=\"${style.ordinal}\""
    when (value) {
        null -> write("$cell/>")
        is String -> write("""$cell t="inlineStr"><is><t xml:space="preserve">${xmlText(value)}</t></is></c>""")
        is BigDecimal -> write("$cell><v>${value.toPlainString()}</v></c>")
        is LocalDate -> {
            val days = ChronoUnit.DAYS.between(LocalDate.of(1899, 12, 31), value)
            // Excel reserva el día 60 para el 29/02/1900.
            write("$cell><v>${if (days >= 60) days + 1 else days}</v></c>")
        }
        else -> error("Tipo de celda no admitido")
    }
}

private fun xmlText(value: String): String = buildString {
    var index = 0
    while (index < value.length) {
        val code = value.codePointAt(index)
        index += Character.charCount(code)
        when (code) {
            '&'.code -> append("&amp;")
            '<'.code -> append("&lt;")
            '>'.code -> append("&gt;")
            '"'.code -> append("&quot;")
            '\r'.code -> append("&#13;")
            9, 10, in 32..0xD7FF, in 0xE000..0xFFFD, in 0x10000..0x10FFFF -> appendCodePoint(code)
        }
    }
}

private val stylesXml = """
    <styleSheet xmlns="$SHEET_NS">
      <numFmts count="2">
        <numFmt numFmtId="164" formatCode="DD/MM/YYYY"/>
        <numFmt numFmtId="165" formatCode="#,##0.00######"/>
      </numFmts>
      <fonts count="2">
        <font><sz val="11"/><name val="Calibri"/></font>
        <font><b/><color rgb="FFFFFFFF"/></font>
      </fonts>
      <fills count="3">
        <fill><patternFill patternType="none"/></fill>
        <fill><patternFill patternType="gray125"/></fill>
        <fill><patternFill patternType="solid"><fgColor rgb="FF2A78D6"/></patternFill></fill>
      </fills>
      <borders count="1"><border/></borders>
      <cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs>
      <cellXfs count="5">
        <xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/>
        <xf numFmtId="0" fontId="1" fillId="2" borderId="0" xfId="0" applyFont="1" applyFill="1" applyAlignment="1">
          <alignment vertical="center"/>
        </xf>
        <xf numFmtId="164" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/>
        <xf numFmtId="165" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/>
        <xf numFmtId="10" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/>
      </cellXfs>
      <cellStyles count="1"><cellStyle name="Normal" xfId="0" builtinId="0"/></cellStyles>
    </styleSheet>
""".trimIndent()
