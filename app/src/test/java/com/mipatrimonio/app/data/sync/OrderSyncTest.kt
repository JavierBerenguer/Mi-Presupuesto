package com.mipatrimonio.app.data.sync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.db.CategoryEntity
import com.mipatrimonio.app.data.db.NotificationRuleEntity
import com.mipatrimonio.app.data.db.NotificationStructureEntity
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
class OrderSyncTest {
    @get:Rule val settingsRule = SettingsStoreRule()
    private lateinit var db: AppDatabase
    private lateinit var sync: SyncRepository
    private val serverNow = java.time.Instant.parse("2027-01-02T12:00:00Z")
    private val server = FakeSupabase(serverNow)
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
        sync = SyncRepository(db, settingsRule.repository, ledger, { _, _ -> error("No se usa") }, clock = { now }, today = { today })
        settingsRule.repository.setSyncProfile(profile)
        settingsRule.repository.setSyncLedgerEnabled(true)
        ledger.saveAccount(Account(accountA, "A", AccountType.CORRIENTE, "EUR", 0, false, 1))
        ledger.saveAccount(Account(accountB, "B", AccountType.CORRIENTE, "EUR", 0, false, 1))
    }

    @After fun tearDown() = db.close()

    private suspend fun publish() = sync.publishLedgerNow(server.client())
    private suspend fun pullOrders() = sync.pullLedgerTable(LedgerTable.ORDENES, server.client())
    private fun nameUuid(text: String) = UUID.nameUUIDFromBytes(text.toByteArray(Charsets.UTF_8)).toString()
    private suspend fun progress() = sync.ledgerProgress.first()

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
            pullOrders()
            assertEquals(1, progress().waiting)
            assertEquals(3, progress().errors)
            ledger.saveAccount(Account(account, account, AccountType.CORRIENTE, "EUR", 0, false, 1))
        }
        pullOrders()
        assertEquals(1, progress().waiting)
        db.categoryDao().upsert(food)
        pullOrders()
        assertEquals(0, progress().waiting)
        assertEquals(listOf(expected), db.recurringRuleDao().getAllForBackup())
    }

    @Test fun `un 404 de ordenes conserva la subida pendiente hasta que exista la tabla`() = runBlocking {
        val local = order(RecurringKind.TRANSFERENCIA)
        db.recurringRuleDao().upsert(local)
        server.getMissing = true
        pullOrders()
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
        pullOrders()
    }

    @Test fun `borrar el 30 de diciembre desde la web conserva el 29 y retira el 1 de enero al recibir el dia 2`() = runBlocking {
        val recurring = RecurringRepository(db, { now }, { today })
        val original = dailyOrder()
        receiveOrder(original)
        assertEquals(4, recurring.resumePending().movementsCreated)
        assertEquals(0, recurring.resumePending().movementsCreated)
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
        recurring.resumePending()
        assertEquals(original.updatedAt, recurring.getRule(original.id)?.updatedAt)
        publish()
        assertEquals("web", server.rows(orders).getValue(original.id).getString("editado_por"))
        pullOrders()
        assertEquals(3, recurring.resumePending().movementsCreated)
        assertEquals(listOf(100L, 200L, 200L, 200L), db.transactionDao().getAllLive().sortedBy { it.epochDay }.map { it.amountMinor })
        assertEquals(0, recurring.resumePending().movementsCreated)
    }

    @Test fun `el redondeo de microsegundos no desplaza la edicion al dia siguiente`() = runBlocking {
        val original = dailyOrder()
        val recurring = RecurringRepository(db, { now }, { today })
        receiveOrder(original)
        recurring.resumePending()
        val midnight = cutoff.plusDays(1).atStartOfDay(zone).toInstant()
        val row = LedgerMapper.order(original.copy(amountMinor = 250), env).json
            .put("editado_por", "web").put("editado_en", midnight.minusNanos(1000).toString())
        server.seed(orders, row)
        pullOrders()
        val received = requireNotNull(recurring.getRule(original.id))
        assertEquals(midnight.toEpochMilli(), received.updatedAt)
        assertEquals(cutoff.minusDays(1), received.lastGeneratedDate)
        assertEquals(1, db.transactionDao().getAllLive().size)
    }

    @Test fun `editar y archivar en web retrocede la marca una vez y reactivar la conserva`() = runBlocking {
        val recurring = RecurringRepository(db, { now }, { today })
        val original = dailyOrder()
        receiveOrder(original)
        recurring.resumePending()
        val archived = original.copy(description = "Cambio", updatedAt = edit, archived = true)
        receiveOrder(archived)
        assertEquals(1, db.transactionDao().getAllLive().size)
        assertEquals(0, recurring.resumePending().movementsCreated)
        receiveOrder(archived.copy(archived = false, updatedAt = edit + 1))
        assertEquals(cutoff.minusDays(1), recurring.getRule(original.id)?.lastGeneratedDate)
        assertEquals(3, recurring.resumePending().movementsCreated)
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

    @Test fun `el movil confirma cada edicion web una sola vez y acepta la siguiente`() = runBlocking {
        val original = dailyOrder()
        db.recurringRuleDao().upsert(original)
        publish()
        server.posts.clear()
        for ((index, time) in listOf(edit, serverNow.toEpochMilli() + 1).withIndex()) {
            val changed = original.copy(description = "Cuota $index", updatedAt = time)
            receiveOrder(changed)
            assertEquals(changed.description, db.recurringRuleDao().getById(original.id)?.description)
            publish()
            assertEquals("movil", server.rows(orders).getValue(original.id).getString("editado_por"))
            repeat(2) {
                pullOrders()
                publish()
            }
            assertEquals(index + 1, server.posts.count { it.first == orders })
        }
    }

    private fun generatedId(rule: RecurringRuleEntity, date: LocalDate, remote: Boolean): String {
        val id = RecurringRepository.generatedId(rule.id, date)
        return if (remote) LedgerIds.remote(LedgerTable.APUNTES, id) else id
    }

    private fun generated(rule: RecurringRuleEntity, date: LocalDate, remote: Boolean) = TransactionEntity(
        generatedId(rule, date, remote), "GASTO", 100, "EUR", date.toEpochDay(), accountA,
        null, "Anterior", "", "", "RECURRENTE", t0, t0,
    )

    private val food = CategoryEntity(catFood, "Comida", "GASTO", null, 0xFF112233L, false, 3, "icono", null, null, t0)

    @Test fun `tras restaurar la nube gana a lo regenerado sin marca y el cambio manual sube`() = runBlocking {
        val order = dailyOrder()
        val transferOrder = order.copy(id = nameUuid("transferencia"), kind = "TRANSFERENCIA", destinationAccountId = accountB)
        db.recurringRuleDao().upsert(order)
        db.recurringRuleDao().upsert(transferOrder)
        val tx = generated(order, cutoff, false).copy(createdAt = now, updatedAt = now)
        val manual = generated(order, cutoff.plusDays(1), false).copy(description = "Manual", updatedAt = now)
        db.transactionDao().upsert(tx)
        db.transactionDao().upsert(manual)
        val transferId = RecurringRepository.generatedId(transferOrder.id, cutoff)
        val transfer = TransferEntity(transferId, accountA, accountB, 100, 100, cutoff.toEpochDay(), "Local", now, now, null)
        db.transferDao().upsert(transfer)
        for (local in listOf(tx, manual)) {
            val remote = local.copy(description = "Web", createdAt = t0, updatedAt = edit)
            server.seed("apuntes", LedgerMapper.transaction(remote, env).json)
        }
        val deleted = transfer.copy(createdAt = t0, updatedAt = edit, deletedAt = edit)
        server.seed("transferencias", LedgerMapper.transfer(deleted, env).json)
        sync.pullLedgerTable(LedgerTable.APUNTES, server.client())
        sync.pullLedgerTable(LedgerTable.TRANSFERENCIAS, server.client())
        assertEquals("Web", db.transactionDao().getById(tx.id)?.description)
        assertEquals(edit, db.transferDao().getByIdIncludingDeleted(transferId)?.deletedAt)
        publish()
        val rows = server.rows("apuntes")
        assertEquals("Manual", rows.getValue(env.id(LedgerTable.APUNTES, manual.id)).getString("descripcion"))
        assertEquals("Web", rows.getValue(env.id(LedgerTable.APUNTES, tx.id)).getString("descripcion"))
        assertTrue(server.posts.none { it.first == "transferencias" })
    }

    @Test fun `lo regenerado al cambiar la orden sin sesion conserva el importe nuevo`() = keepsRegenerated(200) { recurring, order ->
        publish()
        db.syncDao().clearCursors()
        recurring.saveRule(order.copy(amountMinor = 200).toDomain())
    }

    @Test fun `lo regenerado al reactivar la orden sin sesion no se borra`() = keepsRegenerated(100) { recurring, order ->
        recurring.setArchived(order.id, true)
        publish()
        db.syncDao().clearCursors()
        recurring.setArchived(order.id, false)
    }

    @Test fun `un corte tras enviar no devuelve el importe antiguo si se cambia la orden`() = keepsRegenerated(200) { recurring, order ->
        server.disconnectAfterWrite = true
        assertTrue(runCatching { publish() }.isFailure)
        recurring.saveRule(order.copy(amountMinor = 200).toDomain())
    }

    /** Genera la orden, la deja como diga [change] y sincroniza: desde hoy vale lo regenerado, aquí y en la nube. */
    private fun keepsRegenerated(amount: Long, change: suspend (RecurringRepository, RecurringRuleEntity) -> Unit) = runBlocking {
        for (kind in listOf(RecurringKind.GASTO, RecurringKind.TRANSFERENCIA)) {
            var time = edit
            val recurring = RecurringRepository(db, { time++ }, { today })
            val order = dailyOrder().copy(
                id = nameUuid("cambia $kind"), kind = kind.name, endEpochDay = today.plusDays(1).toEpochDay(),
                destinationAccountId = accountB.takeIf { kind == RecurringKind.TRANSFERENCIA },
            )
            db.recurringRuleDao().upsert(order)
            assertEquals(6, recurring.resumePending().movementsCreated)
            change(recurring, order)
            assertEquals(2, recurring.resumePending().movementsCreated)
            for (table in LedgerTable.entries) sync.pullLedgerTable(table, server.client())
            publish()
            val expected = List(4) { 100L } + List(2) { amount }
            val transfer = kind == RecurringKind.TRANSFERENCIA
            assertEquals(expected, if (transfer) db.transferDao().getAllLive().sortedBy { it.epochDay }.map { it.fromAmountMinor }
                else db.transactionDao().getAllLive().sortedBy { it.epochDay }.map { it.amountMinor })
            val rows = server.rows(if (transfer) "transferencias" else "apuntes").values.filter { it.isNull("deleted_at") }
            assertEquals(expected, rows.sortedBy { it.getString("fecha") }
                .map { it.getString(if (transfer) "importe_origen" else "importe").toBigDecimal().movePointRight(2).toLong() })
        }
    }

    @Test fun `al borrar la categoria en web los avisos pierden sus dos referencias`() = runBlocking {
        db.categoryDao().upsert(food)
        val dao = db.notificationDao()
        val structure = NotificationStructureEntity("s", "pkg", "Pago", "{}", "GASTO", null, null, catFood, true, t0, t0)
        val rule = NotificationRuleEntity("r", "s", "ana", "Ana", null, null, catFood, true, t0, t0)
        dao.upsertStructure(structure)
        dao.upsertRule(rule)
        server.seed("categorias", LedgerMapper.category(food.copy(deletedAt = edit, updatedAt = edit), env).json)
        sync.pullLedgerTable(LedgerTable.CATEGORIAS, server.client())
        assertNull(db.categoryDao().getById(catFood))
        assertEquals(structure.copy(defaultCategoryId = null), dao.getStructure("s"))
        assertEquals(rule.copy(categoryId = null), dao.getRule("r"))
    }

    @Test fun `cambiar solo la categoria web conserva grupos correcciones e historial`() = runBlocking {
        val target = nameUuid("destino")
        db.categoryDao().upsertAll(listOf(food, food.copy(id = target, name = "Otros")))
        val original = dailyOrder().copy(categoryId = catFood, endEpochDay = null, lastGeneratedEpochDay = today.plusDays(2).toEpochDay())
        db.recurringRuleDao().upsert(original)
        val past = generated(original, today.minusDays(1), false).copy(categoryId = catFood)
        val parent = generated(original, today, false).copy(categoryId = catFood, amountMinor = 321)
        val child = generated(original, today.plusDays(1), true).copy(categoryId = catFood, groupParentId = parent.id)
        val corrected = generated(original, today.plusDays(2), false)
        val dao = db.transactionDao()
        listOf(past, parent, child, corrected).forEach { dao.upsert(it) }
        val changed = original.copy(categoryId = target, updatedAt = edit)
        receiveOrder(changed)
        assertEquals(changed, db.recurringRuleDao().getById(original.id))
        assertEquals(past, dao.getById(past.id))
        assertEquals(parent.copy(categoryId = target, updatedAt = now), dao.getById(parent.id))
        assertEquals(child.copy(categoryId = target, updatedAt = now), dao.getById(child.id))
        assertEquals(corrected, dao.getById(corrected.id))
    }

    @Test fun `quitar la categoria de una transferencia web mantiene su importe corregido`() = runBlocking {
        db.categoryDao().upsert(food)
        val original = dailyOrder().copy(kind = "TRANSFERENCIA", destinationAccountId = accountB, categoryId = catFood,
            endEpochDay = null, lastGeneratedEpochDay = today.toEpochDay())
        db.recurringRuleDao().upsert(original)
        val id = LedgerIds.remote(LedgerTable.TRANSFERENCIAS, RecurringRepository.generatedId(original.id, today))
        val transfer = TransferEntity(id, accountA, accountB, 555, 555, today.toEpochDay(), "Corregida", t0, t0, catFood)
        db.transferDao().upsert(transfer)
        receiveOrder(original.copy(categoryId = null, updatedAt = edit))
        assertEquals(transfer.copy(categoryId = null, updatedAt = now), db.transferDao().getById(id))
    }

    @Test fun `tras reinstalar se retiran los UUID afectados por una edicion o archivo web`() = runBlocking {
        val recurring = RecurringRepository(db, { now }, { today })
        for (archived in listOf(false, true)) {
            val order = dailyOrder().copy(
                id = nameUuid("web-$archived"), updatedAt = edit, archived = archived, amountMinor = 200,
                lastGeneratedEpochDay = cutoff.toEpochDay(),
            )
            val before = generated(order, cutoff.minusDays(1), true)
            val affected = generated(order, cutoff, true)
            db.transactionDao().upsert(before)
            db.transactionDao().upsert(affected)
            receiveOrder(order)
            assertEquals(before, db.transactionDao().getById(before.id))
            assertNull(db.transactionDao().getById(affected.id))
            assertEquals(cutoff.minusDays(1), recurring.getRule(order.id)?.lastGeneratedDate)
            assertEquals(if (archived) 0 else 3, recurring.resumePending().movementsCreated)
            assertEquals(if (archived) null else 200L, db.transactionDao().getById(affected.id)?.amountMinor)
        }
    }

    @Test fun `sin generacion desde la edicion se conserva la marca web al reinstalar`() = runBlocking {
        for (mark in listOf(null, cutoff.minusDays(2).toEpochDay())) {
            val order = dailyOrder().copy(id = nameUuid("marca-$mark"), updatedAt = edit, lastGeneratedEpochDay = mark)
            receiveOrder(order)
            assertEquals(order, db.recurringRuleDao().getById(order.id))
        }
    }

    @Test fun `otro movil conserva lo enviado y retira ambos tipos de id sin enviar`() = runBlocking {
        val order = dailyOrder().copy(lastGeneratedEpochDay = today.toEpochDay())
        db.recurringRuleDao().upsert(order)
        val sent = generated(order, cutoff, true)
        db.transactionDao().upsert(sent)
        publish()
        val pending = listOf(generated(order, cutoff.plusDays(1), false), generated(order, cutoff.plusDays(2), true))
        pending.forEach { db.transactionDao().upsert(it) }
        receiveOrder(order.copy(updatedAt = edit, amountMinor = 500), "movil")
        assertEquals(listOf(sent), db.transactionDao().getAllLive())
        assertEquals(cutoff.toEpochDay(), db.recurringRuleDao().getById(order.id)?.lastGeneratedEpochDay)
        assertEquals(2, RecurringRepository(db, { now }, { today }).resumePending().movementsCreated)
        pending.forEach { assertEquals(500L, db.transactionDao().getById(it.id)?.amountMinor) }
    }

    @Test fun `una edicion movil respeta la marca remota anterior al primer retiro y el borrado retira incluso lo enviado`() = runBlocking {
        val order = dailyOrder().copy(kind = "TRANSFERENCIA", destinationAccountId = accountB)
        db.recurringRuleDao().upsert(order)
        val recurring = RecurringRepository(db, { now }, { today })
        recurring.resumePending()
        publish()
        val date = cutoff.plusDays(2)
        val id = RecurringRepository.generatedId(order.id, date)
        db.syncDao().deleteCursor(LedgerTable.TRANSFERENCIAS.markPrefix + id)
        val change = order.copy(updatedAt = edit, description = "Cambio", lastGeneratedEpochDay = cutoff.toEpochDay())
        receiveOrder(change, "movil")
        assertNull(db.transferDao().getById(id))
        assertEquals(3, db.transferDao().getAllLive().size)
        assertEquals(cutoff, recurring.getRule(order.id)?.lastGeneratedDate)
        receiveOrder(change.copy(updatedAt = edit + 1, deletedAt = edit + 1), "movil")
        assertEquals(cutoff.minusDays(1).toEpochDay(), db.transferDao().getAllLive().single().epochDay)
        assertNull(recurring.getRule(order.id))
    }

    @Test fun `una orden borrada sin cuenta local se ignora`() = runBlocking {
        val deleted = dailyOrder().copy(accountId = nameUuid("ausente"), updatedAt = edit, deletedAt = edit)
        val receiver = LedgerSync(db, settingsRule.repository) { now }
        val result = receiver.apply(LedgerTable.ORDENES, LedgerMapper.order(deleted, env).json, LedgerPull(db, env))
        assertEquals(LedgerApply.IGNORED, result)
        assertTrue(db.recurringRuleDao().getAllForBackup().isEmpty())
    }

    @Test fun `una orden borrada en la web con una cuenta desconocida se borra tambien aqui`() = runBlocking {
        val recurring = RecurringRepository(db, { now }, { today })
        val original = dailyOrder().copy(kind = "TRANSFERENCIA", destinationAccountId = accountB)
        receiveOrder(original)
        assertEquals(4, recurring.resumePending().movementsCreated)
        receiveOrder(original.copy(accountId = nameUuid("ausente"), destinationAccountId = nameUuid("otra ausente"),
            updatedAt = edit, deletedAt = edit))
        val deleted = requireNotNull(db.recurringRuleDao().getByIdIncludingDeleted(original.id))
        assertEquals(edit, deleted.deletedAt)
        assertEquals(accountA to accountB, deleted.accountId to deleted.destinationAccountId)
        assertEquals(cutoff.minusDays(1).toEpochDay(), db.transferDao().getAllLive().single().epochDay)
    }

    @Test fun `synchronize con 404 solo en ordenes envia el resto del libro`() = runBlocking {
        val order = dailyOrder()
        db.recurringRuleDao().upsert(order)
        db.transactionDao().upsert(generated(order, cutoff, false))
        settingsRule.repository.setSyncConfiguration("https://proyecto.supabase.co", "sb_publishable_test")
        val missing = mutableSetOf<String>()
        val client = server.client(FakeVault(), SyncTransport { request ->
            if (request.pathAndQuery.substringBefore('?') == "/rest/v1/$orders") {
                missing += request.method
                SyncHttpResponse(404, "{}")
            } else server.handle(request)
        })
        val full = SyncRepository(db, settingsRule.repository, LedgerRepository(db) { now }, { _, _ -> client },
            clock = { now }, today = { today })
        full.synchronize()
        assertEquals(setOf("GET", "POST"), missing)
        assertEquals(1, server.rows("apuntes").size)
        assertTrue(server.rows(orders).isEmpty())
        assertTrue(LedgerMarks(db.syncDao()).load(LedgerTable.ORDENES).isEmpty())
        assertEquals(0, full.ledgerProgress.first().errors)
        publish()
        assertEquals(setOf(order.id), server.rows(orders).keys)
    }
}
