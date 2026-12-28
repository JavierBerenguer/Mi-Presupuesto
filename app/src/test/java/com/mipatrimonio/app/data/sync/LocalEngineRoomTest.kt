package com.mipatrimonio.app.data.sync

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.data.db.*
import com.mipatrimonio.app.domain.calc.motor.*
import com.mipatrimonio.app.domain.model.MoneyMath
import com.mipatrimonio.app.testutil.SettingsStoreRule
import java.time.LocalDate
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LocalEngineRoomTest {
    @get:Rule val settings = SettingsStoreRule()

    private fun JSONObject.rows(key: String) = optJSONArray(key)?.let { a -> List(a.length()) { a.getJSONObject(it) } }.orEmpty()
    private fun JSONObject.text(key: String) = if (isNull(key)) null else getString(key)
    private fun JSONObject.minor(key: String) = text(key)?.let { MoneyMath.toMinor(it.toBigDecimal(), "EUR") }

    @Test fun escenariosWeb() = runBlocking {
        val stream = requireNotNull(javaClass.classLoader?.getResourceAsStream("casos_motor.json.gz"))
        val root = GZIPInputStream(stream).bufferedReader().use { JSONObject(it.readText()) }
        val series = root.getJSONArray("series")
        val context = ApplicationProvider.getApplicationContext<Context>()
        val cases = root.rows("casos")
        assertTrue(cases.isNotEmpty())
        for (case in cases) {
            val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
            try {
                checkCase(case, series, db)
            } finally {
                db.close()
            }
        }
    }

    private suspend fun checkCase(case: JSONObject, series: JSONArray, db: AppDatabase) {
        val cfg = case.getJSONObject("cfg")
        val name = case.getString("nombre")
        val day = LocalDate.parse(case.getString("hoy"))
        val dao = db.syncDao()
        val (cash, products) = cfg.rows("productos").partition { it.optBoolean("cuentaApp") }
        val movements = cfg.rows("movimientos")
        fun <T> points(key: String, build: (String, String, String) -> T): List<T> {
            val ids = case.getJSONObject(key)
            return ids.keys().asSequence().flatMap { id ->
                val data = series.getJSONObject(ids.getInt(id))
                data.keys().asSequence().map { build(id, it, data.getString(it)) }
            }.toList()
        }
        db.withTransaction {
            for (p in products) dao.upsertProducto(SyncProductoEntity(
                p.getString("id"), LOCAL_PROFILE, p.getString("nombre"), p.text("corto"), p.getString("tipo"),
                p.optString("moneda", "EUR"), p.text("identificador"), null, "", p.text("fuente"),
                p.text("clase"), p.text("entidad"), p.text("codigo"), p.toString()))
            for (m in movements) dao.upsertMovimiento(SyncMovimientoEntity(
                m.getString("id"), LOCAL_PROFILE, m.getString("producto"), LocalDate.parse(m.getString("fecha")).toEpochDay(),
                m.getString("tipo"), m.optString("unidades", "0"), m.minor("importe") ?: 0L, m.minor("comision"),
                m.text("cuenta_id"), m.optString("origen"), null, null, "", m.text("destino"), m.text("unidadesDestino")))
            for (v in cfg.rows("valoraciones")) dao.upsertValoracion(SyncValoracionEntity(
                v.getString("id"), LOCAL_PROFILE, v.getString("producto"), v.getString("fecha"), v.minor("valor"), v.minor("aportado")))
            dao.upsertCierres(points("precios", ::SyncCierreEntity))
            dao.upsertSeries(points("referencias", ::SyncSerieEntity) +
                points("cambios") { code, date, value -> SyncSerieEntity("${code}EUR=X", date, value) })
            db.openHelper.writableDatabase.execSQL("INSERT INTO sync_ajustes VALUES (?, ?, ?)", arrayOf(LOCAL_PROFILE, cfg.toString(), ""))
        }
        val local = LocalInvestments(db, settings.repository, { day }, { "" }).engineInput(emptyMap()).first()
        val (balances, values) = local.valuations.partition { it.productoId.startsWith("cuenta_app:") }
        // El fichero ya trae los saldos ponderados que produce engineAccounts.
        val accounts = EngineAccounts(cash.map { p ->
            Producto(p.getString("id"), p.getString("nombre"), "efectivo", p.getString("corto"),
                entidad = p.optString("entidad"), moneda = p.getString("moneda"), cuentaApp = true,
                cuentaAppId = p.getString("cuentaAppId"), liquidez = p.optBoolean("liquidez", true), parte = p.optInt("parte", 10000))
        }, balances.map { Valoracion(it.productoId, dia(it.fecha), requireNotNull(it.valorMinor).euros().toDouble()) })
        val order = products.map { it.getString("id") }
        val market = local.market.copy(products = local.market.products.sortedBy { order.indexOf(it.id) })
        val input = local.copy(market = market, valuations = values).input(day, accounts) { _, _ -> error(name) }
        // Estas dos propiedades de escritorio no tienen columna en el catálogo local.
        val total = movements.filter { it.optBoolean("total") }.map { it.getString("id") }
        val entry = input.copy(
            movimientos = input.movimientos.map { it.copy(total = it.id in total) },
            traspasosCartera = cfg.rows("traspasosCartera").map {
                Envio(it.getString("producto"), dia(it.getString("fecha")), it.getString("desde"),
                    it.getString("hasta"), it.getDouble("unidades"))
            },
        )
        val actual = calcularResumen(entry)
        if (case.isNull("resumen")) {
            assertNull(name, actual)
            return
        }
        val web = case.getJSONObject("resumen")
        val parsed = PortfolioSummaryParser.parse(JSONObject(requireNotNull(actual)).toString())
        val summary = (parsed as PortfolioSummaryResult.Success).summary
        val expected = web.getJSONObject("total")
        assertEquals(name, expected.minor("valor"), summary.total.valueMinor)
        assertEquals(name, expected.minor("aportado"), summary.total.contributedMinor)
        assertEquals(name, expected.minor("ganancia"), summary.total.gainMinor)
        assertEquals(name, expected.minor("realizado"), summary.total.realizedMinor)
        assertEquals(name, expected.text("tir")?.toDouble(), summary.total.irr?.toDouble())
        val history = web.getJSONObject("serie").getJSONArray("inversion")
        assertEquals(name, List(history.length()) { MoneyMath.toMinor(history.getString(it).toBigDecimal(), "EUR") },
            summary.history?.map { it.investmentMinor })
    }
}
