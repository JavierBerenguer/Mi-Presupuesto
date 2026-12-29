package com.mipatrimonio.app.data.sync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.testutil.SettingsStoreRule
import java.time.LocalDate
import java.util.Base64
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Un móvil contra la nube de pruebas, con y sin cifrado. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
internal abstract class PortfolioSyncTest {
    @get:Rule val settings = SettingsStoreRule()
    @get:Rule val otherSettings = SettingsStoreRule()
    protected var server = FakeSupabase().apply { checkPortfolioKeys = true }
    protected val cipher = CloudCipher(ByteArray(32) { it.toByte() })
    protected val day = LocalDate.of(2026, 1, 2)
    protected val fund = LocalProduct("Fondo privado", "fondo")
    protected val account = "11111111-1111-1111-1111-111111111111"
    protected lateinit var db: AppDatabase
    protected val dao get() = db.syncDao()
    protected lateinit var sync: SyncRepository
    protected lateinit var vault: FakeVault

    protected fun database() = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java,
    ).allowMainThreadQueries().build()

    protected fun device() = FakeVault().apply {
        if (server.encryption != null) record.write(JSONObject().put("owner", server.userId).put("id", "m")
            .put("key", Base64.getEncoder().encodeToString(cipher.key)).toString())
    }

    protected var transport = SyncTransport { server.handle(it) }

    protected fun repository(database: AppDatabase, store: SettingsStoreRule, storage: FakeVault): SyncRepository =
        SyncRepository(database, store.repository, LedgerRepository(database), { _, _ ->
            server.client(storage) { transport.execute(it) }
        },
            clock = { 1767355200000L }, today = { day })

    @Before fun setup() {
        db = database()
        vault = device()
        sync = repository(db, settings, vault)
    }

    @After fun close() = db.close()

    protected fun encrypted() {
        server.encryption = "activo"
        server.device = JSONObject("""{"id":"m","estado":"autorizado"}""")
        vault = device()
        sync = repository(db, settings, vault)
    }

    protected suspend fun connect(repo: SyncRepository = sync) {
        repo.signIn("https://example.supabase.co", "sb_publishable_test", "test@example.org", "test")
    }

    protected fun seed(table: String, data: String) {
        val row = CloudCipher.parseJson(data) as JSONObject
        server.seed(table, if (server.encryption == null) row else cipher.encrypt(table, row))
    }

    protected fun read(table: String, id: String): JSONObject {
        val row = server.rows(table).getValue(id)
        if (server.encryption == null) return row
        assertTrue(table, row.getJSONObject("cifrado").length() > 0)
        return cipher.decrypt(table, row, active = true)
    }

    protected fun profile() = seed("perfiles", """{"id":"p","nombre":"Principal","orden":0}""")
    protected fun cloudProduct() = seed("productos", """{"id":"web","perfil_id":"p","nombre":"Web","tipo":"fondo","moneda":"EUR"}""")

    protected fun assertSent(table: String, expected: String) {
        val request = server.writes.last { it.pathAndQuery.substringBefore('?') == "/rest/v1/$table" }
        val wire = JSONObject(requireNotNull(request.body))
        val fields = wire.keys().asSequence().toSet() - "cifrado"
        val actual = if (server.encryption == null) wire else {
            val encrypted = wire.getJSONObject("cifrado")
            assertTrue(encrypted.length() > 0)
            encrypted.keys().forEach { assertTrue(wire.isNull(it)) }
            val decoded = cipher.decrypt(table, wire, active = true)
            JSONObject().apply {
                (fields + encrypted.keys().asSequence().toSet()).forEach { put(it, decoded.get(it)) }
            }
        }
        val wanted = JSONObject(expected)
        assertEquals(wanted.keys().asSequence().toSet(), actual.keys().asSequence().toSet())
        wanted.keys().forEach { key ->
            val value = wanted.get(key)
            if (value is Number) assertEquals(key, 0, value.toString().toBigDecimal().compareTo(actual.getString(key).toBigDecimal()))
            else assertEquals(key, value.toString(), actual.get(key).toString())
        }
    }
}
