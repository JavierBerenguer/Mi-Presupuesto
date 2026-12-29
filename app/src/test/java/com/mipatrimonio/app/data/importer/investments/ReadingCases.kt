package com.mipatrimonio.app.data.importer.investments

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal object ReadingCases {
    fun numbersAndDates() {
        check(leeFecha("10/03/25") == "2025-03-10")
        check(leeFecha("31/02/2025") == null)
        check(leeNumero("1.234") == 1234.toBigDecimal())
        check(runCatching { leeNumero("1.234", dinero = false) }.exceptionOrNull() is IllegalArgumentException)
        check(leeNumero("1.234", '.', dinero = false) == "1.234".toBigDecimal())
        check(leeNumero("1.234", ',') == 1234.toBigDecimal())
        check(separadorDecimal(listOf("1,234", "1.234,5")) == ',')
        check(runCatching { leeNumero("1.234", '.') }.exceptionOrNull() is IllegalArgumentException)
    }

    fun text() {
        for (sep in listOf(';', ',', '\t')) {
            val text = "```csv\nFecha;Operación;Total;Nota\n\n10/03/25;Suscripción;100;\"a;b\nc\"\n31/02/25;Venta;1;\n```"
            val rows = leerTabla("a.csv", text.replace(';', sep).toByteArray(charset("windows-1252")))
            check(rows.map { it.first } == listOf(3, 4))
            check(rows.first().second["nota"] == "a${sep}b\nc")
            check(rows.first().second["tipo_movimiento"] == "Suscripción")
        }
        val csv = "Fecha fiscal;Inversión;Valor;Resultado\n10/3/2025;1.000;1.001,2;1,2\n9/3/2025;0;0;-5"
        val (lots, sales) = leerCsvMyInvestor(csv.toByteArray())
        check(lots.single().coste.toPlainString() == "1000.00")
        check(sales.single().second.toPlainString() == "-5.00")
    }

    private fun workbook(prefix: String = "") = ByteArrayOutputStream().apply {
        ZipOutputStream(this).use { zip ->
            fun part(name: String, data: String) {
                zip.putNextEntry(ZipEntry("xl/$name"))
                zip.write(data.toByteArray())
                zip.closeEntry()
            }
            part("workbook.xml", prefix + """<workbook xmlns:r="urn:id"><sheets>
                <sheet name="Ejemplo" r:id="one"/><sheet name="Movimientos" r:id="two"/>
                </sheets></workbook>""")
            part("_rels/workbook.xml.rels", """<Relationships>
                <Relationship Id="two" Target="worksheets/sheet2.xml"/></Relationships>""")
            part("styles.xml", """<styleSheet><cellXfs><xf numFmtId="0"/><xf numFmtId="14"/></cellXfs></styleSheet>""")
            part("sharedStrings.xml", """<sst><si><r><t>Fe</t></r><r><t>cha</t></r></si></sst>""")
            part("worksheets/sheet2.xml", """<worksheet><sheetData>
                <row r="2"><c r="A2" t="s"><v>0</v></c>
                <c r="C2" t="inlineStr"><is><t>Tipo</t></is></c><c r="E2" t="inlineStr"><is><t>Importe</t></is></c></row>
                <row r="5"><c r="A5" s="1"><v>45292.5</v></c><c r="C5" t="inlineStr"><is><t>Compra</t></is></c>
                <c r="E5"><v>1.234</v></c></row>
                </sheetData></worksheet>""")
        }
    }.toByteArray()

    fun excel() {
        val (line, row) = leerTabla("hoja.XLSX", workbook()).single()
        check(line == 5 && row["fecha"] == "2024-01-01")
        check(row["tipo_movimiento"] == "Compra")
        check(leeNumero(row["importe"]) == "1.234".toBigDecimal())
    }

    fun invalid() {
        fun rejected(data: ByteArray) =
            runCatching { leerTabla("datos.xlsx", data) }.exceptionOrNull() as IllegalArgumentException
        check(rejected(byteArrayOf(1, 2)) is InvalidWorkbook)
        check(rejected(workbook("<!DOCTYPE workbook>")) is InvalidWorkbook)
        check("5 MB" in rejected(ByteArray(MAX_IMPORT_BYTES + 1)).message.orEmpty())
        val huge = ByteArrayOutputStream()
        ZipOutputStream(huge).use { zip ->
            zip.putNextEntry(ZipEntry("irrelevante"))
            val chunk = ByteArray(1024 * 1024)
            repeat(51) { zip.write(chunk) }
        }
        check("50 MB" in rejected(huge.toByteArray()).message.orEmpty())
    }
}
