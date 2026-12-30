package com.mipatrimonio.app.data.importer

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.db.AccountBalanceEntity
import com.mipatrimonio.app.data.db.SyncProductoEntity
import com.mipatrimonio.app.data.db.SyncSerieEntity
import com.mipatrimonio.app.data.prices.fxKey
import com.mipatrimonio.app.data.db.SyncOutboxEntity
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.data.sync.*
import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.AccountType
import com.mipatrimonio.app.testutil.SettingsStoreRule
import java.math.BigDecimal
import java.net.URLDecoder
import java.time.LocalDate
import com.mipatrimonio.app.data.prices.MarketHttp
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
    private val balances = linkedMapOf<String, JSONObject>()
    private val accounts = linkedMapOf<String, JSONObject>()
    private val now = { 1_735_689_600_000L }
    private var onBalanceGet: (suspend () -> Unit)? = null
    private lateinit var client: SyncAuthClient
    private var token: String? = "test"
    private var movementResponse: SyncHttpResponse? = null
    private var balanceRejection: SyncHttpResponse? = null
    private var movementPosts = 0
    private val movementQueries = mutableListOf<String>()
    private var interrupted = false
    private var online = true
    private var forbidCloud = false
    private var scheduled = 0

    @Before fun setup() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        val ledger = LedgerRepository(db) { 1000L }
        ledger.saveAccount(Account("local", "Neverless cash", AccountType.OTRA, "EUR", 0, false, 1, useInApp = false))
        accounts[account] = JSONObject("""{"id":"$account","perfil_id":"profile","nombre":"Neverless cash","moneda":"EUR","archivada":false}""")
        client = SyncAuthClient(SyncTransport(::respond), object : SessionStore {
            override suspend fun readRefreshToken() = token
            override suspend fun writeRefreshToken(token: String) = Unit
            override suspend fun clear() { token = null }
        }, now = { 0L })
        settings.repository.setSyncConfiguration("https://example.test", "test")
        settings.repository.setSyncProfile("profile")
        sync = SyncRepository(db, settings.repository, ledger, { _, _ -> client },
            clock = { 1000L }, today = { LocalDate.of(2025, 1, 1) }, onOutboxEnqueued = { scheduled++ })
        repository = NeverlessRepository(db, settings.repository, sync, now = now)
    }

    @After fun close() {
        db.close()
    }

    private suspend fun preview(text: String) =
        repository.preview((validateNeverlessCsv(text.toByteArray()) as NeverlessCsvValidation.Valid).table)

    private suspend fun respond(request: SyncHttpRequest): SyncHttpResponse {
        if (forbidCloud) throw AssertionError("Petición a la nube en modo local")
        if (!online) throw SyncConnectionException("offline")
        val path = request.pathAndQuery
        if (path.startsWith("/auth/")) return SyncHttpResponse(200, """{"access_token":"test","refresh_token":"test"}""")
        val rows = when (val table = path.substringBefore('?').substringAfterLast('/')) {
            "cuentas_app" -> accounts
            "saldos_cuenta" -> balances
            "movimientos" -> remote
            "productos" -> linkedMapOf("p" to JSONObject("""{"id":"p","perfil_id":"profile","nombre":"Bitcoin","tipo":"cripto","fuente":"yahoo","codigo":"BTC-EUR","updated_at":"2024-01-01T00:00:00Z"}"""))
            "tipos_cambio" -> linkedMapOf("prior" to JSONObject("""{"moneda":"USD","fecha":"2024-01-02","tipo":"0.80"}"""))
            else -> error(table)
        }
        if (request.method == "POST") {
            if (rows === remote) movementPosts++
            if (rows === balances) balanceRejection?.let { return it }
            val row = JSONObject(requireNotNull(request.body))
            val id = row.getString("id")
            if (rows === balances && balances.any { (key, other) ->
                    key != id && other.isNull("deleted_at") && row.isNull("deleted_at") &&
                        other.getString("fecha") == row.getString("fecha") &&
                        other.getString("cuenta_id") == row.getString("cuenta_id")
                }) return SyncHttpResponse(409, "{}")
            val merged = rows.getOrPut(id) { JSONObject() }
            row.keys().forEach { merged.put(it, row.get(it)) }
            merged.put("updated_at", "2024-01-04T00:00:00Z")
            if (interrupted) throw SyncConnectionException("offline")
            return SyncHttpResponse(201, "")
        }
        val params = path.substringAfter('?').split('&').map {
            URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8")
        }
        if (rows === remote) {
            movementQueries.add(path)
            movementResponse?.let { return it }
        }
        if (rows === balances && request.method == "GET") onBalanceGet?.invoke()
        var result = rows.values.toList()
        for ((key, filter) in params) {
            when (key) {
                "select", "limit", "offset" -> continue
                "order" -> result = result.sortedBy { it.optString(filter.substringBefore('.')) }
                else -> result = result.filter { row ->
                    val value = if (key == "extra->>neverlessId") row.optJSONObject("extra")?.optString("neverlessId")
                        else if (row.isNull(key)) null else row.optString(key)
                    val target = filter.substringAfter('.')
                    when (filter.substringBefore('.')) {
                        "eq" -> value == target
                        "is" -> target == "null" && value == null
                        "gte" -> value != null && value >= target
                        "lte" -> value != null && value <= target
                        else -> error(filter)
                    }
                }
            }
        }
        val query = params.toMap()
        return SyncHttpResponse(200, JSONArray(result.drop(query["offset"]?.toInt() ?: 0)
            .take(query["limit"]?.toInt() ?: 1000)).toString())
    }

    private suspend fun drain() {
        repeat(12) {
            val result = sync.processNextOutbox()
            if (result == OutboxResult.EMPTY) return
            assertEquals(OutboxResult.SENT, result)
        }
        fail("Quedan envíos")
    }

    @Test fun `repetir antes de enviar y reintentar tras perder la respuesta no duplica`() = runBlocking {
        val approved = preview(csv)
        assertTrue(db.syncDao().allMovimientos().isEmpty())
        val result = repository.confirm(approved)
        assertTrue(scheduled > 0)
        assertEquals(1, result.operations.size)
        assertEquals(6000L, result.balances.values.single())
        assertEquals(1, repository.confirm(approved).duplicates)
        assertEquals(1, db.accountBalanceDao().getAllForBackup().size)
        sendUntilMovement()
        interrupted = true
        assertEquals(OutboxResult.RETRY, sync.processNextOutbox())
        interrupted = false
        assertEquals(OutboxResult.SENT, sync.processNextOutbox())
        drain()
        val row = remote.values.single()
        assertEquals("importacion", row.getString("origen"))
        assertEquals("neverless", row.getJSONObject("extra").getString("origen"))
        assertEquals("buy", row.getJSONObject("extra").getString("neverlessId"))
        assertEquals(1, preview(csv).plan.duplicates)
        remote.clear()
        val restored = repository.confirm(preview(csv))
        assertEquals(1, restored.operations.size)
        assertEquals(row.getString("id"), db.syncDao().allMovimientos().single().id)
    }

    @Test fun `tras perder la respuesta reenvia la compra propia aunque tambien exista otra en la web`() = runBlocking {
        repository.confirm(preview(csv))
        sendUntilMovement()
        interrupted = true
        assertEquals(OutboxResult.RETRY, sync.processNextOutbox())
        interrupted = false
        val ownId = remote.keys.single()
        remote["web"] = webMovement("web")
        assertEquals(OutboxResult.SENT, sync.processNextOutbox())
        assertEquals(2, movementPosts)
        assertEquals(ownId, db.syncDao().allMovimientos().single().id)
        assertTrue(db.syncDao().outboxFor("movimientos").isEmpty())
    }

    @Test fun `edicion antes del primer envio conserva extra al compactar la cola`() = runBlocking {
        repository.confirm(preview(csv))
        val id = db.syncDao().allMovimientos().single().id
        sync.editarMovimientoInversion(id, LocalDate.of(2024, 1, 3), 4100, BigDecimal("0.01"), null, "local", "Cambio")
        db.syncDao().dropSupersededOutbox()
        val row = JSONObject(db.syncDao().outboxFor("movimientos").single().json)
        assertEquals("buy", row.getJSONObject("extra").getString("neverlessId"))
        assertEquals(1, preview(csv).plan.changed)
    }

    @Test fun `busqueda local descarga cada pagina una vez por tanda sin filtrar campos privados en la URL`() = runBlocking {
        repeat(1000) { remote["$it"] = webMovement("$it").put("extra", JSONObject.NULL) }
        remote["a"] = webMovement("a").put("tipo", "dividendo")
        remote["b"] = webMovement("b").put("deleted_at", "2024-01-05T00:00:00Z")
        remote["c"] = webMovement("c").put("perfil_id", "otro")
        remote["web"] = webMovement("web")
        val batch = ImportedBatch()
        assertEquals("web", batch.matches(client, "profile", "compra", "buy").single().getString("id"))
        assertEquals("a", batch.matches(client, "profile", "dividendo", "buy").single().getString("id"))
        assertTrue(batch.matches(client, "profile", "compra", "otro").isEmpty())
        assertEquals(2, movementQueries.size)
        assertTrue(movementQueries.none { "tipo" in it || "extra" in it || "buy" in it })
        assertEquals("c", batch.matches(client, "otro", "compra", "buy").single().getString("id"))
        remote.remove("web")
        assertTrue(ImportedBatch().matches(client, "profile", "compra", "buy").isEmpty())
    }

    @Test fun `detecta en la segunda pagina la compra hecha en la web tras la vista previa`() = runBlocking {
        val approved = preview(csv)
        repeat(1000) { remote["$it"] = webMovement("$it").put("extra", JSONObject.NULL).put("tipo", "dividendo") }
        remote["web"] = webMovement("web")
        val plan = repository.confirm(approved)
        assertEquals(1, plan.duplicates)
        assertEquals(0, plan.changed)
        assertTrue(db.syncDao().outboxFor("movimientos").isEmpty())
    }

    @Test fun `fallo al anotar el saldo revierte operaciones y envios`() = runBlocking {
        val approved = preview(csv)
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER reject_balance BEFORE INSERT ON account_balance BEGIN SELECT RAISE(ABORT, 'test'); END",
        )
        assertEquals(NeverlessError.SAVE, failure { repository.confirm(approved) })
        assertTrue(db.syncDao().allMovimientos().isEmpty())
        assertNull(db.syncDao().firstOutbox())
        assertEquals(0, scheduled)
    }

    @Test fun `sin red o con cuenta archivada no se guarda`() = runBlocking {
        val approved = preview(csv)
        online = false
        assertEquals(NeverlessError.CONNECTION, failure { repository.confirm(approved) })
        online = true
        db.accountDao().upsert(db.accountDao().getAllForBackup().single().copy(archived = true))
        assertEquals(NeverlessError.NO_ACCOUNT, failure { preview(csv) })
        assertNull(db.syncDao().firstOutbox())
    }

    private suspend fun sendUntilMovement() {
        assertEquals("cuentas_app", db.syncDao().firstOutbox()?.tabla)
        assertEquals(OutboxResult.SENT, sync.processNextOutbox())
        assertEquals("saldos_cuenta", db.syncDao().firstOutbox()?.tabla)
        assertEquals(OutboxResult.SENT, sync.processNextOutbox())
        assertEquals("movimientos", db.syncDao().firstOutbox()?.tabla)
    }

    private fun closing(id: String, date: String = "2024-01-03") = JSONObject(
        """{"id":"$id","cuenta_id":"$account","fecha":"$date","saldo":"72","updated_at":"2024-01-04T00:00:00Z"}""",
    )

    @Test fun `el 409 descarga el cierre web y deja salir la compra`() = runBlocking {
        repository.confirm(preview(csv))
        val id = db.accountBalanceDao().getAllForBackup().single().id
        balances["web"] = closing("web")
        drain()
        assertEquals("web", db.accountBalanceDao().getAllForBackup().single().id)
        assertNull(db.syncDao().fingerprint("balance:$id"))
        assertEquals(1, remote.size)
        assertEquals(1, balances.size)
    }

    @Test fun `el 409 por clave ajena bloquea el saldo pendiente y registra el error`() = runBlocking {
        repository.confirm(preview(csv))
        assertEquals(OutboxResult.SENT, sync.processNextOutbox())
        balanceRejection = SyncHttpResponse(409, """{"code":"23503"}""")
        assertEquals(OutboxResult.BLOCKED, sync.processNextOutbox())
        val pending = db.syncDao().outboxFor("saldos_cuenta").single()
        assertEquals(1, pending.intentos)
        assertTrue(pending.ultimoError.orEmpty().contains("409"))
        assertTrue(pending.ultimoError.orEmpty().contains("23503"))
        assertTrue(remote.isEmpty())
    }

    @Test fun `la descarga sustituye el saldo pendiente antes del envio`() = runBlocking {
        repository.confirm(preview(csv))
        balances["web"] = closing("web")
        sync.pullTable("saldos_cuenta")
        assertTrue(db.syncDao().outboxFor("saldos_cuenta").isEmpty())
        assertEquals(7200L, db.accountBalanceDao().getAllForBackup().single().balanceMinor)
    }

    @Test fun `sin red la consulta previa se reintenta sin gastar intentos`() = runBlocking {
        repository.confirm(preview(csv))
        sendUntilMovement()
        online = false
        assertEquals(OutboxResult.RETRY, sync.processNextOutbox())
        assertEquals(0, db.syncDao().outboxFor("movimientos").single().intentos)
        assertEquals(0, movementPosts)
    }

    @Test fun `consulta previa con 400 bloquea la compra`() = runBlocking {
        checkFailedLookup(SyncHttpResponse(400, "{}"), OutboxResult.BLOCKED)
    }

    @Test fun `consulta previa ilegible bloquea la compra`() = runBlocking {
        checkFailedLookup(SyncHttpResponse(200, "["), OutboxResult.BLOCKED)
    }

    private suspend fun checkFailedLookup(response: SyncHttpResponse, expected: OutboxResult) {
        repository.confirm(preview(csv))
        sendUntilMovement()
        movementResponse = response
        assertEquals(expected, sync.processNextOutbox())
        val pending = db.syncDao().outboxFor("movimientos").single()
        assertEquals(1, pending.intentos)
        assertFalse(pending.ultimoError.isNullOrBlank())
        assertEquals(0, movementPosts)
    }

    @Test fun `consulta previa con 500 registra el error y al reintentar prevalece la compra web`() = runBlocking {
        checkFailedLookup(SyncHttpResponse(500, "{}"), OutboxResult.RETRY)
        movementResponse = null
        remote["a"] = webMovement("a").put("perfil_id", "otro")
        remote["b"] = webMovement("b").put("tipo", "dividendo")
        remote["c"] = webMovement("c").put("deleted_at", "2024-01-05T00:00:00Z")
        remote["d"] = webMovement("d").put("extra", JSONObject().put("neverlessId", "otro"))
        remote["web"] = webMovement("web")
        drain()
        assertEquals(5, remote.size)
        assertEquals("web", db.syncDao().allMovimientos().single().id)
    }

    @Test fun `conserva el cierre movido en la nube y despues el movido en local`() = runBlocking {
        repository.confirm(preview(csv))
        drain()
        val dao = db.accountBalanceDao()
        val id = balances.keys.single()
        balances[id] = closing(id, "2024-01-04")
        dao.deleteAllForRestore()
        repository.confirm(preview(csv))
        val replacement = dao.getAllForBackup().single()
        assertNotEquals(id, replacement.id)
        drain()
        assertEquals("2024-01-04", balances.getValue(id).getString("fecha"))
        balances.clear()
        dao.deleteAllForRestore()
        val moved = replacement.copy(id = id, epochDay = replacement.epochDay + 2)
        dao.upsert(moved)
        repository.confirm(preview(csv))
        assertEquals(moved, dao.getById(id))
        assertEquals(2, dao.getAllForBackup().size)
    }

    @Test fun `publica la cuenta sin borrar huellas de saldo y reenvia un cierre identico`() = runBlocking {
        repository.confirm(preview(csv))
        val payload = JSONObject(db.syncDao().outboxFor("cuentas_app").single().json)
        assertEquals(account, payload.getString("id"))
        assertEquals(0, BigDecimal("60").compareTo(payload.get("saldo").toString().toBigDecimal()))
        drain()
        val id = balances.keys.single()
        val fingerprint = db.syncDao().fingerprint("balance:$id")
        assertNotNull(fingerprint)
        sync.publishAccounts()
        assertNull(db.syncDao().firstOutbox())
        assertEquals(fingerprint, db.syncDao().fingerprint("balance:$id"))
        balances.clear()
        db.accountBalanceDao().deleteAllForRestore()
        repository.confirm(preview(csv))
        assertEquals(id, db.syncDao().outboxFor("saldos_cuenta").single().filaId)
    }

    @Test fun `cambiar el perfil durante la consulta impide guardar`() = runBlocking {
        val approved = preview(csv)
        onBalanceGet = { settings.repository.setSyncProfile("otro") }
        assertEquals(NeverlessError.CHANGED, failure { repository.confirm(approved) })
        assertNull(db.syncDao().firstOutbox())
    }

    @Test fun `cerrar sesion durante la consulta impide guardar`() = runBlocking {
        val approved = preview(csv)
        onBalanceGet = { client.signOut() }
        assertEquals(NeverlessError.CHANGED, failure { repository.confirm(approved) })
        assertNull(db.syncDao().firstOutbox())
    }

    @Test fun `editar tras enviar conserva extra y restaurar limpia la retencion`() = runBlocking {
        repository.confirm(preview(csv))
        drain()
        val id = remote.keys.single()
        sync.editarMovimientoInversion(id, LocalDate.of(2024, 1, 3), 4100, BigDecimal("0.01"), null, "local", "Cambio")
        sync.pullTable("movimientos")
        assertEquals(4100L, db.syncDao().allMovimientos().single().importeMinor)
        drain()
        val row = remote.getValue(id)
        assertEquals("Cambio", row.getString("nota"))
        assertEquals("buy", row.getJSONObject("extra").getString("neverlessId"))
        row.put("deleted_at", "2024-01-05T00:00:00Z").put("retencion", "2")
        repository.confirm(preview(csv))
        drain()
        assertTrue(row.isNull("deleted_at"))
        assertTrue(row.isNull("retencion"))
    }

    @Test fun `la descarga respeta tambien una edicion manual pendiente`() = runBlocking {
        val row = webMovement("manual").put("origen", "manual").put("extra", JSONObject.NULL)
        remote["manual"] = row
        val dao = db.syncDao()
        dao.upsertMovimiento(requireNotNull(row.neverlessMovement()).row.copy(importeMinor = 4200L))
        dao.upsertOutbox(SyncOutboxEntity(
            tabla = "movimientos", filaId = "manual", creadoAt = 1000L,
            json = JSONObject(row.toString()).put("importe", "42").toString(),
        ))
        sync.pullTable("movimientos")
        assertEquals(4200L, dao.allMovimientos().single().importeMinor)
    }

    @Test fun `un solo hoy para pedir cambios y descartar intereses futuros`() = runBlocking {
        var reads = 0L
        val market = MarketHttp { throw AssertionError("Interés futuro") }
        repository = NeverlessRepository(db, settings.repository, sync, market) {
            LocalDate.of(2024, 1, 2).plusDays(reads++).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        }
        val text = csv.lines().first() + "\ni,2024-01-03,Deposit,BTC,0.01,,,,,prime interest,1000"
        val plan = preview(text).plan
        assertEquals(NeverlessIssue.INVALID_DATE, plan.warnings.single().kind)
        assertTrue(plan.operations.isEmpty())
    }

    @Test fun `interes con cambio del dia aunque exista el anterior`() = runBlocking {
        val market = MarketHttp {
            val time = LocalDate.of(2024, 1, 3).atTime(12, 0).atZone(java.time.ZoneId.systemDefault()).toEpochSecond()
            """{"chart":{"result":[{"timestamp":[$time],"indicators":{"quote":[{"close":[0.95]}]}}]}}"""
        }
        repository = NeverlessRepository(db, settings.repository, sync, market, now)
        val text = csv.lines().first() + "\ni,2024-01-03,Deposit,BTC,0.01,,,,,prime interest,1000"
        val plan = repository.confirm(preview(text))
        assertEquals(listOf(950L, 950L), plan.operations.map { it.amountMinor })
        drain()
        assertEquals(setOf("compra", "dividendo"), remote.values.map { it.getString("tipo") }.toSet())
        assertEquals(2, preview(text).plan.duplicates)
    }

    @Test fun `varias cuentas activas impiden la importacion`() = runBlocking {
        accounts["otra"] = JSONObject(accounts.getValue(account).toString()).put("id", "otra")
        assertEquals(NeverlessError.MULTIPLE_ACCOUNTS, failure { preview(csv) })
        accounts.getValue("otra").put("archivada", true)
        assertEquals(1, preview(csv).plan.operations.size)
    }

    @Test fun `importe fecha o JSON ilegibles en la nube dan INVALID`() = runBlocking {
        remote["web"] = webMovement("web").put("importe", "ilegible")
        assertEquals(NeverlessError.INVALID, failure { preview(csv) })
        remote["web"] = webMovement("web").put("fecha", "2024-02-31")
        assertEquals(NeverlessError.INVALID, failure { preview(csv) })
        remote.clear()
        movementResponse = SyncHttpResponse(200, "[")
        assertEquals(NeverlessError.INVALID, failure { preview(csv) })
        assertNull(db.syncDao().firstOutbox())
    }

    private suspend fun local(market: MarketHttp = MarketHttp { throw AssertionError("Consulta de cambio") }) {
        forbidCloud = true
        settings.repository.setSyncProfile(null)
        db.syncDao().upsertProducto(SyncProductoEntity(
            "btc", LOCAL_PROFILE, "Bitcoin", null, "cripto", "EUR", null, null,
            "2024-01-01T00:00:00Z", "yahoo", codigo = "BTC-EUR",
        ))
        repository = NeverlessRepository(db, settings.repository, sync, market, now)
    }

    @Test fun localRepiteSinColaYConservaCorrecciones() = runBlocking {
        local()
        val first = repository.confirm(preview(csv))
        assertFalse(first.warnings.any { it.kind == NeverlessIssue.RATE_FAILED })
        assertEquals(6000L, first.balances.values.single())
        val dao = db.syncDao()
        val buy = dao.movimientosOf(LOCAL_PROFILE).single()
        assertEquals(java.util.UUID.nameUUIDFromBytes("neverless:local:compra:buy".toByteArray()).toString(), buy.id)
        assertEquals("importacion", buy.origen)
        assertEquals("buy", JSONObject(requireNotNull(buy.extra)).getString(NEVERLESS_ID))
        val repeat = repository.confirm(preview(csv))
        assertEquals(1, repeat.duplicates)
        assertEquals(0, repeat.changed)
        assertEquals(1, repeat.existingBalances)
        dao.upsertMovimiento(buy.copy(importeMinor = 4100))
        val edited = repository.confirm(preview(csv))
        assertEquals(1, edited.changed)
        assertEquals(4100L, dao.movimientosOf(LOCAL_PROFILE).single().importeMinor)
        assertNull(dao.firstOutbox())
        assertEquals(0, scheduled)
    }

    @Test fun localOrdenaCompraAntesDeVentaYRespetaSaldoManual() = runBlocking {
        local()
        val day = LocalDate.parse("2024-01-03").toEpochDay()
        db.accountBalanceDao().upsert(AccountBalanceEntity("manual", "local", day, 1234L, 1L))
        val plan = repository.confirm(preview(csv + "\nsell,2024-01-03,Trade,EUR,45,BTC,0.01"))
        assertEquals(1, plan.changedBalances)
        assertEquals(1234L, db.accountBalanceDao().getAllForBackup().single().balanceMinor)
        val rows = db.syncDao().movimientosOf(LOCAL_PROFILE).sortedBy { it.creadoAt }
        assertEquals(listOf("compra", "venta"), rows.map { it.tipo })
        assertTrue(requireNotNull(rows.first().creadoAt) < requireNotNull(rows.last().creadoAt))
    }

    @Test fun localRevierteOperacionesSiFallaSaldo() = runBlocking {
        local()
        val approved = preview(csv)
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER reject_balance BEFORE INSERT ON account_balance BEGIN SELECT RAISE(ABORT, 'test'); END",
        )
        assertEquals(NeverlessError.SAVE, failure { repository.confirm(approved) })
        assertTrue(db.syncDao().allMovimientos().isEmpty())
        assertTrue(db.accountBalanceDao().getAllForBackup().isEmpty())
    }

    @Test fun localExigeUnaCuentaActiva() = runBlocking {
        local()
        val dao = db.accountDao()
        val row = requireNotNull(dao.getById("local"))
        dao.upsert(row.copy(archived = true))
        assertEquals(NeverlessError.NO_ACCOUNT, failure { preview(csv) })
        dao.upsert(row)
        dao.upsert(row.copy(id = "otra", name = "Neverless dos"))
        assertEquals(NeverlessError.MULTIPLE_ACCOUNTS, failure { preview(csv) })
    }

    @Test fun cambiarDeModoInvalidaLaVistaPreviaEnAmbosSentidos() = runBlocking {
        val cloudPlan = preview(csv)
        local()
        assertEquals(NeverlessError.CHANGED, failure { repository.confirm(cloudPlan) })
        val localPlan = preview(csv)
        settings.repository.setSyncProfile("profile")
        assertEquals(NeverlessError.CHANGED, failure { repository.confirm(localPlan) })
        assertTrue(db.syncDao().allMovimientos().isEmpty())
        assertTrue(db.accountBalanceDao().getAllForBackup().isEmpty())
        assertNull(db.syncDao().firstOutbox())
    }

    @Test fun sinCambioSeOmiteSoloElInteresEnAmbosModos() = runBlocking {
        val offline = MarketHttp { throw java.io.IOException() }
        val text = csv + "\ni,2024-01-12,Deposit,BTC,0.01,,,,,prime interest,1000"
        repository = NeverlessRepository(db, settings.repository, sync, offline, now)
        assertTrue(preview(text).plan.warnings.any { it.kind == NeverlessIssue.RATE_FAILED })
        local(offline)
        val plan = repository.confirm(preview(text))
        assertTrue(plan.warnings.any { it.kind == NeverlessIssue.RATE_FAILED })
        assertEquals("buy", plan.operations.single().neverlessId)
        assertEquals(NeverlessIssue.RATE_FAILED, plan.warnings.single().kind)
    }

    @Test fun localNoConsultaElProveedorSiTieneElCambio() = runBlocking {
        local()
        db.syncDao().upsertSeries(listOf(SyncSerieEntity(fxKey("USD").code, "2024-01-03", "0.95")))
        val text = csv.lines().first() + "\ni,2024-01-03,Deposit,BTC,0.01,,,,,prime interest,1000"
        val plan = repository.confirm(preview(text))
        assertFalse(plan.warnings.any { it.kind == NeverlessIssue.RATE_FAILED })
        assertEquals(listOf(950L, 950L), plan.operations.map { it.amountMinor })
    }

    @Test fun localUsaSerieGuardadaYReproduceCasosWeb() = runBlocking {
        local(MarketHttp { """{"chart":{"result":[]}}""" })
        val data = JSONObject(requireNotNull(javaClass.getResourceAsStream("/casos_neverless.json"))
            .bufferedReader().use { it.readText() })
        val products = data.getJSONArray("products")
        val rows = List(products.length()) { products.getJSONObject(it) }
        rows.forEach {
            db.syncDao().upsertProducto(SyncProductoEntity(
                it.getString("id"), LOCAL_PROFILE, it.getString("nombre"), null, it.getString("tipo"), "EUR",
                it.nullableString("identificador"), null, "2024-01-01T00:00:00Z", it.getString("fuente"),
                codigo = it.nullableString("codigo"),
            ))
        }
        val rates = data.getJSONObject("rates").let { values ->
            values.keys().asSequence().associate { LocalDate.parse(it) to values.getString(it).toBigDecimal() }
        }
        db.syncDao().upsertSeries(rates.map { SyncSerieEntity(fxKey("USD").code, it.key.toString(), it.value.toString()) })
        val balance = data.getJSONArray("balances").getJSONObject(0)
        val day = LocalDate.parse(balance.getString("fecha"))
        val minor = com.mipatrimonio.app.domain.model.MoneyMath.toMinor(balance.getString("saldo").toBigDecimal(), "EUR")
        db.accountBalanceDao().upsert(AccountBalanceEntity("manual", "local", day.toEpochDay(), minor, 1L))
        val table = CsvParser.parse(data.getString("csv"))
        val expected = NeverlessPlanner.plan(table, account, rows.mapNotNull { it.neverlessProduct() },
            emptyList(), mapOf(day to minor), rates, LocalDate.of(2024, 3, 1))
        assertEquals(expected, repository.confirm(repository.preview(table)))
    }

    private fun webMovement(id: String) = JSONObject(
        """{"id":"$id","perfil_id":"profile","producto_id":"p","tipo":"compra","fecha":"2024-01-03","cuenta_id":"$account","unidades":"0.01","importe":"40","origen":"importacion","extra":{"neverlessId":"buy"},"updated_at":"2024-01-04T00:00:00Z"}""",
    )

    private suspend fun failure(block: suspend () -> Unit): NeverlessError? =
        (runCatching { block() }.exceptionOrNull() as? NeverlessException)?.reason
}
