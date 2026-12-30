package com.mipatrimonio.app.data.backup

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.db.SyncAjustesEntity
import com.mipatrimonio.app.data.db.SyncMovimientoEntity
import com.mipatrimonio.app.data.db.SyncPrecioEntity
import com.mipatrimonio.app.data.db.SyncProductoEntity
import com.mipatrimonio.app.data.db.SyncValoracionEntity
import com.mipatrimonio.app.data.sync.LOCAL_PROFILE
import com.mipatrimonio.app.testutil.SettingsStoreRule
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class InvestmentBackupTest {
    @get:Rule val settings = SettingsStoreRule()
    private lateinit var db: AppDatabase
    private lateinit var repository: BackupRepository
    private val json = BackupJson()
    private val time = "2024-01-03T12:00:00Z"
    private val product = SyncProductoEntity(
        "p", LOCAL_PROFILE, "Fondo", "F", "fondo", "EUR", null, null, time, "manual",
        entidad = "Banco", extra = """{"entidad":"Banco","riesgo":3}""",
    )
    private val movement = SyncMovimientoEntity(
        "m", LOCAL_PROFILE, "p", 19000, "compra", "1.20001", 10050, 50, null, "manual", "nota", time, time,
    )
    private val valuation = SyncValoracionEntity("v", LOCAL_PROFILE, "p", "2024-01-01", 12000, 10000)
    private val data = BackupData(
        1, "test", emptyMap(), investmentProducts = listOf(product),
        investmentMovements = listOf(movement), investmentValuations = listOf(valuation),
    )

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        repository = BackupRepository(db, settings.repository, "test", clock = { 1L })
    }

    @After fun close() = db.close()

    @Test fun encryptedRoundTripIncludesOnlyLocalRowsAndReplacesThePreviousPortfolio() = runTest {
        val dao = db.syncDao()
        dao.upsertProducto(product)
        dao.upsertMovimiento(movement)
        dao.upsertValoracion(valuation)
        dao.upsertProducto(product.copy(id = "remote", perfilId = "cloud"))
        dao.upsertMovimiento(movement.copy(id = "other", perfilId = "cloud", productoId = "remote"))
        dao.upsertValoracion(valuation.copy(id = "other", perfilId = "cloud", productoId = "remote"))
        dao.upsertPrecios(listOf(SyncPrecioEntity("p", "2024-01-01", "60", "precio", time)))
        val service = BackupService(repository)
        val (bytes, summary) = service.create("clave de prueba".toCharArray())
        val decoded = service.inspect(bytes, "clave de prueba".toCharArray())
        assertEquals(2, JSONObject(json.encode(decoded).decodeToString()).getInt("formatVersion"))
        assertEquals(data.copy(settings = decoded.settings), decoded)
        assertEquals(0, summary.counts["investment_movement"])
        assertEquals(1, summary.fileCounts["investment_movement"])
        dao.upsertProducto(product.copy(id = "old"))
        dao.clearMovimientos()
        dao.clearValoraciones()
        service.restore(decoded)
        assertNull(dao.producto("old"))
        assertEquals(data.investmentProducts, dao.productosForBackup(LOCAL_PROFILE))
        assertEquals(data.investmentMovements, dao.allMovimientos())
        assertEquals(data.investmentValuations, dao.valoracionesForBackup(LOCAL_PROFILE))
        assertTrue(dao.allPrecios().isEmpty())
    }

    @Test fun connectedBackupIncludesLocalPortfolioAndGoalsAndRequiresSignOutToRestore() = runTest {
        val dao = db.syncDao()
        val goals = SyncAjustesEntity(LOCAL_PROFILE, """{"hitos":[5000.00]}""", time)
        val purchase = movement.copy(deletedAt = null)
        dao.upsertProducto(product)
        dao.upsertMovimiento(purchase)
        dao.upsertValoracion(valuation)
        dao.upsertAjustes(goals)
        settings.repository.setSyncEmail("test@example.org")
        settings.repository.setSyncProfile("cloud")
        dao.upsertProducto(product.copy(id = "remote", perfilId = "cloud"))
        dao.upsertAjustes(goals.copy(perfilId = "cloud", datosJson = """{"hitos":[7000.00]}"""))

        val service = BackupService(repository)
        val key = ByteArray(32) { it.toByte() }
        val (bytes, _) = service.createCloud(key)
        val decoded = service.inspectCloud(bytes, key)
        assertEquals(data.copy(
            settings = decoded.settings,
            investmentMovements = listOf(purchase),
            investmentGoals = listOf(goals),
        ), decoded)
        for (copy in listOf(decoded, BackupData(1, "test", emptyMap()))) {
            val error = runCatching { service.restore(copy) }.exceptionOrNull()
            assertTrue(error is BackupException.InvalidData)
            assertTrue(error?.message.orEmpty().contains("Cierra sesión"))
            assertEquals(product, dao.producto(product.id))
        }

        settings.repository.setSyncProfile(null)
        settings.repository.setSyncEmail(null)
        dao.clearAjustes()
        dao.clearMovimientos()
        service.restore(decoded)
        assertEquals(goals, dao.observeAjustes(LOCAL_PROFILE).first())
        assertEquals(listOf(purchase), dao.allMovimientos())
    }

    @Test fun rechazaEnviosAlteradosAntesDeSustituirLaCartera() = runTest {
        val row = """{"id":"e","producto":"p","fecha":"2024-01-03","desde":"a","hasta":"b","unidades":1.5}"""
        fun copyWith(moves: String) = data.copy(investmentGoals = listOf(
            SyncAjustesEntity(LOCAL_PROFILE, """{"traspasosCartera":$moves}""", time),
        ))
        val valid = copyWith("[$row]")
        repository.restore(json.decode(json.encode(valid)))
        val malformed = listOf("{}", "[null]", "[{}]", "[$row,42]",
            "[${row.replace("2024-01-03", "03/01/2024")}]", "[${row.replace("2024-01-03", "2024-02-30")}]") +
            listOf("0", "-1", "true", "null", "\"1.5\"").map { "[${row.replace("1.5", it)}]" } +
            listOf("id", "producto", "desde", "hasta").map { "[${JSONObject(row).put(it, 1)}]" }
        for (moves in malformed) {
            val error = runCatching { repository.restore(copyWith(moves)) }.exceptionOrNull()
            assertTrue(moves, error is BackupException.InvalidData)
        }
        assertEquals(valid.investmentGoals.single(), db.syncDao().goalsFor(LOCAL_PROFILE))
    }

    @Test fun goalsRoundTripUseVersionThreeAndOlderCopiesRestoreTheDefaults() = runTest {
        val dao = db.syncDao()
        val goals = SyncAjustesEntity(LOCAL_PROFILE, """{"hitos":[5000.00],"colchon":{"modo":"importe","importe":900.00},
            "objetivo":{"activo":true,"importe":12000,"etiqueta":"Viaje","elegido":true},
            "periodicas":[{"producto":"fondo","dia":31,"importe":12.34,"ultima":"2024-02-29"}],"otro":1}""", time)
        dao.upsertAjustes(goals)
        val exported = repository.export()
        val bytes = json.encode(exported)
        assertEquals(3, JSONObject(bytes.decodeToString()).getInt("formatVersion"))
        assertEquals(exported, json.decode(bytes))
        assertFalse("investment_goals" in exported.visibleCounts())
        repository.restore(data)
        assertNull(dao.observeAjustes(LOCAL_PROFILE).first())
        repository.restore(json.decode(bytes))
        assertEquals(goals, dao.observeAjustes(LOCAL_PROFILE).first())
        for (broken in listOf(
            """{"hitos":[]}""", """{"objetivoReparto":{"pesos":{"Otros":50},"vigilar":3,"rebalancear":5}}""", "no",
            """{"objetivo":{"activo":true,"importe":-1,"elegido":true}}""",
            """{"periodicas":[{"producto":"fondo","dia":31,"importe":12.34,"ultima":"2025-02-29"}]}""",
        )) {
            val bad = data.copy(investmentGoals = listOf(goals.copy(datosJson = broken)))
            assertTrue(runCatching { repository.restore(bad) }.exceptionOrNull() is BackupException.InvalidData)
        }
        assertEquals(goals, dao.observeAjustes(LOCAL_PROFILE).first())
        settings.repository.setSyncEmail("test@example.org")
        assertEquals(1, repository.export().formatVersion)
        repository.restore(BackupData(1, "test", emptyMap()))
        assertEquals(goals, dao.observeAjustes(LOCAL_PROFILE).first())
    }

    @Test fun versionOneOmitsInvestmentTablesAndClearsLocalInvestmentsOnRestore() = runTest {
        val bytes = json.encode(repository.export())
        val root = JSONObject(bytes.decodeToString())
        assertEquals(1, root.getInt("formatVersion"))
        assertFalse(root.getJSONObject("tables").has("investment_product"))
        db.syncDao().upsertProducto(product)
        repository.restore(json.decode(bytes))
        assertNull(db.syncDao().producto(product.id))
    }

    @Test fun deletedInvestmentsAloneDoNotBlockRestoringWithAnAccount() = runTest {
        db.syncDao().upsertProducto(product.copy(deletedAt = time))
        db.syncDao().upsertMovimiento(movement)
        val exported = repository.export()
        assertFalse(exported.hasInvestments)
        settings.repository.setSyncEmail("test@example.org")
        repository.restore(json.decode(json.encode(exported)))
    }

    @Test fun restoringWhileConnectedOrSigningInFailsBeforeDeletion() = runTest {
        val remote = product.copy(perfilId = "cloud")
        db.syncDao().upsertProducto(remote)
        settings.repository.setSyncEmail("test@example.org")
        val guarded = BackupRepository(db, settings.repository, "test", restoreCheckpoint = { error(it) })
        for (profile in listOf(null, "cloud")) {
            settings.repository.setSyncProfile(profile)
            val error = runCatching { guarded.restore(data) }.exceptionOrNull()
            assertTrue(error is BackupException.InvalidData)
            assertTrue(error?.message.orEmpty().contains("Cierra sesión"))
            assertEquals(remote, db.syncDao().producto(remote.id))
        }
    }

    @Test fun rejectsBrokenInvestments() {
        val invalid = listOf(
            data.copy(investmentProducts = listOf(product, product)),
            data.copy(investmentProducts = listOf(product.copy(extra = """{"riesgo":8}"""))),
            data.copy(investmentProducts = listOf(product.copy(extra = """{"ter":-0.01}"""))),
            data.copy(investmentValuations = listOf(valuation.copy(fecha = "2024-01-02"))),
            data.copy(investmentValuations = listOf(valuation.copy(aportadoMinor = -1))),
            data.copy(investmentProducts = listOf(product.copy(tipo = "deuda"))),
            data.copy(investmentProducts = listOf(product.copy(perfilId = "cloud"))),
            data.copy(investmentMovements = listOf(movement.copy(destinoId = "missing"))),
            data.copy(investmentMovements = listOf(movement.copy(unidades = "NaN"))),
            data.copy(investmentMovements = listOf(movement.copy(tipo = "otro"))),
            data.copy(investmentMovements = listOf(movement.copy(fecha = Long.MAX_VALUE))),
            data.copy(investmentValuations = listOf(valuation.copy(fecha = "2024-02-31"))),
            data.copy(investmentValuations = listOf(valuation.copy(valorMinor = -1))),
            data.copy(investmentValuations = listOf(valuation, valuation.copy(id = "v2"))),
        )
        for (example in invalid) {
            val error = runCatching { BackupValidator.validate(example, java.time.LocalDate.of(2024, 1, 1)) }.exceptionOrNull()
            assertTrue(error is BackupException.InvalidData)
        }
    }
}
