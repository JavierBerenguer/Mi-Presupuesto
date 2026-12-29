package com.mipatrimonio.app.data.importer.investments

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.data.db.*
import com.mipatrimonio.app.data.sync.*
import com.mipatrimonio.app.testutil.SettingsStoreRule
import java.time.LocalDate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LocalImportTest {
    @get:Rule val settings = SettingsStoreRule()
    private lateinit var db: AppDatabase
    private lateinit var local: LocalInvestments
    private lateinit var imports: LocalImport
    private val dao get() = db.syncDao()
    private var completions = 0
    private var searches = 0
    private val account = AccountEntity("a", "Banco", "CORRIENTE", "EUR", 9000L, false, 1, 1)
    private val text = "fecha;nombre;tipo producto;movimiento;importe;cuenta\n" +
        "10/03/25;Piso;inmueble;compra;50,12;BANCO\n11/03/25;Ahorro;cuenta;saldo;20;"

    @Before fun setup() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        local = LocalInvestments(db, settings.repository, { LocalDate.of(2026, 1, 1) }, { "2026-01-01T00:00:00Z" })
        imports = LocalImport(db, local, market = {
            object : MercadoImportacion {
                override suspend fun buscar(identificador: String): Registro {
                    searches++
                    return mapOf("fuente" to "yahoo", "codigo" to identificador, "nombre" to "ETF", "tipo" to "etf")
                }
                override suspend fun serie(producto: Registro, fresca: Boolean) = error("No se esperaba una cotización")
                override suspend fun cambio(moneda: String, fresca: Boolean) = error("No se esperaba una divisa")
            }
        }, completeHistory = { completions++ })
    }

    @After fun close() = db.close()

    private suspend fun preview(input: String = text) = imports.preview(false, emptyList(), input)
    private suspend fun confirm(input: String = text) = imports.confirm(false, emptyList(), input)

    @Test fun revisaSinEscribirYRepetirNoDuplicaNiMueveDosVecesElSaldo() = runTest {
        db.accountDao().upsert(account)
        val result = preview()
        assertEquals(emptyList<Any>(), result.previa["errores"])
        assertFalse(dao.hasInvestments(LOCAL_PROFILE))
        assertEquals(result, confirm())
        val rows = dao.movimientosOf(LOCAL_PROFILE)
        assertEquals("importado", rows.single().origen)
        assertEquals(-5012L, mapLiquidityMovements(rows, listOf(account.toDomain())).entries.single().effectMinor)
        dao.productosForBackup(LOCAL_PROFILE).forEach(LocalInvestmentRules::validateProduct)
        val values = dao.valoracionesForBackup(LOCAL_PROFILE)
        assertEquals(2000L, values.single().valorMinor)
        assertEquals(1, preview().previa["repetidos"])
        confirm()
        assertEquals(rows, dao.movimientosOf(LOCAL_PROFILE))
        assertEquals(values, dao.valoracionesForBackup(LOCAL_PROFILE))
        assertEquals(2, completions)
    }

    @Test fun unDividendoConUnidadesNoSeDuplicaAlRepetir() = runTest {
        val csv = "fecha;nombre;tipo producto;movimiento;unidades;importe\n10/03/25;Piso;inmueble;dividendo;3;50"
        repeat(2) { preview(csv); confirm(csv) }
        assertEquals(1, dao.movimientosOf(LOCAL_PROFILE).size)
    }

    /** El mismo recorrido de los casos de la web, pasando por la base de datos en cada paso. */
    @Test fun unTraspasoDeMyInvestorSeGuardaYSeSustituyeAlRepetir() = runTest {
        val cases = webCases()
        val case = (cases["casos"] as List<*>).map { it as Registro }.first { it["nombre"] == "traspaso, estimada" }
        val files = (case["archivos"] as List<*>).map { (it as List<*>)[0].toString() to java.util.Base64.getDecoder().decode(it[1].toString()) }
        val repo = LocalImport(db, local, market = { ImportCases(cases).market }, completeHistory = {})
        suspend fun import(): ResultadoImportacion {
            val transfer = (repo.preview(true, files, null).previa["traspasosMyInvestor"] as List<*>).single() as Registro
            val products = dao.productosForBackup(LOCAL_PROFILE)
            val source = products.firstOrNull { it.codigo == "FB" }?.id ?: "nuevo:2"
            val answers = mapOf(transfer.str("ref") to mapOf("origen" to source, "fecha" to "estimar"))
            assertEquals(emptyList<Any>(), repo.preview(true, files, null, answers).previa["errores"])
            return repo.confirm(true, files, null, answers)
        }
        fun rows(all: List<SyncMovimientoEntity>) = all.map { listOf(it.fecha, it.tipo, it.unidades, it.unidadesDestino, it.importeMinor, it.origen, it.total) }
            .sortedBy { it.toString() }
        import()
        val first = dao.movimientosOf(LOCAL_PROFILE)
        val rebuilt = first.filter { it.origen == "myinvestor-traspaso" }
        assertEquals(2, rebuilt.size)
        val target = dao.productosForBackup(LOCAL_PROFILE).single { it.codigo == "FA" }.id
        rebuilt.forEach { assertEquals(target, org.json.JSONObject(it.extra!!).getString("paraTraspaso")) }
        assertTrue(org.json.JSONObject(first.single { it.tipo == "traspaso" }.extra!!).getBoolean("fechaEstimada"))
        assertNotNull((repo.preview(true, files, null).previa["traspasosMyInvestor"] as List<*>).map { it as Registro }.single()["sugerencia"])
        import()
        assertEquals(rows(first), rows(dao.movimientosOf(LOCAL_PROFILE)))
        assertEquals(2, dao.productosForBackup(LOCAL_PROFILE).size)
    }

    @Test fun lasMismasImportacionesQueLaWeb() = runTest {
        val errors = ImportCases(webCases()).compare(null)
        assertTrue(errors.take(10).joinToString("\n"), errors.isEmpty())
    }

    private fun plain(value: Any?): Any? = when (value) {
        is org.json.JSONObject -> value.keys().asSequence().associateWith { plain(value.get(it)) }
        is org.json.JSONArray -> List(value.length()) { plain(value.get(it)) }
        org.json.JSONObject.NULL -> null
        else -> value
    }

    @Suppress("UNCHECKED_CAST")
    private fun webCases() = checkNotNull(javaClass.classLoader?.getResourceAsStream("casos_importar.json.gz")).let { data ->
        plain(org.json.JSONObject(java.util.zip.GZIPInputStream(data).bufferedReader().readText())) as Registro
    }

    @Test fun noConsultaElProveedorDentroDeLaTransaccion() = runTest {
        val csv = "fecha;isin;movimiento;unidades;importe\n10/03/25;ABC;compra;1;100"
        preview(csv)
        confirm(csv)
        assertEquals(1, searches)
        assertEquals("ABC", dao.productosForBackup(LOCAL_PROFILE).single().codigo)
    }

    @Test fun errorDeFilaCambioDeCuentaOSesionInvalidanLaConfirmacion() = runTest {
        assertTrue((preview().previa["errores"] as List<*>).isNotEmpty())
        assertTrue(runCatching { confirm() }.isFailure)
        db.accountDao().upsert(account)
        preview()
        db.accountDao().upsert(account.copy(currency = "USD"))
        assertTrue(runCatching { confirm() }.isFailure)
        assertFalse(dao.hasInvestments(LOCAL_PROFILE))
        db.accountDao().upsert(account)
        preview()
        settings.repository.setSyncEmail("prueba@example.org")
        assertTrue(runCatching { confirm() }.isFailure)
        assertTrue(runCatching { imports.clear(0) }.isFailure)
        assertFalse(dao.hasInvestments(LOCAL_PROFILE))
        assertEquals(0, completions)
    }

    @Test fun unFalloEnElUltimoPasoRevierteProductosYMovimientos() = runTest {
        db.accountDao().upsert(account)
        preview()
        db.openHelper.writableDatabase.execSQL("""
            CREATE TRIGGER fallo BEFORE INSERT ON sync_valoracion
            BEGIN SELECT RAISE(ABORT, 'fallo de prueba'); END
        """.trimIndent())
        assertTrue(runCatching { confirm() }.isFailure)
        assertFalse(dao.hasInvestments(LOCAL_PROFILE))
        assertEquals(0, completions)
        db.openHelper.writableDatabase.execSQL("DROP TRIGGER fallo")
        confirm()
        assertTrue(dao.hasInvestments(LOCAL_PROFILE))
    }

    @Test fun vaciarRevalidaElAvisoYConservaCuentasApuntesYOtrosPerfiles() = runTest {
        db.accountDao().upsert(account)
        val transaction = TransactionEntity("tx", "GASTO", 300, "EUR", 1, "a", null, "Pan", "", "", "MANUAL", 0, 0)
        db.transactionDao().upsert(transaction)
        preview()
        confirm()
        val product = dao.productosForBackup(LOCAL_PROFILE).first()
        dao.upsertProducto(product.copy(id = "otro", perfilId = "nube"))
        dao.upsertCierres(listOf(SyncCierreEntity(product.id, "2025-03-10", "50"), SyncCierreEntity("otro", "2025-03-10", "30")))
        dao.upsertAjustes(SyncAjustesEntity(LOCAL_PROFILE, "{}", "hoy"))
        dao.upsertIntento(SyncIntentoEntity(LOCAL_PROFILE, "marca"))
        dao.upsertHistorico(listOf(SyncHistoricoEntity("p:${product.id}", "2025-03-10")))
        assertEquals(1, imports.linkedCount())
        assertTrue(runCatching { imports.clear(0) }.isFailure)
        assertTrue(dao.hasInvestments(LOCAL_PROFILE))
        imports.clear(1)
        assertFalse(dao.hasInvestments(LOCAL_PROFILE))
        assertNull(dao.observeAjustes(LOCAL_PROFILE).first())
        assertNull(dao.intento(LOCAL_PROFILE))
        assertTrue(dao.historico().isEmpty())
        assertEquals(listOf("otro"), dao.cierreIds())
        assertTrue(dao.hasInvestments("nube"))
        assertEquals(account, db.accountDao().getById("a"))
        assertEquals(transaction, db.transactionDao().getById("tx"))
    }
}
