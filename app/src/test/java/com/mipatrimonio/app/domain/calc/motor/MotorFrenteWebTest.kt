package com.mipatrimonio.app.domain.calc.motor

import java.io.File
import java.io.InputStream
import java.util.zip.GZIPInputStream
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MotorFrenteWebTest {
    @Test fun inventados() = comprobar(checkNotNull(javaClass.classLoader?.getResourceAsStream("casos_motor.json.gz")), false)

    @Test fun reales() {
        val ruta = System.getenv("MOTOR_WEB_REAL")
        assumeTrue(ruta != null)
        comprobar(File(checkNotNull(ruta)).inputStream(), true)
    }

    private fun convertir(v: Any?): Any? = when (v) {
        is JSONObject -> v.keys().asSequence().associateWith { convertir(v.get(it)) }
        is JSONArray -> List(v.length()) { convertir(v.get(it)) }
        JSONObject.NULL -> null
        else -> v
    }

    private fun comprobar(datos: InputStream, privado: Boolean) {
        val json = GZIPInputStream(datos).bufferedReader().use { JSONObject(it.readText()) }
        val raiz = json.keys().asSequence().associateWith { convertir(json.get(it)) }
        assertTrue(json.getJSONArray("casos").length() > 0)
        val errores = compararCasos(raiz, null)
        assertTrue(if (privado) "${errores.size} diferencias" else errores.take(10).joinToString("\n"), errores.isEmpty())
    }
}
