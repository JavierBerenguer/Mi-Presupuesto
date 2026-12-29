package com.mipatrimonio.app.data.importer.investments

import com.mipatrimonio.app.domain.calc.motor.diferencias
import java.io.IOException
import java.time.LocalDate
import java.util.Base64
import java.util.zip.GZIPInputStream
import org.json.JSONArray
import org.json.JSONObject

/**
 * Los casos de la web (rumbo-main/tests/generar_importar.py) por el importador de la app. Al regenerarlos hay que
 * regenerar también cómo quedan en la nube, con generadores/importar_nube.py.
 */
@Suppress("UNCHECKED_CAST")
internal class ImportCases(val root: Registro = plain(resource("casos_importar.json.gz")) as Registro) {
    companion object {
        fun resource(name: String) = checkNotNull(ImportCases::class.java.classLoader?.getResourceAsStream(name)).let {
            JSONObject(GZIPInputStream(it).bufferedReader().readText())
        }

        private fun plain(value: Any?): Any? = when (value) {
            is JSONObject -> value.keys().asSequence().associateWith { plain(value.get(it)) }
            is JSONArray -> List(value.length()) { plain(value.get(it)) }
            JSONObject.NULL -> null
            else -> value
        }
    }

    private fun Any?.rows() = this as? List<Registro> ?: emptyList()
    private fun Any?.quotes(): PreciosImportacion =
        (this as? Registro).orEmpty().mapValues { it.value.toString().toBigDecimal() }

    private fun Registro.portfolio() = CarteraImportacion(this["productos"].rows(), this["movimientos"].rows(), this["valoraciones"].rows())

    val market = object : MercadoImportacion {
        private val series = (root["series"] as Registro).mapValues { it.value.quotes() }
        private val rates = (root["cambios"] as Registro).mapValues { it.value.quotes() }
        override suspend fun buscar(identificador: String): Registro? {
            val id = identificador.trim().uppercase()
            if (id in root["sinRed"] as List<*>) throw IOException()
            return (root["buscador"] as Registro)[id].rows().firstOrNull()
        }
        override suspend fun serie(producto: Registro) = series[producto["codigo"]].orEmpty()
        override suspend fun cambio(moneda: String) = rates[moneda].orEmpty()
    }

    val cases = root["casos"].rows().associateBy { it["nombre"].toString() }

    fun files(case: Registro) = (case["archivos"] as List<List<String>>).map { it[0] to Base64.getDecoder().decode(it[1]) }

    /** Lo que contesta el caso sobre el traspaso que enseña la vista previa. */
    fun answers(case: Registro, preview: Registro): Map<String, Registro> {
        val answer = case["respuesta"] as Registro? ?: return emptyMap()
        val ref = preview["traspasosMyInvestor"].rows().firstOrNull()?.get("ref")?.toString() ?: return emptyMap()
        return mapOf(ref to if (answer["origen"] == "#destino") answer + ("origen" to ref) else answer)
    }

    suspend fun compare(name: String?): List<String> = buildList {
        val cases = cases.values.filter { name == null || name in it["nombre"].toString() }
        check(cases.isNotEmpty())
        for (case in cases) {
            val at = case["nombre"].toString()
            val files = files(case)
            var ids = 0
            suspend fun run(portfolio: CarteraImportacion, answers: Map<String, Registro>) = importarInversiones(
                portfolio, market, case["cuentas"]?.rows(), case["origen"] == "myinvestor", files, case["texto"] as String?,
                answers, { "#${++ids}" }, LocalDate.parse(root["hoy"].toString()))
            suspend fun answered(portfolio: CarteraImportacion): ResultadoImportacion {
                val start = ids
                val first = run(portfolio, emptyMap())
                val answers = answers(case, first.previa)
                if (answers.isEmpty()) return first
                ids = start
                return run(portfolio, answers)
            }
            try {
                val once = answered((root["cartera"] as Registro).portfolio())
                addAll(diferencias("$at previa", web(case["previa"]), plain(once.previa - "completados")))
                addAll(diferencias("$at después", case["despues"], plain(once.cartera)))
                val twice = answered(once.cartera)
                val repeated = case["repetida"] as Registro
                addAll(diferencias("$at repetida", web(repeated["informe"]), plain((twice.previa - "completados").filterKeys { it in repeated["informe"] as Registro })))
                addAll(diferencias("$at cartera repetida", repeated["cartera"], plain(twice.cartera)))
            } catch (e: IllegalArgumentException) {
                if (case["error"]?.toString()?.enElMovil() != e.message) add("$at error web=${case["error"]} app=${e.message}")
            }
        }
    }

    /** El informe de la web sin lo que solo usa con Neverless, y con los textos que en el móvil cambian. */
    private fun web(value: Any?): Any? = when (value) {
        is Map<*, *> -> (value - soloWeb).mapValues { web(it.value) }
        is List<*> -> value.map(::web)
        is String -> value.enElMovil()
        else -> value
    }

    private fun String.enElMovil() = replace("No están en Mi Patrimonio", "No está en la app")
        .replace("No está en Mi Patrimonio", "No está en la app")
        .replace(" y vuelve a pulsar «Previsualizar»: suele bastar con intentarlo otra vez.", " e inténtalo otra vez.")
        .replace(" (en «Saldos y valores»)", "").replace(": anótalo en «Inmuebles, deudas y otros»", "")
        .replace(Regex(" Para (vender|traspasar)lo todo, pulsa «Todas»[.]"), "")

    private val soloWeb = setOf("cambiados", "saldosNeverless", "saldosNeverlessDistintos", "unidadesNeverless", "totales")

    private fun plain(value: Any?): Any? = when (value) {
        is CarteraImportacion -> plain(mapOf("productos" to value.productos, "movimientos" to value.movimientos, "valoraciones" to value.valoraciones))
        is Map<*, *> -> value.mapValues { plain(it.value) }
        is List<*> -> value.map(::plain)
        else -> value
    }
}
