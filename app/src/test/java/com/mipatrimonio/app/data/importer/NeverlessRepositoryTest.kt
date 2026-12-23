package com.mipatrimonio.app.data.importer

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.data.sync.*
import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.AccountType
import com.mipatrimonio.app.testutil.SettingsStoreRule
import java.math.BigDecimal
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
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
class NeverlessRepositoryTest {
    @get:Rule val settings = SettingsStoreRule()
    private lateinit var db: AppDatabase
    private lateinit var sync: SyncRepository
    private lateinit var repository: NeverlessRepository
    private val account = SyncRepository.accountIdToRemoteId("local")
    private val csv = """
        ID,Date,Type,Asset received,Amount received,Asset sent,Amount sent,Asset of the fee,Fee,Description,USD price of asset received,USD price of asset sent
        cash,2024-01-02,Deposit,EUR,100
        buy,2024-01-03,Trade,BTC,0.01,EUR,40
    """.trimIndent()
    private val remote = linkedMapOf<String, JSONObject>()
    private var interrupted = false
    private var online = true
    private var scheduled = 0

    @Before fun setup() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        val ledger = LedgerRepository(db) { 1000L }
        ledger.saveAccount(Account("local", "Neverless cash", AccountType.OTRA, "EUR", 0, false, 1))
        val client = SyncAuthClient(SyncTransport(::respond), object : SessionStore {
            override suspend fun readRefreshToken() = "test"
            override suspend fun writeRefreshToken(token: String) = Unit
            override suspend fun clear() = Unit
        }, now = { 0L })
        settings.repository.setSyncConfiguration("https://example.test", "test")
        settings.repository.setSyncProfile("profile")
        sync = SyncRepository(db, settings.repository, ledger, { _, _ -> client },
            clock = { 1000L }, today = { LocalDate.of(2025, 1, 1) }, onOutboxEnqueued = { scheduled++ })
        repository = NeverlessRepository(db, settings.repository, sync) { 1000L }
    }

    @After fun close() = db.close()

    private suspend fun respond(request: SyncHttpRequest): SyncHttpResponse {
        if (!online) throw SyncConnectionException("offline")
        val path = request.pathAndQuery
        val body = when {
            path.startsWith("/auth/") -> """{"access_token":"test","refresh_token":"test"}"""
            path.startsWith("/rest/v1/cuentas_app") -> """[{"id":"$account","nombre":"Neverless cash"}]"""
            path.startsWith("/rest/v1/productos") -> """[{"id":"p","perfil_id":"profile","nombre":"Bitcoin","tipo":"cripto","fuente":"yahoo","codigo":"BTC-EUR","updated_at":"2024-01-01T00:00:00Z"}]"""
            path.startsWith("/rest/v1/saldos_cuenta") -> "[]"
            path.startsWith("/rest/v1/movimientos") && request.method == "POST" -> {
                val row = JSONObject(requireNotNull(request.body))
                remote[row.getString("id")] = row
                if (interrupted) throw SyncConnectionException("offline")
                "[]"
            }
            path.startsWith("/rest/v1/movimientos") -> {
                val offset = path.substringAfter("offset=").toInt()
                JSONArray(remote.values.drop(offset).take(1000)).toString()
            }
            else -> error(path)
        }
        return SyncHttpResponse(200, body)
    }

    @Test fun `repetir antes de enviar y reintentar tras perder la respuesta no duplica`() = runBlocking {
        val preview = repository.preview(csv)
        assertTrue(db.syncDao().allMovimientos().isEmpty())
        val result = repository.confirm(preview)
        assertEquals(1, scheduled)
        assertEquals(1, result.operations.size)
        assertEquals(6000L, result.balances.values.single())
        assertEquals(1, repository.confirm(preview).duplicates)
        assertEquals(1, db.accountBalanceDao().getAllForBackup().size)
        assertEquals(OutboxResult.SENT, sync.processNextOutbox())
        interrupted = true
        assertEquals(OutboxResult.RETRY, sync.processNextOutbox())
        interrupted = false
        assertEquals(OutboxResult.SENT, sync.processNextOutbox())
        assertEquals(OutboxResult.EMPTY, sync.processNextOutbox())
        val row = remote.values.single()
        assertEquals("importacion", row.getString("origen"))
        assertEquals("neverless", row.getJSONObject("extra").getString("origen"))
        assertEquals("buy", row.getJSONObject("extra").getString("neverlessId"))
        assertEquals(1, repository.preview(csv).plan.duplicates)
        remote.clear()
        val restored = repository.confirm(repository.preview(csv))
        assertEquals(1, restored.operations.size)
        assertEquals(row.getString("id"), db.syncDao().allMovimientos().single().id)
    }

    @Test fun `edicion antes del primer envio conserva extra al compactar la cola`() = runBlocking {
        repository.confirm(repository.preview(csv))
        val id = db.syncDao().allMovimientos().single().id
        sync.editarMovimientoInversion(id, LocalDate.of(2024, 1, 3), 4100, BigDecimal("0.01"), null, "local", "Cambio")
        db.syncDao().dropSupersededOutbox()
        val row = JSONObject(db.syncDao().outboxFor("movimientos").single().json)
        assertEquals("buy", row.getJSONObject("extra").getString("neverlessId"))
        assertEquals(1, repository.preview(csv).plan.changed)
    }

    @Test fun `detecta en la segunda pagina la compra hecha en la web tras la vista previa`() = runBlocking {
        val preview = repository.preview(csv)
        repeat(1000) { remote["$it"] = JSONObject().put("id", "$it").put("extra", JSONObject.NULL) }
        remote["web"] = JSONObject("""{"id":"web","producto_id":"p","tipo":"compra","fecha":"2024-01-03","cuenta_id":"$account","unidades":"0.01","importe":"40","extra":{"neverlessId":"buy"}}""")
        val plan = repository.confirm(preview)
        assertEquals(1, plan.duplicates)
        assertEquals(0, plan.changed)
        assertTrue(db.syncDao().outboxFor("movimientos").isEmpty())
    }

    @Test fun `fallo al anotar el saldo revierte operaciones y envios`() = runBlocking {
        val preview = repository.preview(csv)
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER reject_balance BEFORE INSERT ON account_balance BEGIN SELECT RAISE(ABORT, 'test'); END",
        )
        assertEquals(NeverlessError.SAVE, failure { repository.confirm(preview) })
        assertTrue(db.syncDao().allMovimientos().isEmpty())
        assertNull(db.syncDao().firstOutbox())
        assertEquals(0, scheduled)
    }

    @Test fun `sin red o con cuenta archivada no se guarda`() = runBlocking {
        val preview = repository.preview(csv)
        online = false
        assertEquals(NeverlessError.CONNECTION, failure { repository.confirm(preview) })
        online = true
        db.accountDao().upsert(db.accountDao().getAllForBackup().single().copy(archived = true))
        assertEquals(NeverlessError.NO_ACCOUNT, failure { repository.preview(csv) })
        assertNull(db.syncDao().firstOutbox())
    }

    private suspend fun failure(block: suspend () -> Unit): NeverlessError? =
        (runCatching { block() }.exceptionOrNull() as? NeverlessException)?.reason
}
