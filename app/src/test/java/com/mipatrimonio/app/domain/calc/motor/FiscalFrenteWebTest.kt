package com.mipatrimonio.app.domain.calc.motor

import java.util.zip.GZIPInputStream
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FiscalFrenteWebTest {
    private fun convertir(valor: Any?): Any? = when (valor) {
        is JSONObject -> valor.keys().asSequence().associateWith { convertir(valor.get(it)) }
        is JSONArray -> List(valor.length()) { convertir(valor.get(it)) }
        JSONObject.NULL -> null
        else -> valor
    }

    @Suppress("UNCHECKED_CAST")
    @Test fun informesYCsvCompletos() {
        val datos = checkNotNull(javaClass.classLoader?.getResourceAsStream("casos_renta.json.gz"))
        val casos = GZIPInputStream(datos).bufferedReader().use { convertir(JSONArray(it.readText())) }
        val errores = compararRenta(casos as List<Campos>)
        assertTrue(errores.take(10).joinToString("\n"), errores.isEmpty())
    }
}
