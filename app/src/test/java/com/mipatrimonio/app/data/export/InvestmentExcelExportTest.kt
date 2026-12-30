package com.mipatrimonio.app.data.export

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.db.SyncMovimientoEntity
import com.mipatrimonio.app.data.db.SyncProductoEntity
import com.mipatrimonio.app.data.db.SyncValoracionEntity
import com.mipatrimonio.app.data.importer.investments.CarteraImportacion
import com.mipatrimonio.app.data.importer.investments.MercadoImportacion
import com.mipatrimonio.app.data.importer.investments.Registro
import com.mipatrimonio.app.data.importer.investments.importarInversiones
import com.mipatrimonio.app.data.importer.investments.leerTabla
import com.mipatrimonio.app.data.importer.investments.num
import com.mipatrimonio.app.data.sync.LOCAL_PROFILE
import com.mipatrimonio.app.data.sync.PortfolioEditor
import com.mipatrimonio.app.domain.model.MoneyMath
import com.mipatrimonio.app.testutil.SettingsStoreRule
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.util.zip.ZipInputStream
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class InvestmentExcelExportTest {
    @get:Rule val settings = SettingsStoreRule()

    private val fixture by lazy {
        JSONObject(requireNotNull(javaClass.getResource("/export/casos_excel.json")).readText())
    }
    private val source get() = fixture.getJSONObject("cartera")
    private val products get() = source.records("productos")
    private val movements get() = source.records("movimientos").mapIndexed { i, row -> row + ("id" to "m$i") }
    private val valuations get() = source.records("valoraciones")
    private val account get() = fixture.getJSONObject("cuenta")

    @Test fun coincideConLaWebYConservaTextoYCantidades() {
        val sheets = exportSheets()
        val web = fixture.getJSONObject("hojas")
        for (sheet in sheets) {
            val expected = web.getJSONArray(sheet.name)
            val actual = listOf(sheet.columns.map { it.title }) + sheet.rows
            assertEquals(expected.length(), actual.size)
            actual.forEachIndexed { index, row ->
                val reference = expected.getJSONArray(index)
                assertEquals(reference.length(), row.size)
                assertEquals(List(reference.length()) { normalized(reference.opt(it)) }, row.map(::normalized))
            }
        }

        val bytes = writeXlsx(sheets)
        val rows = leerTabla("export.xlsx", bytes).map { it.second }
        assertEquals(BigDecimal("10.1234567891"), rows.first()["unidades"])
        assertEquals(account.getString("nombre"), rows.first()["cuenta"])
        assertEquals("Uno & <dos> 🚀\nTres", rows.first()["nota"])
        val dividends = rows.filter { it["tipo_movimiento"] == "dividendo" }
        assertEquals("=1+1", dividends.first()["nota"])
        assertEquals(0, dividends.first().num("retencion").signum())
        assertNotNull(dividends.first()["retencion"])
        assertNull(dividends.last()["retencion"])
        assertFalse(sheetXml(bytes, 2).contains("<f>"))
        assertTrue(sheetXml(bytes, 2).contains("=Valor manual"))
    }

    @Test fun quitaSoloCaracteresXmlInvalidos() {
        val sheet = exportSheets().first()
        val row = sheet.rows.first().toMutableList().apply { this[10] = "A\u0000\u000b\uD800\uFFFE & < 🚀\nB" }
        val bytes = writeXlsx(listOf(sheet.copy(rows = listOf(row))))
        assertEquals("A & < 🚀\nB", leerTabla("export.xlsx", bytes).single().second["nota"])
    }

    @Test fun unAjusteACeroConservaElCero() {
        val adjustment = movements.first { it["tipo"] == "ajuste" }.movement("test").copy(unidades = "0.0000000000")
        val extra = """{"entidad":null}"""
        val sheets = InvestmentExcelRows(products.map { it.entity("test").copy(entidad = null, extra = extra) },
            listOf(adjustment), emptyList(), emptyMap()).sheets()
        assertEquals(0, leerTabla("export.xlsx", writeXlsx(sheets)).single().second.num("unidades").signum())
        assertNotNull(leerTabla("export.xlsx", writeXlsx(sheets)).single().second["unidades"])
        assertTrue(sheets.last().rows.all { it[6] == "" })
    }

    @Test fun elValorDeUnaDeudaNoImpideVolverAImportar() {
        val debt = products.first().entity("test").copy(id = "debt", nombre = "Hipoteca", tipo = "deuda")
        val value = SyncValoracionEntity("v", "test", "debt", "2025-01-02", 100L)
        val sheets = InvestmentExcelRows(listOf(debt), emptyList(), listOf(value), emptyMap()).sheets()
        assertTrue(sheets.first().rows.isEmpty())
        assertEquals("Hipoteca", sheets.last().rows.single().first())
    }

    @Test fun reimportaSinDuplicarYReproduceOperacionesEnCarteraVacia() = runTest {
        val file = listOf("export.xlsx" to writeXlsx(exportSheets()))
        val market = object : MercadoImportacion {
            override suspend fun buscar(identificador: String): Registro? = products.firstOrNull {
                identificador in listOf(it["identificador"], it["codigo"])
            }
            override suspend fun serie(producto: Registro) = error("Las unidades ya están en el archivo")
            override suspend fun cambio(moneda: String) = error("Los importes ya están en EUR")
        }
        val accounts = listOf(mapOf("id" to "bank", "nombre" to account.getString("nombre"), "moneda" to "EUR"))
        val today = LocalDate.of(2026, 1, 1)
        val same = importarInversiones(CarteraImportacion(products, movements, valuations), market, accounts,
            false, file, null, hoy = today)
        assertEquals(emptyList<Any>(), same.previa["errores"])
        assertEquals(0, same.previa["añadidos"])
        assertEquals(movements.size, same.previa["repetidos"])

        val empty = importarInversiones(CarteraImportacion(emptyList(), emptyList(), emptyList()), market, accounts,
            false, file, null, hoy = today)
        assertEquals(emptyList<Any>(), empty.previa["errores"])
        assertEquals(movements.size, empty.previa["añadidos"])
        assertEquals(BigDecimal("900.00"), empty.cartera.valoraciones.single().num("valor"))
        val imported = empty.cartera.movimientos.associateBy { it["fecha"] to it["tipo"] }
        for (original in movements) {
            val row = imported.getValue(original["fecha"] to original["tipo"])
            assertEquals(original.num("importe").setScale(2), row.num("importe").setScale(2))
            assertEquals(original.num("unidades").setScale(8, RoundingMode.HALF_EVEN), row["unidades"])
            if (original["tipo"] == "traspaso") {
                assertEquals(original.num("unidadesDestino").setScale(8), row["unidadesDestino"])
                assertNotNull(row["destino"])
            }
            assertEquals(original["cuenta_id"], row["cuenta_id"])
            assertEquals(original["retencion"]?.toString()?.toBigDecimal()?.setScale(2), row["retencion"])
        }
    }

    @Test fun seleccionaPerfilActualYRespetaLiteYEstadoVacio() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val exporter = InvestmentExcelExport(db, PortfolioEditor(
                db, settings.repository, { LocalDate.of(2025, 1, 2) }, { "2025-01-02T00:00:00Z" },
            ))
            assertNull(exporter.create())
            val dao = db.syncDao()
            val local = products.first().entity(LOCAL_PROFILE)
            dao.upsertProducto(local)
            dao.upsertProducto(local.copy(id = "cloud", perfilId = "cloud", nombre = "Fondo nube"))
            dao.upsertProducto(local.copy(id = "removed", nombre = "Borrado", deletedAt = "2025-01-01"))
            dao.upsertProducto(local.copy(id = "cuenta_app:bank", nombre = "Cuenta sintética"))
            val movement = movements.first().movement(LOCAL_PROFILE)
            dao.upsertMovimiento(movement)
            dao.upsertMovimiento(movement.copy(id = "deleted", nota = "Borrado", deletedAt = "2025-01-01"))
            dao.upsertValoracion(SyncValoracionEntity("account", LOCAL_PROFILE, "cuenta_app:bank", "2025-01-02", 123L))

            val localFile = requireNotNull(exporter.create())
            assertEquals(1, leerTabla("export.xlsx", localFile).size)
            val localCatalog = sheetXml(localFile, 2)
            assertFalse(localCatalog.contains("Fondo nube"))
            assertFalse(localCatalog.contains("Borrado"))
            assertFalse(localCatalog.contains("Cuenta sintética"))

            settings.repository.setSyncProfile("cloud")
            val cloudCatalog = sheetXml(requireNotNull(exporter.create()), 2)
            assertTrue(cloudCatalog.contains("Fondo nube"))
            assertFalse(cloudCatalog.contains("Europa"))
            settings.repository.setLiteMode(true)
            assertTrue(runCatching { exporter.create() }.exceptionOrNull() is IllegalStateException)
        } finally {
            db.close()
        }
    }

    private fun exportSheets() = InvestmentExcelRows(
        products.map { it.entity("test") },
        movements.map { it.movement("test") }.reversed(),
        valuations.map {
            SyncValoracionEntity("value", "test", it.getValue("producto").toString(),
                it.getValue("fecha").toString(), it.minor("valor"))
        },
        mapOf("bank" to account.getString("nombre")),
    ).sheets()

    private fun Registro.entity(profile: String) = SyncProductoEntity(
        getValue("id").toString(), profile, getValue("nombre").toString(), null,
        getValue("tipo").toString(), this["moneda"]?.toString() ?: "EUR",
        this["identificador"]?.toString(), null, "", fuente = this["fuente"]?.toString(),
        entidad = this["entidad"]?.toString(), codigo = this["codigo"]?.toString(),
        extra = JSONObject(filterKeys { it == "ter" || it == "riesgo" }).toString(),
    )

    private fun Registro.movement(profile: String) = SyncMovimientoEntity(
        getValue("id").toString(), profile, getValue("producto").toString(),
        LocalDate.parse(getValue("fecha").toString()).toEpochDay(),
        getValue("tipo").toString(), this["unidades"]?.toString() ?: "0", requireNotNull(minor("importe")),
        minor("comision"), this["cuenta_id"]?.toString(), "importado", this["nota"]?.toString(), null, "",
        this["destino"]?.toString(), this["unidadesDestino"]?.toString(), minor("retencion"), creadoAt = getValue("id").toString(),
    )

    private fun Registro.minor(key: String) = this[key]?.let { MoneyMath.toMinor(num(key), "EUR") }

    private fun JSONObject.records(key: String): List<Registro> {
        val array = getJSONArray(key)
        return List(array.length()) { index ->
            val record = array.getJSONObject(index)
            record.keys().asSequence().associateWith(record::get)
        }
    }

    private fun normalized(value: Any?): String? = when (value) {
        null, JSONObject.NULL, "" -> null
        is Number -> value.toString().toBigDecimal().stripTrailingZeros().toPlainString()
        else -> value.toString()
    }

    private fun sheetXml(bytes: ByteArray, sheet: Int): String = ZipInputStream(bytes.inputStream()).use { zip ->
        generateSequence { zip.nextEntry }.first { it.name == "xl/worksheets/sheet$sheet.xml" }
        zip.readBytes().toString(Charsets.UTF_8)
    }
}
