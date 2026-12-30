package com.mipatrimonio.app.data.sync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.data.backup.BackupRepository
import com.mipatrimonio.app.data.backup.BackupService
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.db.SyncAjustesEntity
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.testutil.SettingsStoreRule
import java.math.BigDecimal
import java.time.LocalDate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PortfolioGoalsTest {
    @get:Rule val settings = SettingsStoreRule()
    private lateinit var db: AppDatabase
    private lateinit var sync: SyncRepository
    private val dao get() = db.syncDao()
    private val goals get() = sync.portfolioEditor.goals
    private val day = LocalDate.of(2026, 1, 2)
    private fun allocation(vararg weights: Pair<String, String>) =
        AllocationGoal(weights = weights.associate { it.first to it.second.toBigDecimal() })

    @Before fun setup() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        sync = SyncRepository(db, settings.repository, LedgerRepository(db), { _, _ -> error("Acceso a la nube") },
            clock = { 1767355200000L }, today = { day }, onOutboxEnqueued = { error("Envío inesperado") })
    }

    @After fun close() = db.close()

    private suspend fun summary() = (sync.currentPortfolio.first() as PortfolioSummaryResult.Success).summary
    private suspend fun fails(text: String, block: suspend () -> Unit) {
        val message = runCatching { block() }.exceptionOrNull()?.message.orEmpty()
        assertTrue("«$message» no contiene «$text»", text in message)
    }

    @Test fun `los objetivos se guardan, llegan al calculo y se quitan`() = runBlocking {
        assertEquals(Goals(), goals.load())
        val local = sync.portfolioEditor
        val fund = local.saveProduct(product = LocalProduct("Fondo", "fondo", clase = "RV Global"))
        val deposit = local.saveProduct(product = LocalProduct("Bono", "bono"))
        for ((id, value) in listOf(fund to 60000L, deposit to 40000L)) local.saveValuation(null, id, day, value, value)
        assertEquals(7, summary().detail?.milestones?.size)
        assertNull(summary().detail?.allocation)

        val months = FundGoal.Months(BigDecimal("6"), 150000)
        val split = allocation("Renta variable" to "70", "Renta fija" to "30").copy(counts = mapOf(deposit to true))
        goals.saveFund(months)
        goals.saveAllocation(split)
        goals.saveMilestones(listOf(200000, 50000, 200000))
        val saved = goals.load()
        assertEquals(months, saved.fund)
        assertEquals(split.weights, saved.allocation?.weights)
        assertEquals(split.counts, saved.allocation?.counts)
        assertEquals(listOf(50000L, 200000L), saved.milestonesMinor)
        val detail = requireNotNull(summary().detail)
        assertEquals(2, detail.milestones?.size)
        assertNotNull(detail.allocation)
        assertEquals(setOf("Renta variable", "Renta fija"), sync.localPortfolio.allocationCandidates().map { it.tipo }.toSet())

        goals.saveFund(null); goals.saveAllocation(null); goals.saveMilestones(null)
        assertEquals(Goals(), goals.load())
        assertNull(dao.observeAjustes(LOCAL_PROFILE).first())   // sin objetivos, la copia no cambia de formato
        assertEquals(7, summary().detail?.milestones?.size)
    }

    @Test fun `borrar un producto lo quita del comparador, deja el reparto y la copia se puede restaurar`() = runBlocking {
        val editor = sync.portfolioEditor
        val fund = editor.saveProduct(product = LocalProduct("Fondo A", "fondo", corto = "Fondo A"))
        goals.saveAllocation(allocation("Fondo A" to "70", "Otro" to "30").copy(byProduct = true, counts = mapOf(fund to true)))
        val data = dao.dataFor(LOCAL_PROFILE).put("comparador", JSONArray("""[{"pesos":{"$fund":100}},{"pesos":{"$fund":40,"otro":60}}]"""))
        dao.upsertAjustes(SyncAjustesEntity(LOCAL_PROFILE, CloudCipher.queueJson(data), "2026-01-02T12:00:00Z"))
        val before = goals.load().allocation
        editor.deleteProduct(fund)
        assertEquals(before, goals.load().allocation)
        assertEquals("""[{"pesos":{"otro":60}}]""", dao.dataFor(LOCAL_PROFILE).getJSONArray("comparador").toString())

        val service = BackupService(BackupRepository(db, settings.repository, "test"))
        val (bytes, _) = service.create("clave de prueba".toCharArray())
        service.restore(service.inspect(bytes, "clave de prueba".toCharArray()))
        assertEquals(before, goals.load().allocation)
    }

    @Test fun `el reparto por producto reconoce un nombre corto que acaba en espacio`() = runBlocking {
        val local = sync.portfolioEditor
        val id = local.saveProduct(product = LocalProduct("iShares Core MSCI World UCITS ETF", "etf"))
        assertEquals("iShares Core MSCI World", dao.producto(id)?.corto)
        dao.upsertProducto(requireNotNull(dao.producto(id)).copy(corto = "iShares Core MSCI World "))
        local.saveValuation(null, id, day, 10000, 10000)
        val group = sync.localPortfolio.allocationCandidates().single().grupo(porProducto = true)
        goals.saveAllocation(allocation(group to "100").copy(byProduct = true))
        assertEquals(1, summary().detail?.allocation?.rows?.size)
    }

    @Test fun objetivoAntiguoSoloSeActivaAlElegirlo() = runTest {
        dao.upsertAjustes(SyncAjustesEntity(LOCAL_PROFILE,
            """{"objetivo":{"activo":true,"importe":100000},"hitos":[200]}""", ""))
        assertFalse(requireNotNull(goals.load().target).active)
        val selected = WealthTarget(true, 10_000_000L, " <> ")
        goals.saveTarget(selected)
        assertEquals(selected.copy(label = "Mi objetivo"), goals.observeTarget(LOCAL_PROFILE).first())
        val saved = requireNotNull(dao.observeAjustes(LOCAL_PROFILE).first()).datosJson
        GoalRules.validate(saved)
        assertTrue(JSONObject(saved).getJSONObject("objetivo").getBoolean("elegido"))
        assertEquals(listOf(20000L), goals.load().milestonesMinor)
        goals.saveTarget(WealthTarget(false, null, " Entrada <del> piso "))
        assertEquals(WealthTarget(false, null, "Entrada del piso"), goals.load().target)
        fails("Falta el importe") { goals.saveTarget(selected.copy(amountMinor = null)) }
        fails("mayor que 0") { goals.saveTarget(selected.copy(amountMinor = -1)) }
    }

    @Test fun `guardar uno conserva los demas y lo que no conoce`() = runBlocking {
        dao.upsertAjustes(SyncAjustesEntity(LOCAL_PROFILE, """{"otro":{"a":1},"hitos":[5000]}""", ""))
        goals.saveFund(FundGoal.Amount(300000))
        val stored = JSONObject(requireNotNull(dao.observeAjustes(LOCAL_PROFILE).first()).datosJson)
        assertEquals(1, stored.getJSONObject("otro").getInt("a"))
        assertEquals(listOf(500000L), goals.load().milestonesMinor)
        assertEquals(FundGoal.Amount(300000), goals.load().fund)
    }

    @Test fun `las mismas reglas que la web`() = runBlocking {
        fails("cuántos meses") { goals.saveFund(FundGoal.Months(BigDecimal("0.04"), 100)) }
        fails("Más de 60 meses") { goals.saveFund(FundGoal.Months(BigDecimal(61), 100)) }
        fails("gastas al mes") { goals.saveFund(FundGoal.Months(BigDecimal(6), 0)) }
        fails("importe del fondo") { goals.saveFund(FundGoal.Amount(0)) }
        fails("al menos un grupo") { goals.saveAllocation(allocation("Mixtos" to "0")) }
        fails("negativos") { goals.saveAllocation(allocation("Mixtos" to "-1", "Otros" to "101")) }
        fails("suman 99.4 %") { goals.saveAllocation(allocation("Mixtos" to "99.4")) }
        fails("margen para rebalancear") { goals.saveAllocation(allocation("Mixtos" to "100").copy(watch = BigDecimal(6))) }
        goals.saveAllocation(allocation("Mixtos" to "99.5"))
        fails("al menos un hito") { goals.saveMilestones(emptyList()) }
        fails("mayores que 0") { goals.saveMilestones(listOf(0, 100)) }
        fails("20 hitos") { goals.saveMilestones(List(21) { it + 1L }) }
        settings.repository.setSyncEmail("a@example.org")
        fails("cerrar sesión") { goals.saveFund(null) }
    }

    @Test fun `un fondo que no cabe en un importe no rompe la pantalla`() {
        assertNull(FundGoal.Months(BigDecimal("1e30"), 100).totalMinor)
        assertEquals(540000L, FundGoal.Months(BigDecimal("4.5"), 120000).totalMinor)
    }

    @Test fun `la comision se escribe en porcentaje y se guarda en tanto por uno`() = runBlocking {
        val id = sync.portfolioEditor.saveProduct(product = LocalProduct("Fondo", "fondo", comision = "0,12"))
        val row = requireNotNull(dao.producto(id))
        assertEquals(0.0012, JSONObject(requireNotNull(row.extra)).getDouble("ter"), 0.0)
        assertEquals("0.12", row.toLocalProduct().comision)
    }

    @Test fun `la composicion a mano se guarda, llega al resumen y valida nombres y suma`() = runBlocking {
        val local = sync.portfolioEditor
        val typed = LocalProduct("Fondo", "fondo", paises = listOf(ExposureRow("España", "60"), ExposureRow("Francia", "12.5")),
            sectores = listOf(ExposureRow("Salud", "100")))
        val id = local.saveProduct(product = typed)
        local.saveValuation(null, id, day, 10000, 10000)
        val reopened = requireNotNull(dao.producto(id)).toLocalProduct()
        assertEquals(typed.paises.map { it.nombre }, reopened.paises.map { it.nombre })
        assertEquals(12.5, reopened.paises.last().porcentaje.toDouble(), 0.0)
        local.saveProduct(id, reopened)
        assertEquals(setOf("España", "Francia", "Sin clasificar"), summary().products.single().exposure?.countries?.map { it.name }?.toSet())
        fails("nombre de la lista") { local.saveProduct(id, typed.copy(paises = listOf(ExposureRow("Narnia", "10")))) }
        fails("no pueden superar 100 %") { local.saveProduct(id, typed.copy(sectores = List(2) { ExposureRow("Salud", "51") })) }
        fails("no es válido") { local.saveProduct(id, typed.copy(sectores = listOf(ExposureRow("Salud", "x")))) }
        fails("mayor que 0") { local.saveProduct(id, typed.copy(sectores = listOf(ExposureRow("Salud", "0")))) }
        local.saveProduct(id, typed.copy(paises = emptyList(), sectores = emptyList()))
        assertTrue(requireNotNull(dao.producto(id)).toLocalProduct().paises.isEmpty())
    }
}
