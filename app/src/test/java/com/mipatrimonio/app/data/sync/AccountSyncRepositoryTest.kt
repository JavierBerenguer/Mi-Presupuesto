package com.mipatrimonio.app.data.sync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.db.NotificationRecordEntity
import com.mipatrimonio.app.data.db.NotificationStructureEntity
import com.mipatrimonio.app.data.db.SyncPrecioEntity
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.domain.calc.BalanceCalculator
import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.AccountBalanceRecord
import com.mipatrimonio.app.domain.model.AccountType
import com.mipatrimonio.app.domain.model.MoneyMath
import com.mipatrimonio.app.domain.model.Transaction
import com.mipatrimonio.app.domain.model.TransactionSource
import com.mipatrimonio.app.domain.model.TransactionType
import com.mipatrimonio.app.domain.model.Transfer
import com.mipatrimonio.app.domain.notifications.NotificationRecordStatus
import com.mipatrimonio.app.domain.notifications.NotificationTemplate
import com.mipatrimonio.app.domain.notifications.NotificationTemplateJson
import com.mipatrimonio.app.domain.notifications.TemplateSegment
import com.mipatrimonio.app.testutil.SettingsStoreRule
import java.math.BigDecimal
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AccountSyncRepositoryTest {
    @get:Rule val settingsRule = SettingsStoreRule()
    @get:Rule val noBackupFiles = TemporaryFolder()
    private lateinit var db: AppDatabase
    private lateinit var ledger: LedgerRepository
    private lateinit var sync: SyncRepository

    @Before fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        ledger = LedgerRepository(db) { 1_000L }
        sync = SyncRepository(db, settingsRule.repository, ledger, { _, _ ->
            SyncAuthClient(SyncTransport { SyncHttpResponse(200, "[]") }, MemorySessionStore())
        }, clock = { 1_000L }, today = { LocalDate.of(2026, 1, 2) }, noBackupFilesDir = noBackupFiles.root)
    }

    @After fun tearDown() = db.close()

    @Test fun `edicion local encola todos los campos compartidos y saldos`() = runBlocking {
        settingsRule.repository.setSyncProfile("profile")
        val account = Account(
            "11111111-1111-1111-1111-111111111111", "Cuenta", AccountType.OTRA, "EUR", 500, false, 1,
            shortName = "C", institution = "Banco", color = 7, liquidity = false, useInApp = false,
            roundUpMultiplier = 2,
        )
        ledger.saveAccount(account)
        ledger.saveAccountBalance(AccountBalanceRecord("balance", account.id, LocalDate.of(2026, 1, 1), 900, 1))

        sync.publishAccounts()
        sync.publishAccountBalances()

        val rows = db.syncDao().observeOutbox().first()
        val rawAccount = rows.first { it.tabla == "cuentas_app" }.json
        val accountJson = JSONObject(rawAccount)
        assertEquals("C", accountJson.getString("corto"))
        assertEquals("Banco", accountJson.getString("entidad"))
        assertEquals(7, accountJson.getInt("color"))
        assertFalse(accountJson.getBoolean("liquidez"))
        assertFalse(accountJson.getBoolean("uso_app"))
        // Los importes viajan como números JSON, no como texto.
        assertFalse(rawAccount, rawAccount.contains("\"saldo_inicial\":\"") || rawAccount.contains("\"saldo\":\""))
        assertEquals(5.0, accountJson.getDouble("saldo_inicial"), 0.0)
        assertEquals(9.0, accountJson.getDouble("saldo"), 0.0)
        assertEquals(0L, MoneyMath.toMinor(BigDecimal(accountJson.getString("redondeo_pendiente")), "EUR"))
        assertEquals("saldos_cuenta", rows.first { it.filaId == "balance" }.tabla)
        assertFalse(accountJson.has("historial"))
        assertFalse(accountJson.has("roundUpMultiplier"))
        assertFalse(accountJson.has("roundUpSettledAt"))
        assertEquals(5.0, accountJson.getDouble("saldo_inicial"), 0.0)
    }

    @Test fun `redondeo pendiente local se publica al cambiar sin descontarlo del saldo`() = runTest {
        settingsRule.repository.setSyncProfile("profile")
        val id = "11111111-1111-1111-1111-111111111111"
        ledger.saveAccount(Account(id, "Cuenta", AccountType.OTRA, "EUR", 100_00, false, 1, roundUpMultiplier = 10))
        val template = NotificationTemplate(
            listOf(TemplateSegment.Literal("Pago "), TemplateSegment.Amount, TemplateSegment.Variable),
        )
        db.notificationDao().upsertStructure(
            NotificationStructureEntity(
                "payment", "bank", "Pago", NotificationTemplateJson.encode(template),
                "GASTO", null, null, null, true, 1, 1, generatesRoundUp = true,
            ),
        )
        for ((paymentId, postedAt) in listOf("one" to 2_000L, "two" to 2_001L)) {
            ledger.saveTransaction(Transaction(
                paymentId, TransactionType.GASTO, 17_68, "EUR", LocalDate.of(2026, 1, 1), id,
                null, "Pago", "", "", TransactionSource.NOTIFICACION, postedAt, postedAt,
            ))
            db.notificationDao().upsertRecord(NotificationRecordEntity(
                "record-$paymentId", "bank", postedAt, "", 17_68, "EUR", "payment", null,
                null, NotificationRecordStatus.AUTOMATIZADA.name, paymentId, postedAt,
            ))
        }

        val client = SyncAuthClient(SyncTransport { request ->
            if (request.pathAndQuery.startsWith("/auth/v1/token")) {
                SyncHttpResponse(200, """{"access_token":"a","refresh_token":"r","expires_in":3600}""")
            } else {
                SyncHttpResponse(200, """
                    [{"id":"$id","nombre":"Cuenta remota","redondeo_pendiente":99.99,"updated_at":"2026-01-01T00:00:00Z"}]
                """.trimIndent())
            }
        }, MemorySessionStore(), now = { 0L })
        client.signIn("a@b.es", "secret")
        sync.pullTable("cuentas_app", client)
        val account = ledger.accounts.first().single()
        assertEquals("Cuenta remota", account.name)

        suspend fun assertPublication(expectedPending: Long) {
            sync.publishAccounts()
            val row = db.syncDao().outboxFor("cuentas_app").single()
            val payload = JSONObject(row.json)
            assertTrue(payload.get("redondeo_pendiente") is Number)
            assertEquals(expectedPending, MoneyMath.toMinor(BigDecimal(payload.getString("redondeo_pendiente")), "EUR"))
            assertEquals(6_464L, MoneyMath.toMinor(BigDecimal(payload.getString("saldo")), "EUR"))

            db.syncDao().deleteOutbox(row.id)
            sync.publishAccounts()
            assertTrue(db.syncDao().outboxFor("cuentas_app").isEmpty())
        }

        assertPublication(640L)
        db.accountDao().upsert(requireNotNull(db.accountDao().getById(id)).copy(roundUpSettledAt = 2_001L))
        assertPublication(0L)
    }

    @Test fun `publica liquidez posterior al saldo anotado de cuenta sin uso`() = runBlocking {
        settingsRule.repository.setSyncProfile("profile")
        val account = Account("a", "Neverless", AccountType.OTRA, "EUR", 100_00, false, 1, useInApp = false)
        ledger.saveAccount(account)
        ledger.saveAccountBalance(AccountBalanceRecord("record", "a", LocalDate.of(2026, 1, 1), 80_00, 1))
        db.syncDao().upsertMovimiento(
            com.mipatrimonio.app.data.db.SyncMovimientoEntity(
                "before", "profile", "product", LocalDate.of(2025, 12, 31).toEpochDay(), "compra", "1",
                10_00, null, SyncRepository.accountIdToRemoteId("a"), "escritorio", null, null, "now",
            ),
        )
        db.syncDao().upsertMovimiento(
            com.mipatrimonio.app.data.db.SyncMovimientoEntity(
                "after", "profile", "product", LocalDate.of(2026, 1, 2).toEpochDay(), "compra", "1",
                20_00, null, SyncRepository.accountIdToRemoteId("a"), "movil", null, null, "now",
            ),
        )

        sync.publishAccounts()

        val json = JSONObject(db.syncDao().outboxFor("cuentas_app").single().json)
        assertEquals(60.0, json.getDouble("saldo"), 0.0)
        assertTrue(json.has("saldo_fecha"))
    }

    @Test fun `cambiar cuenta de liquidez recalcula las dos cuentas sin uso`() = runBlocking {
        settingsRule.repository.setSyncProfile("profile")
        val first = Account("a", "Neverless", AccountType.OTRA, "EUR", 100_00, false, 1, useInApp = false)
        val second = Account("b", "Trade Republic", AccountType.OTRA, "EUR", 50_00, false, 1, useInApp = false)
        ledger.saveAccount(first)
        ledger.saveAccount(second)
        val movement = com.mipatrimonio.app.data.db.SyncMovimientoEntity(
            "purchase", "profile", "product", LocalDate.of(2026, 1, 2).toEpochDay(), "compra", "1",
            20_00, null, SyncRepository.accountIdToRemoteId("a"), "movil", null, null, "now",
        )
        db.syncDao().upsertMovimiento(movement)
        sync.publishAccounts()
        suspend fun balances() = db.syncDao().outboxFor("cuentas_app").associate { row ->
            row.filaId to JSONObject(row.json).getDouble("saldo")
        }
        assertEquals(80.0, balances().getValue(SyncRepository.accountIdToRemoteId("a")), 0.0)
        assertEquals(50.0, balances().getValue(SyncRepository.accountIdToRemoteId("b")), 0.0)

        db.syncDao().upsertMovimiento(movement.copy(cuentaId = SyncRepository.accountIdToRemoteId("b")))
        sync.publishAccounts()

        assertEquals(100.0, balances().getValue(SyncRepository.accountIdToRemoteId("a")), 0.0)
        assertEquals(30.0, balances().getValue(SyncRepository.accountIdToRemoteId("b")), 0.0)
    }

    @Test fun `saldo bajado de la nube no se vuelve a subir`() = runBlocking {
        ledger.saveAccount(Account("a", "Neverless cash", AccountType.OTRA, "EUR", 0, false, 1, useInApp = false))
        db.accountBalanceDao().upsert(com.mipatrimonio.app.data.db.AccountBalanceEntity(
            "remoto", "a", LocalDate.of(2026, 8, 31).toEpochDay(), 10, 1, null, "2026-11-02T08:00:00Z",
        ))

        sync.publishAccountBalances()

        assertTrue(db.syncDao().outboxFor("saldos_cuenta").isEmpty())
    }

    @Test fun `saldo borrado en el movil se sube borrado`() = runBlocking {
        ledger.saveAccount(Account("a", "Neverless cash", AccountType.OTRA, "EUR", 0, false, 1, useInApp = false))
        db.accountBalanceDao().upsert(com.mipatrimonio.app.data.db.AccountBalanceEntity(
            "remoto", "a", LocalDate.of(2026, 8, 31).toEpochDay(), 10, 1, null, "2026-11-02T08:00:00Z",
        ))

        ledger.deleteAccountBalance("remoto")
        sync.publishAccountBalances()

        val json = JSONObject(db.syncDao().outboxFor("saldos_cuenta").single().json)
        assertEquals("remoto", json.getString("id"))
        assertFalse(json.isNull("deleted_at"))
    }

    @Test fun `borrado remoto se aplica aunque quede en la cola un saldo bajado`() = runBlocking {
        // Lo que pasó con Neverless: el saldo esperaba en la cola como vivo y el borrado de la nube se ignoraba.
        val cuenta = "33333333-3333-3333-3333-333333333333"
        db.accountDao().upsert(com.mipatrimonio.app.data.db.AccountEntity(cuenta, "Neverless cash", "OTRA", "EUR", 0, false, 1, 1, useInApp = false))
        db.accountBalanceDao().upsert(com.mipatrimonio.app.data.db.AccountBalanceEntity(
            "saldo", cuenta, LocalDate.of(2026, 8, 31).toEpochDay(), 10, 1, null, "2026-11-02T07:00:00Z",
        ))
        db.syncDao().upsertOutbox(com.mipatrimonio.app.data.db.SyncOutboxEntity(
            tabla = "saldos_cuenta", filaId = "saldo", json = """{"id":"saldo","deleted_at":null}""", creadoAt = 1,
        ))
        val row = """[{"id":"saldo","cuenta_id":"$cuenta","fecha":"2026-08-31","saldo":0.1,"deleted_at":"2026-11-02T08:27:00Z","updated_at":"2026-11-02T08:27:01Z"}]"""
        val client = SyncAuthClient(SyncTransport { request ->
            if (request.pathAndQuery.startsWith("/auth/v1/token"))
                SyncHttpResponse(200, """{"access_token":"a","refresh_token":"r","expires_in":3600}""")
            else SyncHttpResponse(200, row)
        }, MemorySessionStore(), now = { 0L })
        client.signIn("a@b.es", "secret")

        sync.pullTable("saldos_cuenta", client)

        assertTrue(db.accountBalanceDao().getById("saldo")!!.deletedAt != null)
        assertTrue(db.syncDao().outboxFor("saldos_cuenta").isEmpty())
        sync.publishAccountBalances()
        assertTrue(db.syncDao().outboxFor("saldos_cuenta").isEmpty())
    }

    @Test fun `cuenta remota sin uso con movimientos de inversion sigue sin uso`() = runBlocking {
        // Caso Neverless: importar sus compras no debe activar «Uso en app» en el móvil.
        val id = "33333333-3333-3333-3333-333333333333"
        db.accountDao().upsert(com.mipatrimonio.app.data.db.AccountEntity(id, "Neverless cash", "OTRA", "EUR", 0, false, 1, 1))
        db.syncDao().upsertMovimiento(
            com.mipatrimonio.app.data.db.SyncMovimientoEntity(
                "m", "profile", "product", LocalDate.of(2026, 10, 1).toEpochDay(), "compra", "0.001",
                71_00, null, id, "importacion", null, null, "now",
            ),
        )
        val row = """[{"id":"$id","nombre":"Neverless cash","tipo":"otra","moneda":"EUR","saldo_inicial":0,"archivada":false,"uso_app":false,"deleted_at":null,"updated_at":"2026-11-02T00:00:00Z"}]"""
        val client = SyncAuthClient(SyncTransport { request ->
            if (request.pathAndQuery.startsWith("/auth/v1/token"))
                SyncHttpResponse(200, """{"access_token":"a","refresh_token":"r","expires_in":3600}""")
            else SyncHttpResponse(200, row)
        }, MemorySessionStore(), now = { 0L })
        client.signIn("a@b.es", "secret")

        sync.pullTable("cuentas_app", client)

        assertFalse(db.accountDao().getById(id)!!.useInApp)
    }

    @Test fun `cambio remoto conserva configuracion local de redondeo`() = runBlocking {
        val id = "22222222-2222-2222-2222-222222222222"
        db.accountDao().upsert(
            com.mipatrimonio.app.data.db.AccountEntity(
                id, "Local", "CORRIENTE", "EUR", 0, false, 1, 1,
                roundUpMultiplier = 2, roundUpSettledAt = 123, roundUpLastEstimatedMinor = 40,
                roundUpLastRealMinor = 42,
            ),
        )
        val row = """[{"id":"$id","nombre":"Servidor","tipo":"corriente","moneda":"EUR","saldo_inicial":0,"archivada":false,"deleted_at":null,"updated_at":"2026-01-01T00:00:00Z"}]"""
        val client = SyncAuthClient(SyncTransport { request ->
            if (request.pathAndQuery.startsWith("/auth/v1/token"))
                SyncHttpResponse(200, """{"access_token":"a","refresh_token":"r","expires_in":3600}""")
            else SyncHttpResponse(200, row)
        }, MemorySessionStore(), now = { 0L })
        client.signIn("a@b.es", "secret")

        sync.pullTable("cuentas_app", client)

        val account = db.accountDao().getById(id)!!
        assertEquals(2, account.roundUpMultiplier)
        assertEquals(123L, account.roundUpSettledAt)
        assertEquals(40L, account.roundUpLastEstimatedMinor)
        assertEquals(42L, account.roundUpLastRealMinor)
    }

    @Test fun `detectar historial al bajar cuentas reinicia huellas y republica`() = runBlocking {
        settingsRule.repository.setSyncProfile("profile")
        val account = Account(
            "11111111-1111-1111-1111-111111111111", "Cuenta", AccountType.OTRA, "EUR", 0, false, 1,
        )
        ledger.saveAccount(account)
        ledger.saveTransaction(transaction("t", account.id, LocalDate.of(2025, 12, 10), 10_00))
        sync.publishAccounts()
        assertFalse(JSONObject(db.syncDao().observeOutbox().first().single().json).has("historial"))

        val row = """[{"id":"${account.id}","nombre":"Cuenta","tipo":"otra","moneda":"EUR","historial":[],"deleted_at":null,"updated_at":"2026-01-01T00:00:00Z"}]"""
        val client = SyncAuthClient(SyncTransport { request ->
            if (request.pathAndQuery.startsWith("/auth/v1/token")) {
                SyncHttpResponse(200, """{"access_token":"a","refresh_token":"r","expires_in":3600}""")
            } else SyncHttpResponse(200, row)
        }, MemorySessionStore(), now = { 0L })
        client.signIn("a@b.es", "secret")
        sync.pullTable("cuentas_app", client)
        sync.publishAccounts()

        assertTrue(settingsRule.repository.settings.first().syncAccountHistorySupported)
        val queued = db.syncDao().observeOutbox().first().single { it.tabla == "cuentas_app" }
        assertTrue(JSONObject(queued.json).has("historial"))
        val history = JSONObject(queued.json).getJSONArray("historial")
        assertEquals("2025-12-09", history.getJSONObject(0).getString("fecha"))
        assertEquals("2025-12-31", history.getJSONObject(1).getString("fecha"))
    }

    @Test fun `sincronizar pregunta si existe la columna historial aunque ninguna cuenta haya cambiado`() = runBlocking {
        for ((status, expected) in listOf(400 to false, 200 to true)) {
            settingsRule.repository.setSyncAccountHistorySupported(false)
            val transport = SyncTransport { request ->
                when {
                    request.pathAndQuery.startsWith("/auth/v1/token") -> SyncHttpResponse(
                        200, """{"access_token":"a","refresh_token":"r","expires_in":3600}""",
                    )
                    request.pathAndQuery.startsWith("/rest/v1/cuentas_app?select=historial") -> SyncHttpResponse(status, "[]")
                    else -> SyncHttpResponse(200, "[]") // sin filas nuevas: bajar no lo descubriría
                }
            }
            val remoteSync = SyncRepository(db, settingsRule.repository, ledger, { _, _ ->
                SyncAuthClient(transport, MemorySessionStore(), now = { 0L })
            }, clock = { 1_000L })

            remoteSync.signIn("https://example.supabase.co", "sb_publishable_test", "a@b.es", "secret")

            assertEquals(expected, settingsRule.repository.settings.first().syncAccountHistorySupported)
        }
    }

    @Test fun `historial usa meses cerrados apuntes transferencias y liquidez y excluye cuenta sin uso`() = runBlocking {
        settingsRule.repository.setSyncProfile("profile")
        settingsRule.repository.setSyncAccountHistorySupported(true)
        val account = Account("a", "Principal", AccountType.OTRA, "EUR", 100_00, false, 1)
        val other = Account("b", "Origen", AccountType.OTRA, "EUR", 50_00, false, 1)
        val external = Account("c", "Externa", AccountType.OTRA, "EUR", 0, false, 1, useInApp = false)
        ledger.saveAccount(account)
        ledger.saveAccount(other)
        ledger.saveAccount(external)
        ledger.saveTransaction(transaction("t", account.id, LocalDate.of(2025, 10, 5), 20_00))
        ledger.saveTransaction(transaction("current", account.id, LocalDate.of(2026, 1, 1), 99_00))
        ledger.saveTransfer(Transfer("tr", other.id, account.id, 30_00, 30_00, LocalDate.of(2025, 11, 7), "", 2))
        db.syncDao().upsertMovimiento(
            com.mipatrimonio.app.data.db.SyncMovimientoEntity(
                "m", "profile", "product", LocalDate.of(2025, 12, 8).toEpochDay(), "compra", "1",
                40_00, null, SyncRepository.accountIdToRemoteId(account.id), "movil", null, null,
                "2025-12-08T00:00:00Z",
            ),
        )

        sync.publishAccounts()

        val rows = db.syncDao().observeOutbox().first().filter { it.tabla == "cuentas_app" }
        val rawHistory = rows.single { it.filaId == SyncRepository.accountIdToRemoteId(account.id) }.json
        val history = JSONObject(rawHistory).getJSONArray("historial")
        assertEquals(4, history.length())
        assertEquals("2025-10-04", history.getJSONObject(0).getString("fecha"))
        assertFalse(rawHistory, rawHistory.contains("\"saldo\":\""))
        assertEquals(100.0, history.getJSONObject(0).getDouble("saldo"), 0.0)
        assertEquals(120.0, history.getJSONObject(1).getDouble("saldo"), 0.0)
        assertEquals(150.0, history.getJSONObject(2).getDouble("saldo"), 0.0)
        assertEquals(110.0, history.getJSONObject(3).getDouble("saldo"), 0.0)
        val externalHistory = JSONObject(rows.single { it.filaId == SyncRepository.accountIdToRemoteId(external.id) }.json)
            .getJSONArray("historial")
        assertEquals(0, externalHistory.length())
    }

    @Test fun `actividad el dia uno publica apertura del mes anterior una sola vez`() = runBlocking {
        settingsRule.repository.setSyncProfile("profile")
        settingsRule.repository.setSyncAccountHistorySupported(true)
        val account = Account("a", "Cuenta", AccountType.OTRA, "EUR", 25_00, false, 1)
        ledger.saveAccount(account)
        ledger.saveTransaction(transaction("t", account.id, LocalDate.of(2025, 5, 1), 10_00))

        sync.publishAccounts()

        val history = publishedHistory(account.id)
        val dates = (0 until history.length()).map { history.getJSONObject(it).getString("fecha") }
        assertEquals("2025-04-30", dates.first())
        assertEquals(dates.size, dates.toSet().size)
        assertEquals(25.0, history.getJSONObject(0).getDouble("saldo"), 0.0)
    }

    @Test fun `actividad a mitad de mes publica apertura y conserva los cierres mensuales`() = runBlocking {
        settingsRule.repository.setSyncProfile("profile")
        settingsRule.repository.setSyncAccountHistorySupported(true)
        val account = Account("a", "Cuenta", AccountType.OTRA, "EUR", 10_00, false, 1)
        val first = transaction("first", account.id, LocalDate.of(2025, 5, 15), 5_00)
        val later = transaction("later", account.id, LocalDate.of(2025, 7, 2), 3_00)
        ledger.saveAccount(account)
        ledger.saveTransaction(first)
        ledger.saveTransaction(later)

        sync.publishAccounts()

        val history = publishedHistory(account.id)
        assertEquals("2025-05-14", history.getJSONObject(0).getString("fecha"))
        val expectedOpening = BalanceCalculator.balance(
            account, listOf(first, later), emptyList(), LocalDate.of(2025, 5, 14),
        )
        assertEquals(expectedOpening / 100.0, history.getJSONObject(0).getDouble("saldo"), 0.0)
        val closingDates = (1 until history.length()).map { history.getJSONObject(it).getString("fecha") }
        assertEquals(
            listOf(
                "2025-05-31", "2025-06-30", "2025-07-31", "2025-08-31",
                "2025-09-30", "2025-10-31", "2025-11-30", "2025-12-31",
            ),
            closingDates,
        )
        assertEquals(15.0, history.getJSONObject(1).getDouble("saldo"), 0.0)
        assertEquals(18.0, history.getJSONObject(3).getDouble("saldo"), 0.0)
        assertEquals(18.0, history.getJSONObject(history.length() - 1).getDouble("saldo"), 0.0)
    }

    @Test fun `primera actividad del mes actual publica solo la apertura`() = runBlocking {
        settingsRule.repository.setSyncProfile("profile")
        settingsRule.repository.setSyncAccountHistorySupported(true)
        val account = Account("a", "Cuenta", AccountType.OTRA, "EUR", 40_00, false, 1)
        ledger.saveAccount(account)
        ledger.saveTransaction(transaction("today", account.id, LocalDate.of(2026, 1, 2), 7_00))

        sync.publishAccounts()

        val history = publishedHistory(account.id)
        assertEquals(1, history.length())
        assertEquals("2026-01-01", history.getJSONObject(0).getString("fecha"))
        assertEquals(40.0, history.getJSONObject(0).getDouble("saldo"), 0.0)
    }

    @Test fun `saldo inicial sin actividad mantiene historial vacio`() = runBlocking {
        settingsRule.repository.setSyncProfile("profile")
        settingsRule.repository.setSyncAccountHistorySupported(true)
        val account = Account("a", "Cuenta", AccountType.OTRA, "EUR", 40_00, false, 1)
        ledger.saveAccount(account)

        sync.publishAccounts()

        assertEquals(0, publishedHistory(account.id).length())
    }

    // Una cuenta sin uso en app no admite apuntes: su historial va siempre vacío (lo publica saldos_cuenta).
    @Test fun `cuenta sin uso mantiene historial vacio`() = runBlocking {
        settingsRule.repository.setSyncProfile("profile")
        settingsRule.repository.setSyncAccountHistorySupported(true)
        val account = Account(
            "a", "Cuenta externa", AccountType.OTRA, "EUR", 40_00, false, 1, useInApp = false,
        )
        ledger.saveAccount(account)

        sync.publishAccounts()

        assertEquals(0, publishedHistory(account.id).length())
    }

    @Test fun `historial con apertura encola cada cuenta solo una vez`() = runBlocking {
        settingsRule.repository.setSyncProfile("profile")
        settingsRule.repository.setSyncAccountHistorySupported(true)
        val account = Account("a", "Cuenta", AccountType.OTRA, "EUR", 40_00, false, 1)
        ledger.saveAccount(account)
        ledger.saveTransaction(transaction("t", account.id, LocalDate.of(2025, 5, 15), 7_00))

        sync.publishAccounts()
        val firstOutbox = db.syncDao().observeOutbox().first().single()
        sync.publishAccounts()
        val secondOutbox = db.syncDao().observeOutbox().first().single()

        assertEquals(firstOutbox, secondOutbox)
    }

    @Test fun `cambiar un apunte pasado cambia huella y vuelve a encolar`() = runBlocking {
        settingsRule.repository.setSyncProfile("profile")
        settingsRule.repository.setSyncAccountHistorySupported(true)
        val account = Account("a", "Cuenta", AccountType.OTRA, "EUR", 0, false, 1)
        ledger.saveAccount(account)
        ledger.saveTransaction(transaction("t", account.id, LocalDate.of(2025, 12, 1), 10_00))
        sync.publishAccounts()
        val first = db.syncDao().observeOutbox().first().single().json

        ledger.saveTransaction(transaction("t", account.id, LocalDate.of(2025, 11, 1), 10_00))
        sync.publishAccounts()

        val second = db.syncDao().observeOutbox().first().single().json
        assertTrue(first != second)
        assertEquals(JSONObject(first).getString("saldo"), JSONObject(second).getString("saldo"))
        assertEquals(2, JSONObject(first).getJSONArray("historial").length())
        assertEquals(3, JSONObject(second).getJSONArray("historial").length())
    }

    @Test fun `cuenta y saldo creados en servidor aparecen con el mismo id`() = runBlocking {
        val remoteId = "22222222-2222-2222-2222-222222222222"
        val transport = SyncTransport { request ->
            when {
                request.pathAndQuery.startsWith("/auth/v1/token") -> SyncHttpResponse(
                    200, """{"access_token":"a","refresh_token":"r","expires_in":3600}""",
                )
                request.pathAndQuery.startsWith("/rest/v1/cuentas_app") -> SyncHttpResponse(
                    200,
                    """[{"id":"$remoteId","nombre":"Servidor","tipo":"ahorro","moneda":"EUR","saldo_inicial":12.34,"archivada":false,"liquidez":true,"uso_app":false,"deleted_at":null,"updated_at":"2026-01-01T00:00:00Z"}]""",
                )
                request.pathAndQuery.startsWith("/rest/v1/saldos_cuenta") -> SyncHttpResponse(
                    200,
                    """[{"id":"33333333-3333-3333-3333-333333333333","cuenta_id":"$remoteId","fecha":"2026-01-02","saldo":56.78,"deleted_at":null,"updated_at":"2026-01-02T00:00:00Z"}]""",
                )
                else -> SyncHttpResponse(200, "[]")
            }
        }
        val remoteSync = SyncRepository(db, settingsRule.repository, ledger, { _, _ ->
            SyncAuthClient(transport, MemorySessionStore(), now = { 0L })
        }, clock = { 1_000L })

        remoteSync.signIn("https://example.supabase.co", "sb_publishable_test", "a@b.es", "secret")

        val account = ledger.accounts.first().single()
        assertEquals(remoteId, account.id)
        assertFalse(account.useInApp)
        assertEquals(1_234L, account.initialBalanceMinor)
        assertEquals(10_000, account.shareBasisPoints)
        assertEquals(5_678L, ledger.accountBalances.first().single().balanceMinor)
    }

    @Test fun `perfil borrado en el servidor se olvida y las cuentas se publican con el perfil nuevo`() = runBlocking {
        val old = "44444444-4444-4444-4444-444444444444"
        val fresh = "55555555-5555-5555-5555-555555555555"
        db.syncDao().upsertPerfil(com.mipatrimonio.app.data.db.SyncPerfilEntity(old, "Principal", 0, null, "2026-01-01T00:00:00Z"))
        db.syncDao().upsertPrecios(listOf(SyncPrecioEntity("p", "2026-01-01", "1", "Fondos", "2026-01-01T00:00:00Z")))
        settingsRule.repository.setSyncProfile(old)
        ledger.saveAccount(Account("11111111-1111-1111-1111-111111111111", "Cuenta", AccountType.OTRA, "EUR", 0, false, 1))
        sync.publishAccounts()
        val blocked = db.syncDao().observeOutbox().first().single()
        db.syncDao().upsertOutbox(blocked.copy(intentos = 10, ultimoError = "409"))
        val sent = mutableListOf<String>()
        val transport = SyncTransport { request ->
            when {
                request.pathAndQuery.startsWith("/auth/v1/token") -> SyncHttpResponse(
                    200, """{"access_token":"a","refresh_token":"r","expires_in":3600}""",
                )
                request.method == "POST" -> { sent += request.body.orEmpty(); SyncHttpResponse(201, "") }
                request.pathAndQuery.startsWith("/rest/v1/perfiles?select=id") -> SyncHttpResponse(200, """[{"id":"$fresh"}]""")
                request.pathAndQuery.startsWith("/rest/v1/perfiles") -> SyncHttpResponse(
                    200, """[{"id":"$fresh","nombre":"Principal","orden":0,"deleted_at":null,"updated_at":"2026-02-01T00:00:00Z"}]""",
                )
                else -> SyncHttpResponse(200, "[]")
            }
        }
        val remoteSync = SyncRepository(db, settingsRule.repository, ledger, { _, _ ->
            SyncAuthClient(transport, MemorySessionStore(), now = { 0L })
        }, clock = { 1_000L })

        remoteSync.signIn("https://example.supabase.co", "sb_publishable_test", "a@b.es", "secret")

        assertEquals(listOf(fresh), db.syncDao().perfilIds())
        assertEquals(fresh, settingsRule.repository.settings.first().syncProfileId)
        assertEquals(fresh, JSONObject(sent.single()).getString("perfil_id"))
        assertEquals(0, db.syncDao().observeOutbox().first().size)
        assertTrue(db.syncDao().observePrecios().first().isEmpty())
    }

    @Test fun `fila resucitada con perfil antiguo delante de la buena no bloquea la cola`() = runBlocking {
        val old = "44444444-4444-4444-4444-444444444444"
        val fresh = "55555555-5555-5555-5555-555555555555"
        val accountId = "11111111-1111-1111-1111-111111111111"
        ledger.saveAccount(Account(accountId, "Cuenta", AccountType.OTRA, "EUR", 0, false, 1))
        // Estado real del móvil: copia antigua (perfil viejo, id de cola menor) y la buena detrás, con su huella al día.
        settingsRule.repository.setSyncProfile(old)
        sync.publishAccounts()
        val stale = db.syncDao().observeOutbox().first().single()
        settingsRule.repository.setSyncProfile(fresh)
        sync.publishAccounts()
        db.syncDao().upsertOutbox(stale.copy(intentos = 3, ultimoError = "409"))
        db.syncDao().upsertPerfil(com.mipatrimonio.app.data.db.SyncPerfilEntity(fresh, "Principal", 0, null, "2026-01-01T00:00:00Z"))
        val sent = mutableListOf<String>()
        val transport = SyncTransport { request ->
            when {
                request.pathAndQuery.startsWith("/auth/v1/token") -> SyncHttpResponse(
                    200, """{"access_token":"a","refresh_token":"r","expires_in":3600}""",
                )
                request.method == "POST" -> if (JSONObject(request.body!!).optString("perfil_id") == fresh) {
                    sent += request.body; SyncHttpResponse(201, "")
                } else SyncHttpResponse(409, """{"code":"23503"}""")
                request.pathAndQuery.startsWith("/rest/v1/perfiles") -> SyncHttpResponse(
                    200, """[{"id":"$fresh","nombre":"Principal","orden":0,"deleted_at":null,"updated_at":"2026-01-01T00:00:00Z"}]""",
                )
                else -> SyncHttpResponse(200, "[]")
            }
        }
        val remoteSync = SyncRepository(db, settingsRule.repository, ledger, { _, _ ->
            SyncAuthClient(transport, MemorySessionStore(), now = { 0L })
        }, clock = { 1_000L })

        remoteSync.signIn("https://example.supabase.co", "sb_publishable_test", "a@b.es", "secret")

        assertEquals(1, sent.size)
        assertEquals(0, db.syncDao().observeOutbox().first().size)
    }

    @Test fun `una fila sustituida mientras se enviaba no resucita al fallar`() = runBlocking {
        settingsRule.repository.setSyncProfile("55555555-5555-5555-5555-555555555555")
        ledger.saveAccount(Account("11111111-1111-1111-1111-111111111111", "Cuenta", AccountType.OTRA, "EUR", 0, false, 1))
        sync.publishAccounts()
        val inFlight = db.syncDao().observeOutbox().first().single()
        val transport = SyncTransport { request ->
            when {
                request.pathAndQuery.startsWith("/auth/v1/token") -> SyncHttpResponse(
                    200, """{"access_token":"a","refresh_token":"r","expires_in":3600}""",
                )
                else -> { db.syncDao().deleteOutbox(inFlight.id); SyncHttpResponse(409, "{}") }
            }
        }
        val auth = SyncAuthClient(transport, MemorySessionStore(), now = { 0L })
        auth.signIn("a@b.es", "secret")
        settingsRule.repository.setSyncConfiguration("https://example.supabase.co", "sb_publishable_test")
        val remoteSync = SyncRepository(db, settingsRule.repository, ledger, { _, _ -> auth }, clock = { 1_000L })

        assertEquals(OutboxResult.BLOCKED, remoteSync.processNextOutbox())
        assertEquals(0, db.syncDao().observeOutbox().first().size)
    }

    @Test fun `cerrar sesion borra el panel heredado y los precios sincronizados`() = runTest {
        val directory = noBackupFiles.newFolder("panel_rumbo")
        directory.resolve("profile.html").writeText("<html></html>")
        db.syncDao().upsertPrecios(listOf(SyncPrecioEntity("p", "2026-01-01", "1", "Fondos", "2026-01-01T00:00:00Z")))

        sync.signOut()

        assertFalse(directory.exists())
        assertTrue(db.syncDao().observePrecios().first().isEmpty())
    }

    @Test fun `iniciar la sincronizacion borra solo la copia heredada aunque no haya sesion`() = runTest {
        val directory = noBackupFiles.newFolder("panel_rumbo")
        directory.resolve("profile.html").writeText("<html></html>")
        directory.resolve("profile.metadata.json").writeText("{}")
        val retained = noBackupFiles.newFile("otro_archivo")

        sync.synchronize()
        sync.synchronize()

        assertFalse(directory.exists())
        assertTrue(retained.isFile)
    }

    @Test fun `iniciar la sincronizacion y cerrar sesion permiten que no exista la copia heredada`() = runTest {
        sync.synchronize()
        sync.signOut()

        assertFalse(noBackupFiles.root.resolve("panel_rumbo").exists())
    }

    @Test fun `parte patrimonio se publica solo cuando existe la columna`() = runBlocking {
        settingsRule.repository.setSyncProfile("profile")
        ledger.saveAccount(Account("a", "Conjunta", AccountType.OTRA, "EUR", 12_345, false, 1, shareBasisPoints = 5_000))

        sync.publishAccounts()
        var json = JSONObject(db.syncDao().outboxFor("cuentas_app").single().json)
        assertFalse(json.has("parte_patrimonio"))

        settingsRule.repository.setSyncAccountShareSupported(true)
        db.syncDao().clearFingerprints()
        sync.publishAccounts()
        json = JSONObject(db.syncDao().outboxFor("cuentas_app").single().json)
        assertEquals(5_000, json.getInt("parte_patrimonio"))
        assertEquals(123.45, json.getDouble("saldo"), 0.0)
    }

    @Test fun `sin columna parte patrimonio la subida no envia el campo ni falla`() = runBlocking {
        ledger.saveAccount(Account("a", "Conjunta", AccountType.OTRA, "EUR", 12_345, false, 1, shareBasisPoints = 5_000))
        val sent = mutableListOf<JSONObject>()
        val transport = SyncTransport { request ->
            when {
                request.pathAndQuery.startsWith("/auth/v1/token") -> SyncHttpResponse(
                    200, """{"access_token":"a","refresh_token":"r","expires_in":3600}""",
                )
                request.pathAndQuery.startsWith("/rest/v1/cuentas_app?select=parte_patrimonio") -> SyncHttpResponse(400, "{}")
                request.pathAndQuery.startsWith("/rest/v1/perfiles?select=id") -> SyncHttpResponse(200, """[{"id":"profile"}]""")
                request.pathAndQuery.startsWith("/rest/v1/perfiles?") -> SyncHttpResponse(
                    200, """[{"id":"profile","nombre":"Principal","orden":0,"deleted_at":null,"updated_at":"2026-01-01T00:00:00Z"}]""",
                )
                request.method == "POST" -> {
                    sent += JSONObject(request.body.orEmpty())
                    SyncHttpResponse(201, "")
                }
                else -> SyncHttpResponse(200, "[]")
            }
        }
        val remoteSync = SyncRepository(db, settingsRule.repository, ledger, { _, _ ->
            SyncAuthClient(transport, MemorySessionStore(), now = { 0L })
        }, clock = { 1_000L })

        remoteSync.signIn("https://example.supabase.co", "sb_publishable_test", "a@b.es", "secret")

        val accountJson = sent.single { it.optString("nombre") == "Conjunta" }
        assertFalse(accountJson.has("parte_patrimonio"))
    }

    @Test fun `parte patrimonio remota valida se lee e invalida conserva local`() = runBlocking {
        val id = "44444444-4444-4444-4444-444444444444"
        val account = Account(id, "Conjunta", AccountType.OTRA, "EUR", 0, false, 1, shareBasisPoints = 5_000)
        ledger.saveAccount(account)

        suspend fun pull(value: String, updated: String) {
            val row = """[{"id":"$id","nombre":"Conjunta","tipo":"otra","moneda":"EUR","parte_patrimonio":$value,"deleted_at":null,"updated_at":"$updated"}]"""
            val client = SyncAuthClient(SyncTransport { request ->
                if (request.pathAndQuery.startsWith("/auth/v1/token"))
                    SyncHttpResponse(200, """{"access_token":"a","refresh_token":"r","expires_in":3600}""")
                else SyncHttpResponse(200, row)
            }, MemorySessionStore(), now = { 0L })
            client.signIn("a@b.es", "secret")
            sync.pullTable("cuentas_app", client)
        }

        pull("3333", "2026-01-01T00:00:00Z")
        assertEquals(3_333, ledger.accounts.first().single().shareBasisPoints)
        assertTrue(settingsRule.repository.settings.first().syncAccountShareSupported)
        pull("10001", "2026-01-02T00:00:00Z")
        assertEquals(3_333, ledger.accounts.first().single().shareBasisPoints)
        pull("null", "2026-01-03T00:00:00Z")
        assertEquals(3_333, ledger.accounts.first().single().shareBasisPoints)
    }

    private class MemorySessionStore : SessionStore {
        override suspend fun readRefreshToken(): String? = null
        override suspend fun writeRefreshToken(token: String) = Unit
        override suspend fun clear() = Unit
    }

    private suspend fun publishedHistory(accountId: String) = JSONObject(
        db.syncDao().observeOutbox().first().single {
            it.tabla == "cuentas_app" && it.filaId == SyncRepository.accountIdToRemoteId(accountId)
        }.json,
    ).getJSONArray("historial")

    private fun transaction(id: String, accountId: String, date: LocalDate, amount: Long) = Transaction(
        id, TransactionType.INGRESO, amount, "EUR", date, accountId, null, "", "", "",
        TransactionSource.MANUAL, 1, 1,
    )
}
