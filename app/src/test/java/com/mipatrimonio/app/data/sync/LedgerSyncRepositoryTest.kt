package com.mipatrimonio.app.data.sync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.db.BudgetCategoryEntity
import com.mipatrimonio.app.data.db.BudgetEntity
import com.mipatrimonio.app.data.db.CategoryEntity
import com.mipatrimonio.app.data.db.RecurringRuleEntity
import com.mipatrimonio.app.data.db.TransactionEntity
import com.mipatrimonio.app.data.db.TransferEntity
import com.mipatrimonio.app.data.db.toDomain
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.data.repository.RecurringRepository
import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.AccountType
import com.mipatrimonio.app.domain.model.RecurringKind
import com.mipatrimonio.app.domain.model.isInvestment
import com.mipatrimonio.app.testutil.SettingsStoreRule
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LedgerSyncRepositoryTest {
    @get:Rule val settingsRule = SettingsStoreRule()
    private lateinit var db: AppDatabase
    private lateinit var sync: SyncRepository
    private val server = FakeSupabase()
    private val t0 = 1_760_000_123_456L
    private val day = LocalDate.of(2026, 3, 5)
    private val accountA = "11111111-1111-1111-1111-111111111111"
    private val accountB = "22222222-2222-2222-2222-222222222222"
    private val profile = "99999999-9999-9999-9999-999999999999"
    private val catFood = "33333333-3333-3333-3333-333333333333"

    @Before fun setUp() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        val ledger = LedgerRepository(db) { t0 }
        sync = SyncRepository(db, settingsRule.repository, ledger, { _, _ -> error("No se usa") }, clock = { t0 }, today = { day })
        settingsRule.repository.setSyncProfile(profile)
        settingsRule.repository.setSyncLedgerEnabled(true)
        ledger.saveAccount(Account(accountA, "A", AccountType.CORRIENTE, "EUR", 0, false, 1))
        ledger.saveAccount(Account(accountB, "B", AccountType.CORRIENTE, "EUR", 0, false, 1))
    }

    @After fun tearDown() = db.close()

    private fun category(id: String = catFood, updatedAt: Long = t0, parent: String? = null, kind: String? = null) =
        CategoryEntity(id, "Comida", "GASTO", parent, 0xFF112233L, false, 3, "icono", kind, null, updatedAt)

    private fun txn(id: String, updatedAt: Long = t0, category: String? = catFood, account: String = accountA, deletedAt: Long? = null) =
        TransactionEntity(
            id, "GASTO", 1234, "EUR", day.toEpochDay(), account, category, "Compra", "Tienda", "nota", "MANUAL",
            t0 - 10, updatedAt, null, deletedAt,
        )

    private fun remoteTxn(id: String, editedAt: Long, category: String? = catFood, deletedAt: Long? = null, amount: String = "5.50") =
        JSONObject().put("id", id).put("tipo", "GASTO").put("importe", java.math.BigDecimal(amount)).put("moneda", "EUR")
            .put("fecha", "2026-03-05").put("cuenta_id", accountA).put("categoria_id", category ?: JSONObject.NULL)
            .put("descripcion", "Web").put("comercio", "").put("notas", "").put("origen", "MANUAL")
            .put("grupo_padre_id", JSONObject.NULL).put("created_at", LedgerMapper.iso(t0 - 50))
            .put("deleted_at", deletedAt?.let(LedgerMapper::iso) ?: JSONObject.NULL)
            .put("editado_en", LedgerMapper.iso(editedAt)).put("editado_por", "web")

    private fun remoteCategory(id: String, editedAt: Long, deletedAt: Long? = null) =
        JSONObject().put("id", id).put("nombre", "Web").put("padre_id", JSONObject.NULL).put("color_argb", 4278190080L)
            .put("archivada", false).put("orden", 1).put("icono", JSONObject.NULL).put("tipo_inversion", JSONObject.NULL)
            .put("deleted_at", deletedAt?.let(LedgerMapper::iso) ?: JSONObject.NULL)
            .put("editado_en", LedgerMapper.iso(editedAt)).put("editado_por", "web")

    private suspend fun publish() = sync.publishLedgerNow(server.client())
    private suspend fun pull(vararg tables: String) = tables.forEach { sync.pullLedgerTable(requireNotNull(LedgerTable.byRemote(it)), server.client()) }
    private fun nameUuid(text: String) = UUID.nameUUIDFromBytes(text.toByteArray(Charsets.UTF_8)).toString()
    private fun progress() = runBlocking { sync.ledgerProgress.first() }

    private val orders = "ordenes_permanentes"

    private fun order(kind: RecurringKind) = RecurringRuleEntity(
        id = nameUuid(kind.name), kind = kind.name, amountMinor = 123456789L,
        currency = when (kind) {
            RecurringKind.GASTO -> "JPY"
            RecurringKind.INGRESO -> "BTC"
            else -> "EUR"
        },
        accountId = when (kind) {
            RecurringKind.GASTO -> nameUuid("JPY")
            RecurringKind.INGRESO -> nameUuid("BTC")
            else -> accountA
        },
        destinationAccountId = accountB.takeIf { kind == RecurringKind.TRANSFERENCIA },
        categoryId = null, description = "Cuota", merchant = "Tienda", startEpochDay = day.toEpochDay(),
        periodQuantity = 2, periodUnit = "MES", endEpochDay = day.plusYears(1).toEpochDay(),
        reminder = "PERSONALIZADO", reminderCustomDays = 3, lastGeneratedEpochDay = day.toEpochDay(),
        archived = kind == RecurringKind.VENTA, createdAt = t0 - 20, updatedAt = t0,
        productId = profile.takeIf { kind.isInvestment() },
        units = "1.12345678".takeIf { kind == RecurringKind.COMPRA },
        commissionMinor = 45L.takeIf { kind == RecurringKind.COMPRA },
        withholdingMinor = 19L.takeIf { kind == RecurringKind.DIVIDENDO },
    )

    @Test fun `las siete clases de orden vuelven a una base limpia sin reenvios`() = runBlocking {
        roundTripOrders(server.client(), encrypted = false)
    }

    @Test fun `las ordenes cifradas conservan importes unidades y fechas sin reenvios`() = runBlocking {
        val vault = FakeVault()
        vault.record.write(JSONObject().put("owner", server.userId).put("id", "m")
            .put("key", java.util.Base64.getEncoder().encodeToString(ByteArray(32) { it.toByte() })).toString())
        server.encryption = "activo"
        server.device = JSONObject().put("id", "m").put("estado", "autorizado")
        roundTripOrders(server.client(vault), encrypted = true)
    }

    private suspend fun roundTripOrders(client: SyncAuthClient, encrypted: Boolean) {
        val ledger = LedgerRepository(db) { t0 }
        for (currency in listOf("JPY", "BTC")) {
            ledger.saveAccount(Account(nameUuid(currency), currency, AccountType.CORRIENTE, currency, 0, false, 1))
        }
        val dao = db.recurringRuleDao()
        val original = RecurringKind.entries.map(::order).sortedBy { it.id }
        dao.insertAllForRestore(original)
        sync.publishLedgerNow(client)
        val rows = server.rows(orders)
        assertEquals(original.map { it.id }.toSet(), rows.keys)
        if (encrypted) {
            rows.values.forEach { row ->
                assertTrue(row.isNull("importe"))
                assertEquals(15, row.getJSONObject("cifrado").length())
            }
        } else {
            assertEquals("123456789", rows.getValue(order(RecurringKind.GASTO).id).getString("importe"))
            assertEquals("1.23456789", rows.getValue(order(RecurringKind.INGRESO).id).getString("importe"))
        }
        dao.deleteAllForRestore()
        db.syncDao().clearCursors()
        val sent = server.posts.size
        repeat(2) {
            sync.pullLedgerTable(LedgerTable.ORDENES, client)
            assertEquals(original, dao.getAllForBackup())
            sync.publishLedgerNow(client)
            assertEquals(sent, server.posts.size)
        }
    }

    @Test fun `una orden espera sus dos cuentas y categoria y omite enumerados desconocidos`() = runBlocking {
        val lateAccount = nameUuid("cuenta")
        val lateDestination = nameUuid("destino")
        val expected = order(RecurringKind.TRANSFERENCIA).copy(
            accountId = lateAccount, destinationAccountId = lateDestination, categoryId = catFood,
        )
        server.seed(orders, LedgerMapper.order(expected, env).json)
        for (field in listOf("tipo", "periodo_unidad", "recordatorio")) {
            val row = LedgerMapper.order(order(RecurringKind.TRANSFERENCIA).copy(id = nameUuid(field)), env).json
            server.seed(orders, row.put(field, "DESCONOCIDO"))
        }
        val ledger = LedgerRepository(db) { t0 }
        for (account in listOf(lateAccount, lateDestination)) {
            pull(orders)
            assertEquals(1, progress().waiting)
            assertEquals(3, progress().errors)
            ledger.saveAccount(Account(account, account, AccountType.CORRIENTE, "EUR", 0, false, 1))
        }
        pull(orders)
        assertEquals(1, progress().waiting)
        db.categoryDao().upsert(category())
        pull(orders)
        assertEquals(0, progress().waiting)
        assertEquals(listOf(expected), db.recurringRuleDao().getAllForBackup())
    }

    @Test fun `un 404 de ordenes conserva la subida pendiente hasta que exista la tabla`() = runBlocking {
        val local = order(RecurringKind.TRANSFERENCIA)
        db.recurringRuleDao().upsert(local)
        server.getMissing = true
        pull(orders)
        assertNull(db.syncDao().cursor(orders))
        server.postMissing = true
        publish()
        assertTrue(server.rows(orders).isEmpty())
        server.getMissing = false
        server.postMissing = false
        publish()
        assertEquals(setOf(local.id), server.rows(orders).keys)
    }

    private val cutoff = LocalDate.of(2026, 12, 30)
    private val today = cutoff.plusDays(3)
    private val zone = ZoneId.systemDefault()
    private val now = today.atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
    private val edit = cutoff.atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
    private val env = LedgerEnv(profile, emptyMap())

    private fun dailyOrder() = order(RecurringKind.GASTO).copy(
        accountId = accountA, currency = "EUR", amountMinor = 100, lastGeneratedEpochDay = null,
        startEpochDay = cutoff.minusDays(1).toEpochDay(), endEpochDay = today.minusDays(1).toEpochDay(),
        periodQuantity = 1, periodUnit = "DIA",
    )

    private suspend fun receiveOrder(entity: RecurringRuleEntity, author: String = "web") {
        server.seed(orders, LedgerMapper.order(entity, env).json.put("editado_por", author))
        pullOrdersAtNoon()
    }

    private suspend fun pullOrdersAtNoon() {
        val receiver = LedgerSync(db, settingsRule.repository) { now }
        receiver.pull(LedgerTable.ORDENES, server.client()) { error("Respuesta inesperada") }
    }

    @Test fun `borrar el 30 de diciembre desde la web conserva el 29 y retira el 1 de enero al recibir el dia 2`() = runBlocking {
        val recurring = RecurringRepository(db, { now }, { today })
        val original = dailyOrder()
        receiveOrder(original)
        assertEquals(4, recurring.generateAfterSync().movementsCreated)
        assertEquals(0, recurring.generateAfterSync().movementsCreated)
        receiveOrder(original.copy(updatedAt = edit, deletedAt = edit))
        assertNull(recurring.getRule(original.id))
        assertEquals(cutoff.minusDays(1).toEpochDay(), db.transactionDao().getAllLive().single().epochDay)
        assertEquals(3, db.transactionDao().getAllIncludingDeleted().count { it.deletedAt != null })
        recurring.saveRule(requireNotNull(db.recurringRuleDao().getByIdIncludingDeleted(original.id)).toDomain())
        receiveOrder(original.copy(updatedAt = edit + 1, deletedAt = edit))
        assertEquals(now, recurring.getRule(original.id)?.updatedAt)
    }

    @Test fun `una marca enviada mientras se edita en web no gana a la edicion`() = runBlocking {
        val recurring = RecurringRepository(db, { now }, { today })
        val original = dailyOrder()
        db.recurringRuleDao().upsert(original)
        publish()
        val changed = original.copy(amountMinor = 200, updatedAt = edit)
        server.seed(orders, LedgerMapper.order(changed, env).json.put("editado_por", "web"))
        recurring.generateAfterSync()
        assertEquals(original.updatedAt, recurring.getRule(original.id)?.updatedAt)
        publish()
        assertEquals("web", server.rows(orders).getValue(original.id).getString("editado_por"))
        pullOrdersAtNoon()
        assertEquals(3, recurring.generateAfterSync().movementsCreated)
        assertEquals(listOf(100L, 200L, 200L, 200L), db.transactionDao().getAllLive().sortedBy { it.epochDay }.map { it.amountMinor })
        assertEquals(0, recurring.generateAfterSync().movementsCreated)
    }

    @Test fun `el redondeo de microsegundos no desplaza la edicion al dia siguiente`() = runBlocking {
        val original = dailyOrder()
        val recurring = RecurringRepository(db, { now }, { today })
        receiveOrder(original)
        recurring.generateAfterSync()
        val midnight = cutoff.plusDays(1).atStartOfDay(zone).toInstant()
        val row = LedgerMapper.order(original.copy(amountMinor = 250), env).json
            .put("editado_por", "web").put("editado_en", midnight.minusNanos(1000).toString())
        server.seed(orders, row)
        pullOrdersAtNoon()
        val received = requireNotNull(recurring.getRule(original.id))
        assertEquals(midnight.toEpochMilli(), received.updatedAt)
        assertEquals(cutoff.minusDays(1), received.lastGeneratedDate)
        assertEquals(1, db.transactionDao().getAllLive().size)
    }

    @Test fun `editar y archivar en web retrocede la marca una vez y reactivar la conserva`() = runBlocking {
        val recurring = RecurringRepository(db, { now }, { today })
        val original = dailyOrder()
        receiveOrder(original)
        recurring.generateAfterSync()
        val archived = original.copy(description = "Cambio", updatedAt = edit, archived = true)
        receiveOrder(archived)
        assertEquals(1, db.transactionDao().getAllLive().size)
        assertEquals(0, recurring.generateAfterSync().movementsCreated)
        receiveOrder(archived.copy(archived = false, updatedAt = edit + 1))
        assertEquals(cutoff.minusDays(1), recurring.getRule(original.id)?.lastGeneratedDate)
        assertEquals(3, recurring.generateAfterSync().movementsCreated)
        assertEquals(3, db.transactionDao().getAllLive().count { it.description == "Cambio" })
    }

    @Test fun `contenido igual e inversiones conservan la marca mayor y otro movil trae su propia marca`() = runBlocking {
        val dao = db.recurringRuleDao()
        for (original in listOf(dailyOrder(), order(RecurringKind.COMPRA))) {
            dao.upsert(original.copy(lastGeneratedEpochDay = today.toEpochDay()))
            val remote = original.copy(updatedAt = edit, lastGeneratedEpochDay = cutoff.toEpochDay())
            receiveOrder(if (original.kind == "COMPRA") remote.copy(amountMinor = 300) else remote)
            val merged = requireNotNull(dao.getById(original.id))
            assertEquals(today.toEpochDay(), merged.lastGeneratedEpochDay)
            assertEquals(edit, merged.updatedAt)
        }
        val mobile = dailyOrder().copy(amountMinor = 400, updatedAt = edit + 1, lastGeneratedEpochDay = cutoff.toEpochDay())
        receiveOrder(mobile, "movil")
        assertEquals(mobile, dao.getById(mobile.id))
    }

    @Test fun `la primera subida envia las tablas del libro con editado_en real y ids traducidos`() = runBlocking {
        val categoryId = "gasto-comida"
        db.categoryDao().upsert(category(categoryId))
        db.transactionDao().upsert(txn("rec:regla1:2026-03-05", category = categoryId))
        db.transferDao().upsert(TransferEntity(accountA, accountA, accountB, 1000, 1000, day.toEpochDay(), "Mover", t0 - 5, t0 - 3, null))
        db.budgetDao().upsert(BudgetEntity("presu", categoryId, "MENSUAL", 20000, "EUR", false, t0 - 100, "Mes", day.toEpochDay(), null, 90, null, t0 - 2))
        db.budgetDao().upsertRules(listOf(BudgetCategoryEntity("presu", categoryId, true, null, t0 - 1)))

        publish()

        val remoteCategory = nameUuid("mipatrimonio:categorias:$categoryId")
        val apunte = server.rows("apuntes").values.single()
        assertEquals(nameUuid("mipatrimonio:apuntes:rec:regla1:2026-03-05"), apunte.getString("id"))
        assertEquals(remoteCategory, apunte.getString("categoria_id"))
        assertEquals(accountA, apunte.getString("cuenta_id"))
        assertEquals("movil", apunte.getString("editado_por"))
        assertEquals(LedgerMapper.iso(t0), apunte.getString("editado_en"))
        assertEquals(12.34, apunte.getDouble("importe"), 0.0)
        assertEquals("99999999-9999-9999-9999-999999999999", apunte.getString("perfil_id"))
        assertEquals(remoteCategory, server.rows("categorias").values.single().getString("id"))
        assertEquals(10.0, server.rows("transferencias").values.single().getDouble("importe_origen"), 0.0)
        val budget = server.rows("presupuestos").values.single()
        assertEquals(200.0, budget.getDouble("limite"), 0.0)
        val rule = server.rows("presupuesto_categorias").values.single()
        assertEquals(budget.getString("id"), rule.getString("presupuesto_id"))
        assertEquals(remoteCategory, rule.getString("categoria_id"))
        assertEquals(nameUuid("mipatrimonio:presupuesto_categorias:${budget.getString("id")}:$remoteCategory"), rule.getString("id"))
    }

    @Test fun `una fila cifrada alterada detiene toda la pagina sin avanzar el cursor`() = runBlocking {
        val key = ByteArray(32) { it.toByte() }
        val vault = FakeVault()
        vault.record.write(JSONObject().put("owner", server.userId).put("id", "m")
            .put("key", java.util.Base64.getEncoder().encodeToString(key)).toString())
        server.encryption = "activo"
        server.device = JSONObject().put("id", "m").put("estado", "autorizado")
        val client = server.client(vault)
        val codec = CloudCipher(key)
        val valid = codec.encrypt("categorias", remoteCategory(catFood, t0))
        val bad = codec.encrypt("categorias", remoteCategory(accountB, t0))
        bad.getJSONObject("cifrado").put("nombre", valid.getJSONObject("cifrado").getString("nombre"))
        server.seed("categorias", valid)
        server.seed("categorias", bad)
        val failure = runCatching { sync.pullLedgerTable(LedgerTable.CATEGORIAS, client) }.exceptionOrNull()
        assertTrue(failure is CloudAccessException)
        assertNull(db.syncDao().cursor("categorias"))
        assertNull(db.syncDao().categoryIncludingDeleted(catFood))
        server.seed("categorias", codec.encrypt("categorias", remoteCategory(accountB, t0)))
        sync.pullLedgerTable(LedgerTable.CATEGORIAS, client)
        assertNotNull(db.syncDao().cursor("categorias"))
        assertEquals("Web", db.syncDao().categoryIncludingDeleted(catFood)?.name)
    }

    @Test fun `reintento identico no duplica ni vuelve a enviar`() = runBlocking {
        db.categoryDao().upsert(category())
        db.transactionDao().upsert(txn("33333333-0000-0000-0000-000000000001"))
        publish()
        val sent = server.posts.size
        val snapshot = server.rows("apuntes").values.single().let { JSONObject(it.toString()).apply { remove("updated_at") }.toString() }

        publish()

        assertEquals(sent, server.posts.size)
        assertEquals(1, server.rows("apuntes").size)
        // Aunque el envío se repitiera (marcas perdidas), el servidor no cambia con un envío idéntico.
        db.syncDao().clearCursors()
        publish()
        assertEquals(1, server.rows("apuntes").size)
        assertEquals(snapshot, server.rows("apuntes").values.single().let { JSONObject(it.toString()).apply { remove("updated_at") }.toString() })
    }

    @Test fun `el orden guardado viaja en orden y se conserva al recibir una edicion posterior`() = runBlocking {
        db.categoryDao().upsert(category(updatedAt = t0 - 1))
        LedgerRepository(db) { t0 }.saveCategoryOrder(null, listOf(catFood))

        publish()

        val sent = server.rows("categorias").getValue(catFood)
        assertEquals(1, sent.getInt("orden"))
        assertEquals(LedgerMapper.iso(t0), sent.getString("editado_en"))

        server.seed("categorias", remoteCategory(catFood, t0 + 1).put("orden", 7))
        pull("categorias")

        assertEquals(7, LedgerRepository(db).categories.first().single { it.id == catFood }.sortOrder)
    }

    @Test fun `un cambio local se reenvia y lo recibido no se reenvia`() = runBlocking {
        db.categoryDao().upsert(category())
        db.transactionDao().upsert(txn("33333333-0000-0000-0000-000000000001"))
        publish()
        server.seed("apuntes", remoteTxn("33333333-0000-0000-0000-000000000002", t0 + 5_000))
        pull("categorias", "apuntes")
        val before = server.posts.size

        publish()
        assertEquals("lo recibido no genera envíos", before, server.posts.size)

        db.transactionDao().upsert(txn("33333333-0000-0000-0000-000000000001", updatedAt = t0 + 9_000).copy(description = "Editado"))
        publish()
        assertEquals(before + 1, server.posts.size)
        assertEquals("Editado", server.rows("apuntes").getValue("33333333-0000-0000-0000-000000000001").getString("descripcion"))
    }

    @Test fun `una edicion remota mas reciente sobrescribe y una mas antigua no pisa`() = runBlocking {
        val id = "33333333-0000-0000-0000-000000000001"
        db.categoryDao().upsert(category())
        db.transactionDao().upsert(txn(id, updatedAt = t0))
        server.seed("apuntes", remoteTxn(id, t0 + 1_000, amount = "9.99"))

        pull("categorias", "apuntes")
        assertEquals(999, db.transactionDao().getById(id)!!.amountMinor)
        assertEquals(t0 + 1_000, db.transactionDao().getById(id)!!.updatedAt)

        // Edición sin conexión más antigua que la remota: no pisa; y la local más reciente sí gana en el servidor.
        server.seed("apuntes", remoteTxn(id, t0 + 500, amount = "1.00"))
        pull("apuntes")
        assertEquals(999, db.transactionDao().getById(id)!!.amountMinor)
        db.transactionDao().upsert(txn(id, updatedAt = t0 + 2_000))
        publish()
        assertEquals(12.34, server.rows("apuntes").getValue(id).getDouble("importe"), 0.0)
    }

    @Test fun `un envio local mas antiguo que lo guardado en el servidor se descarta`() = runBlocking {
        val id = "33333333-0000-0000-0000-000000000001"
        db.categoryDao().upsert(category())
        db.transactionDao().upsert(txn(id, updatedAt = t0))
        server.seed("apuntes", remoteTxn(id, t0 + 1_000, amount = "9.99"))

        publish()

        assertEquals(9.99, server.rows("apuntes").getValue(id).getDouble("importe"), 0.0)
        pull("apuntes")
        assertEquals(999, db.transactionDao().getById(id)!!.amountMinor)
    }

    @Test fun `borrado remoto mas reciente marca la fila local`() = runBlocking {
        val id = "33333333-0000-0000-0000-000000000001"
        db.categoryDao().upsert(category())
        db.transactionDao().upsert(txn(id, updatedAt = t0))
        server.seed("apuntes", remoteTxn(id, t0 + 1_000, deletedAt = t0 + 1_000))

        pull("categorias", "apuntes")

        assertNull(db.transactionDao().getById(id))
        val marked = db.transactionDao().getByIdIncludingDeleted(id)!!
        assertEquals(t0 + 1_000, marked.deletedAt)
        assertEquals(t0 + 1_000, marked.updatedAt)
        val before = server.posts.count { it.first == "apuntes" }
        publish()
        assertEquals(before, server.posts.count { it.first == "apuntes" })
    }

    @Test fun `edicion local mas reciente gana a un borrado remoto mas antiguo`() = runBlocking {
        val id = "33333333-0000-0000-0000-000000000001"
        db.categoryDao().upsert(category())
        db.transactionDao().upsert(txn(id, updatedAt = t0 + 5_000))
        server.seed("apuntes", remoteTxn(id, t0 + 1_000, deletedAt = t0 + 1_000))

        pull("apuntes")
        assertNotNull(db.transactionDao().getById(id))
        publish()

        val remote = server.rows("apuntes").getValue(id)
        assertTrue(remote.isNull("deleted_at"))
        assertEquals(t0 + 5_000, java.time.Instant.parse(remote.getString("editado_en")).toEpochMilli())
    }

    @Test fun `un borrado local se envia y no se purga antes de enviarlo`() = runBlocking {
        val id = "33333333-0000-0000-0000-000000000001"
        db.categoryDao().upsert(category())
        db.transactionDao().upsert(txn(id, updatedAt = t0))
        publish()
        db.transactionDao().markDeleted(id, t0 + 3_000)

        publish()

        val remote = server.rows("apuntes").getValue(id)
        assertEquals(LedgerMapper.iso(t0 + 3_000), remote.getString("deleted_at"))
    }

    @Test fun `el fantasma con marcas sin enviar no se purga hasta enviarlas`() = runBlocking {
        val ghost = "fantasma"
        db.accountDao().upsert(
            com.mipatrimonio.app.data.db.AccountEntity(ghost, "null", "NULL", "null", 0, true, 1, 1, deletedAt = 5),
        )
        db.categoryDao().upsert(category())
        db.transactionDao().upsert(txn("33333333-0000-0000-0000-000000000009", account = ghost, deletedAt = 7, updatedAt = 7))

        assertEquals(0, sync.removeGhostAccounts())
        assertNotNull(db.transactionDao().getByIdIncludingDeleted("33333333-0000-0000-0000-000000000009"))

        publish()

        assertEquals(1, sync.removeGhostAccounts())
        assertNull(db.transactionDao().getByIdIncludingDeleted("33333333-0000-0000-0000-000000000009"))
        assertEquals("fila marcada enviada antes de purgar", 1, server.rows("apuntes").size)
    }

    @Test fun `una fila remota se reconoce por su id traducido y no se duplica`() = runBlocking {
        val localId = "rec:regla1:2026-03-05"
        db.categoryDao().upsert(category())
        db.transactionDao().upsert(txn(localId))
        publish()
        val remoteId = nameUuid("mipatrimonio:apuntes:$localId")
        server.seed("apuntes", remoteTxn(remoteId, t0 + 4_000, amount = "7.00"))

        pull("apuntes")

        assertEquals(1, db.syncDao().transactionIdsIncludingDeleted().size)
        assertEquals(700, db.transactionDao().getById(localId)!!.amountMinor)
    }

    @Test fun `un apunte cuya categoria llega despues espera sin perderse`() = runBlocking {
        val id = "33333333-0000-0000-0000-000000000001"
        val lateCategory = "44444444-4444-4444-4444-444444444444"
        server.seed("apuntes", remoteTxn(id, t0, category = lateCategory))
        pull("categorias", "apuntes")
        assertNull(db.transactionDao().getByIdIncludingDeleted(id))
        assertNotNull("el cursor pasa la fila en espera", db.syncDao().cursor("apuntes"))
        assertEquals(1, db.syncDao().cursorsWithPrefix("wait:apuntes:").size)

        server.seed("categorias", remoteCategory(lateCategory, t0))
        pull("categorias", "apuntes")

        assertEquals(lateCategory, db.transactionDao().getById(id)!!.categoryId)
        assertTrue(db.syncDao().cursorsWithPrefix("wait:apuntes:").isEmpty())
        assertEquals(0, progress().waiting)
    }

    @Test fun `un apunte cuya categoria se borro en el servidor antes de existir en local se aplica`() = runBlocking {
        val id = "33333333-0000-0000-0000-000000000001"
        server.seed("categorias", remoteCategory(catFood, t0, deletedAt = t0))
        server.seed("apuntes", remoteTxn(id, t0))

        pull("categorias", "apuntes")

        assertNotNull(db.transactionDao().getById(id))
        assertNotNull("la categoría borrada queda marcada", db.syncDao().categoryIncludingDeleted(catFood)!!.deletedAt)
        assertNotNull(db.syncDao().cursor("apuntes"))
        assertEquals(0, progress().waiting)
    }

    @Test fun `una dependencia que nunca existe no frena el cursor y la fila se cuenta`() = runBlocking {
        val id = "33333333-0000-0000-0000-000000000001"
        val other = "33333333-0000-0000-0000-000000000002"
        server.seed("apuntes", remoteTxn(id, t0, category = "44444444-4444-4444-4444-444444444444"))
        server.seed("categorias", remoteCategory(catFood, t0))
        server.seed("apuntes", remoteTxn(other, t0 + 1))

        pull("categorias", "apuntes")

        assertNotNull(db.transactionDao().getById(other))
        assertNotNull(db.syncDao().cursor("apuntes"))
        assertEquals(1, progress().waiting)
        pull("apuntes")
        assertEquals(1, progress().waiting)

        server.tables.getValue("apuntes").remove(id)
        pull("apuntes")
        assertEquals(0, progress().waiting)
        assertTrue(db.syncDao().cursorsWithPrefix("wait:apuntes:").isEmpty())
    }

    @Test fun `cinco rechazos tras una aceptada se guardan y el resto avanza en la siguiente vuelta`() = runBlocking {
        db.categoryDao().upsert(category())
        val ids = (1..210).map { "33333333-0000-0000-0000-%012d".format(it) }
        db.transactionDao().upsertAllForTest(ids.map { txn(it) })
        server.rejectedIds += ids.subList(1, 6)

        publish()

        assertEquals(195, server.rows("apuntes").size)
        assertEquals(200, db.syncDao().cursorsWithPrefix("env:apuntes:").size)
        publish()
        assertEquals(205, server.rows("apuntes").size)
        assertEquals("5 rechazos más el corte de la primera vuelta", 6, progress().errors)
    }

    @Test fun `la descarga pagina mas de mil filas`() = runBlocking {
        db.categoryDao().upsert(category())
        repeat(1_250) { index ->
            val id = UUID.nameUUIDFromBytes("p$index".toByteArray()).toString()
            // Tres de cada cuatro filas empatan en updated_at con la anterior (un lote del servidor).
            server.seed("apuntes", remoteTxn(id, t0 + 1_000 + index), sameTickAsPrevious = index % 4 != 0)
        }

        pull("apuntes")

        assertEquals(1_250, db.syncDao().transactionIdsIncludingDeleted().size)
        assertTrue("paginación por clave, sin offset", server.gets.none { it.contains("offset") })
        assertEquals(2, server.gets.size)
    }

    @Test fun `un corte a mitad de la primera subida se reanuda sin duplicar`() = runBlocking {
        db.categoryDao().upsert(category())
        db.transactionDao().upsertAllForTest((1..450).map { txn("33333333-0000-0000-0000-%012d".format(it)) })
        server.cutAtPost = 4 // categorías (1 envío) + dos lotes de apuntes y corte en el tercero

        try {
            publish()
            fail("Debía propagar el corte")
        } catch (_: SyncConnectionException) {}
        assertEquals(400, server.rows("apuntes").size)

        publish()

        assertEquals(450, server.rows("apuntes").size)
        val apuntePosts = server.posts.filter { it.first == "apuntes" }
        assertEquals(450, apuntePosts.sumOf { it.second })
    }

    @Test fun `una fila rechazada se cuenta, no hace fallar y no se reintenta hasta que cambie`() = runBlocking {
        db.categoryDao().upsert(category())
        db.transactionDao().upsertAllForTest((1..5).map { txn("33333333-0000-0000-0000-%012d".format(it)) })
        val bad = "33333333-0000-0000-0000-000000000003"
        server.rejectedIds += bad

        publish()

        assertEquals(4, server.rows("apuntes").size)
        assertFalse(server.rows("apuntes").containsKey(bad))
        assertEquals(1, progress().errors)
        assertTrue(progress().lastError!!.contains(bad))
        val posts = server.posts.size
        publish()
        assertEquals("no se reintenta en bucle", posts, server.posts.size)
        assertEquals("se sigue mostrando", 1, progress().errors)

        server.rejectedIds.clear()
        db.transactionDao().upsert(txn(bad, updatedAt = t0 + 100))
        publish()
        assertTrue(server.rows("apuntes").containsKey(bad))
    }

    @Test fun `una fila ilegible se cuenta y el cursor la pasa`() = runBlocking {
        db.categoryDao().upsert(category())
        val id = "33333333-0000-0000-0000-0000000000aa"
        server.seed("apuntes", remoteTxn(id, t0).put("tipo", "NO_EXISTE"))
        server.seed("apuntes", remoteTxn("33333333-0000-0000-0000-0000000000ab", t0 + 1))

        pull("apuntes")

        assertEquals(1, progress().errors)
        assertTrue(progress().lastError!!.contains(id))
        assertNotNull(db.transactionDao().getById("33333333-0000-0000-0000-0000000000ab"))
        pull("apuntes")
        assertEquals(1, progress().errors)
    }

    @Test fun `marcado local con la categoria movida se reenvia sin cambiar la hora de la marca`() = runBlocking {
        val id = "33333333-0000-0000-0000-000000000001"
        val target = "55555555-5555-5555-5555-555555555555"
        db.categoryDao().upsertAll(listOf(category(), category(target)))
        db.transactionDao().upsert(txn(id, updatedAt = t0, deletedAt = t0))
        publish()

        db.transactionDao().moveCategories(listOf(catFood), target, t0 + 9_000)
        publish()

        val remote = server.rows("apuntes").getValue(id)
        assertEquals(target, remote.getString("categoria_id"))
        assertEquals("la fila marcada conserva la hora de su borrado", t0, db.transactionDao().getByIdIncludingDeleted(id)!!.updatedAt)
    }

    @Test fun `presupuesto y regla llegan en orden y la regla espera a su categoria`() = runBlocking {
        val budgetId = "66666666-6666-6666-6666-666666666666"
        val budget = JSONObject().put("id", budgetId).put("categoria_id", JSONObject.NULL).put("periodo", "MENSUAL")
            .put("limite", java.math.BigDecimal("150.00")).put("moneda", "EUR").put("archivado", false).put("nombre", "Web")
            .put("fecha_inicio", "2026-03-01").put("fecha_fin", JSONObject.NULL).put("umbral_alerta_porcentaje", 80)
            .put("created_at", LedgerMapper.iso(t0)).put("deleted_at", JSONObject.NULL)
            .put("editado_en", LedgerMapper.iso(t0)).put("editado_por", "web")
        val rule = JSONObject().put("id", UUID.randomUUID().toString()).put("presupuesto_id", budgetId).put("categoria_id", catFood)
            .put("incluye_subcategorias", true).put("deleted_at", JSONObject.NULL)
            .put("editado_en", LedgerMapper.iso(t0)).put("editado_por", "web")
        server.seed("presupuestos", budget)
        server.seed("presupuesto_categorias", rule)
        pull("categorias", "presupuestos", "presupuesto_categorias")
        assertEquals(15000, db.budgetDao().getById(budgetId)!!.limitMinor)
        assertTrue(db.budgetDao().getRulesForBudget(budgetId).isEmpty())

        server.seed("categorias", remoteCategory(catFood, t0))
        pull("categorias", "presupuesto_categorias")

        assertEquals(listOf(catFood), db.budgetDao().getRulesForBudget(budgetId).map { it.categoryId })
    }

    /** Las filas son las que envía la web al crear (T-156, `test_forma_exacta_de_las_filas`); si cambian allí, cambian aquí. */
    @Test fun `lo que crea la web se lee entero y al editarlo en el movil vuelve con los mismos ids`() = runBlocking {
        val id = "a0000000-0000-4000-8000-000000000001"
        val ruleId = "4c08407e-9e11-3280-a46f-4a8f332dea71"
        val common = """"deleted_at":null,"editado_en":"2026-03-05T09:38:17.287551+00:00","editado_por":"web""""
        server.seed("categorias", remoteCategory(catFood, t0))
        server.seed("categorias", JSONObject("""{"id":"$id","nombre":"Mascotas","padre_id":"$catFood","color_argb":4278190335,
            "archivada":false,"orden":0,"icono":"pets","tipo_inversion":null,"perfil_id":"$profile",$common}"""))
        server.seed("presupuesto_categorias", JSONObject("""{"id":"$ruleId","presupuesto_id":"$id","categoria_id":"$id",
            "incluye_subcategorias":true,$common}"""))
        server.seed("presupuestos", JSONObject("""{"id":"$id","categoria_id":null,"periodo":"MENSUAL","limite":250.50,"moneda":"EUR",
            "archivado":false,"nombre":"Comida","fecha_inicio":"2026-03-01","fecha_fin":null,"umbral_alerta_porcentaje":80,
            "created_at":"2026-03-05T09:38:17.293552+00:00","perfil_id":"$profile",$common}"""))
        pull("categorias", "presupuestos", "presupuesto_categorias")

        val category = db.categoryDao().getById(id)!!
        assertEquals(listOf("Mascotas", catFood, 4278190335L, "pets"), listOf(category.name, category.parentId, category.colorArgb, category.icon))
        val ledger = LedgerRepository(db) { java.time.Instant.parse("2026-03-06T10:00:00Z").toEpochMilli() }
        val budget = ledger.budgets.first().single()
        assertEquals(listOf("Comida", 250_50L, LocalDate.of(2026, 3, 1), 80), listOf(budget.name, budget.limitMinor, budget.startDate, budget.alertThresholdPct))
        assertEquals(listOf(id to true), budget.categoryRules.map { it.categoryId to it.includeSubcategories })

        ledger.saveBudget(budget.copy(limitMinor = 300_00, categoryRules = emptyList()))
        publish()

        assertEquals(300.0, server.rows("presupuestos").getValue(id).getDouble("limite"), 0.0)
        assertEquals(setOf(ruleId), server.rows("presupuesto_categorias").keys)
        assertFalse(server.rows("presupuesto_categorias").getValue(ruleId).isNull("deleted_at"))
    }

    @Test fun `la categoria de inversion repetida no rompe la descarga`() = runBlocking {
        db.categoryDao().upsert(category("local-compra", kind = "COMPRA"))
        server.seed("categorias", remoteCategory(catFood, t0 + 100).put("tipo_inversion", "COMPRA"))

        pull("categorias")

        assertEquals("Web", db.syncDao().categoryIncludingDeleted(catFood)!!.name)
        assertNull(db.syncDao().categoryIncludingDeleted(catFood)!!.investmentKind)
    }

    private suspend fun fullSync(): SyncRepository {
        settingsRule.repository.setSyncConfiguration("https://proyecto.supabase.co", "sb_publishable_test")
        return SyncRepository(db, settingsRule.repository, LedgerRepository(db) { t0 }, { _, _ -> server.client() }, clock = { t0 }, today = { day })
    }
    private fun ledgerEvents() = server.events.filter { it.substringAfter(' ') in LedgerTable.entries.map(LedgerTable::remote) }

    @Test fun `la puerta apagada no envia ni recibe`() = runBlocking {
        settingsRule.repository.setSyncLedgerEnabled(false)
        db.categoryDao().upsert(category())
        server.seed("categorias", remoteCategory("44444444-4444-4444-4444-444444444444", t0))

        fullSync().synchronize()

        assertTrue(ledgerEvents().isEmpty())
        assertNull(db.syncDao().categoryIncludingDeleted("44444444-4444-4444-4444-444444444444"))
        try { sync.pullTable("apuntes", server.client()); fail("pullTable debe rechazar las tablas del libro") } catch (_: IllegalArgumentException) {}
    }

    @Test fun `cerrar sesion apaga la puerta y otro usuario no recibe ni envia`() = runBlocking {
        val repo = fullSync()
        db.categoryDao().upsert(category())
        assertTrue(settingsRule.repository.settings.first().syncLedgerEnabled)

        repo.signOut()

        assertFalse(settingsRule.repository.settings.first().syncLedgerEnabled)
        server.events.clear()
        fullSync().synchronize()
        assertTrue(ledgerEvents().isEmpty())
    }

    @Test fun `restaurar una copia apaga la puerta`() = runBlocking {
        val backup = com.mipatrimonio.app.data.backup.BackupRepository(db, settingsRule.repository, "prueba", clock = { t0 })
        assertTrue(settingsRule.repository.settings.first().syncLedgerEnabled)

        backup.restore(backup.export())

        assertFalse(settingsRule.repository.settings.first().syncLedgerEnabled)
    }

    @Test fun `encendida recibe todo antes de enviar y un fallo del libro no rompe la sincronizacion`() = runBlocking {
        settingsRule.repository.setSyncConfiguration("https://proyecto.supabase.co", "sb_publishable_test")
        val full = SyncRepository(db, settingsRule.repository, LedgerRepository(db) { t0 }, { _, _ -> server.client() }, clock = { t0 }, today = { day })
        db.categoryDao().upsert(category())
        db.transactionDao().upsertAllForTest((1..6).map { txn("33333333-0000-0000-0000-%012d".format(it)) })
        server.seed("categorias", remoteCategory("44444444-4444-4444-4444-444444444444", t0))

        full.synchronize()

        val ledger = server.events.filter { it.substringAfter(' ') in LedgerTable.entries.map(LedgerTable::remote) }
        assertTrue(ledger.indexOfLast { it.startsWith("GET") } < ledger.indexOfFirst { it.startsWith("POST") })
        assertEquals(6, server.rows("apuntes").size)
        assertNotNull(db.syncDao().categoryIncludingDeleted("44444444-4444-4444-4444-444444444444"))

        // Tablas sin crear al recibir: fallo de «recepción», no se envía nada y la vuelta termina.
        server.tables.getValue("apuntes").clear()
        server.getMissing = true
        db.syncDao().clearCursors()
        server.posts.clear()
        settingsRule.repository.setSyncLastSuccessAt(0)
        full.synchronize()
        assertTrue(settingsRule.repository.settings.first().syncLastSuccessAt != 0L)
        assertTrue(full.ledgerProgress.first().lastError!!.contains("recepción"))
        assertTrue(server.posts.isEmpty())

        // Tablas sin crear al enviar: fallo de «envío» y sin marcas de rechazo.
        server.getMissing = false
        server.postMissing = true
        full.synchronize()
        val shown = full.ledgerProgress.first()
        assertTrue(shown.errors > 0)
        assertTrue(shown.lastError!!.contains("envío"))
        assertEquals(LedgerPhase.IDLE, shown.phase)
        assertTrue("un fallo del servicio no deja marcas de rechazo", db.syncDao().cursorsWithPrefix("env:apuntes:").isEmpty())
    }

    @Test fun `una instalacion nueva con categorias en el servidor deja que prevalezca el servidor`() = runBlocking {
        LedgerRepository(db) { t0 }.seedDefaultCategoriesIfEmpty()
        val seeded = db.categoryDao().getAllLive().first()
        val remoteId = LedgerIds.remote(LedgerTable.CATEGORIAS, seeded.id)
        server.seed("categorias", remoteCategory(remoteId, 1_000L).put("nombre", "Del servidor"))

        pull("categorias")

        assertEquals("Del servidor", db.syncDao().categoryIncludingDeleted(seeded.id)!!.name)
        assertEquals(0L, db.categoryDao().getAllLive().first { it.id != seeded.id }.updatedAt)
    }

    @Test fun `el borrado remoto del padre no baja la hora de un hijo editado despues`() = runBlocking {
        val parent = "33333333-0000-0000-0000-000000000001"
        val child = "33333333-0000-0000-0000-000000000002"
        db.categoryDao().upsert(category())
        db.transactionDao().upsert(txn(parent, updatedAt = t0))
        db.transactionDao().upsert(txn(child, updatedAt = t0 + 9_000).copy(groupParentId = parent))
        server.seed("apuntes", remoteTxn(parent, t0 + 1_000, deletedAt = t0 + 1_000))

        pull("apuntes")

        val kept = db.transactionDao().getById(child)!!
        assertNull(kept.groupParentId)
        assertEquals(t0 + 9_000, kept.updatedAt)
    }

    @Test fun `si ninguna fila de la tabla entra el rechazo es del servicio y no se marca`() = runBlocking {
        db.categoryDao().upsert(category())
        val ids = (1..2).map { "33333333-0000-0000-0000-%012d".format(it) }
        db.transactionDao().upsertAllForTest(ids.map { txn(it) })
        server.rejectedIds += ids

        publish()
        assertEquals(2, progress().errors)
        assertTrue(db.syncDao().cursorsWithPrefix("env:apuntes:").isEmpty())
        val posts = server.posts.count { it.first == "apuntes" }
        publish()

        assertTrue("se vuelve a intentar", server.posts.count { it.first == "apuntes" } > posts)
    }

    @Test fun `cinco rechazos seguidos cortan solo esa tabla`() = runBlocking {
        db.categoryDao().upsert(category())
        val ids = (1..8).map { "33333333-0000-0000-0000-%012d".format(it) }
        db.transactionDao().upsertAllForTest(ids.map { txn(it) })
        server.rejectedIds += ids
        db.transferDao().upsert(TransferEntity("t1", accountA, accountB, 1000, 1000, day.toEpochDay(), "Mover", t0, t0, null))

        publish()

        assertEquals("las demás tablas siguen", 1, server.rows("transferencias").size)
        assertTrue(server.rows("apuntes").isEmpty())
        assertTrue(db.syncDao().cursorsWithPrefix("env:apuntes:").isEmpty())
        assertTrue(progress().lastError!!.contains("apuntes"))
    }

    @Test fun `recrear una categoria sembrada que estaba marcada usa la hora actual`() = runBlocking {
        val repo = LedgerRepository(db) { t0 }
        repo.seedDefaultCategoriesIfEmpty()
        repo.ensureInvestmentCategories()
        val all = db.categoryDao().getAllLive()
        val root = all.first { it.parentId == null && all.any { child -> child.investmentKind != null && child.parentId == it.id } }
        db.categoryDao().markDeleted(all.filter { it.id == root.id || it.parentId == root.id }.map { it.id }, 500)

        repo.ensureInvestmentCategories()

        val back = db.syncDao().categoryIncludingDeleted(root.id)!!
        assertNull(back.deletedAt)
        assertEquals(t0, back.updatedAt)
    }

    @Test fun `un editado_en con microsegundos se redondea hacia arriba y un cambio local sin cambio de hora entra`() = runBlocking {
        val id = "33333333-0000-0000-0000-000000000001"
        db.categoryDao().upsert(category())
        val fmt = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSSSSxxx")
        val exact = fmt.format(java.time.Instant.ofEpochMilli(t0 + 1_000).atOffset(java.time.ZoneOffset.UTC)).replace("000+00:00", "456+00:00")
        server.seed("apuntes", remoteTxn(id, t0 + 1_000).put("editado_en", exact))
        pull("categorias", "apuntes")
        val received = db.transactionDao().getById(id)!!
        assertEquals(t0 + 1_001, received.updatedAt)
        val posts = server.posts.count { it.first == "apuntes" }
        publish()
        assertEquals("lo recién recibido no se reenvía", posts, server.posts.count { it.first == "apuntes" })

        // Cambio local sin cambio de hora (como soltar un hijo o mover la categoría de una fila marcada).
        db.transactionDao().upsert(received.copy(description = "cambio local"))
        publish()
        assertEquals("cambio local", server.rows("apuntes").getValue(id).getString("descripcion"))

        // Y también tras perder los cursores.
        db.syncDao().clearCursors()
        db.transactionDao().upsert(received.copy(description = "otro cambio"))
        publish()
        assertEquals("otro cambio", server.rows("apuntes").getValue(id).getString("descripcion"))
    }

    @Test fun `una fila en espera se cuenta, tambien una regla sin presupuesto`() = runBlocking {
        val lateCategory = "44444444-4444-4444-4444-444444444444"
        server.seed("apuntes", remoteTxn("33333333-0000-0000-0000-000000000001", t0, category = lateCategory))
        val rule = JSONObject().put("id", UUID.randomUUID().toString()).put("presupuesto_id", "77777777-7777-7777-7777-777777777777")
            .put("categoria_id", catFood).put("incluye_subcategorias", false).put("deleted_at", JSONObject.NULL)
            .put("editado_en", LedgerMapper.iso(t0)).put("editado_por", "web")
        server.seed("presupuesto_categorias", rule)
        db.categoryDao().upsert(category())

        pull("categorias", "presupuestos", "presupuesto_categorias", "apuntes")

        assertEquals(2, progress().waiting)
        assertNotNull(db.syncDao().cursor("presupuesto_categorias"))
    }

    @Test fun `un tipo de inversion desconocido no descarta la categoria`() = runBlocking {
        server.seed("categorias", remoteCategory(catFood, t0).put("tipo_inversion", "NUEVO_TIPO"))

        pull("categorias")

        val saved = db.syncDao().categoryIncludingDeleted(catFood)!!
        assertEquals("Web", saved.name)
        assertNull(saved.investmentKind)
    }

    @Test fun `una fila ilegible queda registrada tras reiniciar y se limpia al leerse`() = runBlocking {
        db.categoryDao().upsert(category())
        val id = "33333333-0000-0000-0000-0000000000aa"
        server.seed("apuntes", remoteTxn(id, t0).put("tipo", "NO_EXISTE"))
        pull("apuntes")
        assertEquals(1, db.syncDao().cursorsWithPrefix("prob:apuntes:").size)

        // «Reinicio»: otro SyncRepository sobre la misma base, que empieza una vuelta.
        val restarted = fullSync()
        restarted.synchronize()
        assertEquals(1, restarted.ledgerProgress.first().errors)

        server.seed("apuntes", remoteTxn(id, t0 + 10))
        pull("apuntes")
        assertTrue(db.syncDao().cursorsWithPrefix("prob:apuntes:").isEmpty())
    }

    @Test fun `un corte de red durante la vuelta no deja el progreso en marcha`() = runBlocking {
        val full = fullSync()
        db.categoryDao().upsert(category())
        db.transactionDao().upsertAllForTest((1..3).map { txn("33333333-0000-0000-0000-%012d".format(it)) })
        server.cutAtPost = 2

        try { full.synchronize(); fail("Debía propagar el corte") } catch (_: SyncConnectionException) {}

        assertEquals(LedgerPhase.IDLE, full.ledgerProgress.first().phase)
    }

    private suspend fun com.mipatrimonio.app.data.db.TransactionDao.upsertAllForTest(rows: List<TransactionEntity>) =
        rows.forEach { upsert(it) }
}
