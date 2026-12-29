package com.mipatrimonio.app.data

import com.mipatrimonio.app.data.repository.UndefinedAutomation
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.data.db.*
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.data.repository.NotificationRepository
import com.mipatrimonio.app.data.repository.PendingAutomationAlert
import com.mipatrimonio.app.domain.model.*
import com.mipatrimonio.app.domain.notifications.*
import java.time.ZoneId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class) @Config(sdk = [34])
class NotificationRepositoryTest {
    private lateinit var db: AppDatabase
    private lateinit var repository: NotificationRepository
    private var now = 10_000L
    private var nextId = 0

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        repository = NotificationRepository(db, NotificationEngine(listOf(GenericSpanishParser())), { now++ }, { "id-${++nextId}" }, zoneId = ZoneId.of("UTC"))
    }
    @After fun tearDown() = db.close()

    @Test fun remarcarConservaTransferenciaYCuenta() = runTest {
        authorizeWithAccount()
        saveAccount("otra", "EUR")
        val text = "Pago a Javier Sabater de 5 €"
        val id = (repository.ingest(notification(text)) as NotificationOutcome.Registrada).recordId
        val structure = repository.createStructureFromRecord(id, "Pago", 0..5, 7..12,
            NotificationDirection.GASTO, ruleValues = NotificationRuleValues(transferAccountId = "otra"),
            target = NotificationTarget.TRANSFERENCIA)
        val rules = repository.rules(structure.id).first()
        val records = repository.structureRecords(structure.id).first()
        val transferId = requireNotNull(records.single().transferId)
        val before = db.transferDao().getById(transferId)
        repository.saveTemplate(structure.id, id, NotificationTemplateBuilder.build(text, 0..5, 7..20),
            mapOf(rules.single().id to "Javier Sabater"))
        assertEquals(before, db.transferDao().getById(transferId))
        assertEquals(transferId, db.notificationDao().getRecord(id)?.transferId)
        assertEquals("otra", repository.rules(structure.id).first().single().transferAccountId)
    }

    @Test fun trasRemarcarSoloSeActualizaElTituloAutomatico() = runTest {
        authorizeWithAccount()
        val text = "Pago a Javier Sabater de 5 €"
        val id = (repository.ingest(notification(text)) as NotificationOutcome.Registrada).recordId
        val structure = repository.createStructureFromRecord(id, "Pago", 0..5, 7..12, NotificationDirection.GASTO)
        val rule = repository.rules(structure.id).first().single()
        val revised = NotificationTemplateBuilder.build(text, 0..5, 7..20)
        val renames = mapOf(rule.id to "Javier Sabater")
        val second = repository.ingest(notification(text.replace("5 €", "6 €"))) as NotificationOutcome.Registrada
        suspend fun transaction(recordId: String) = requireNotNull(db.transactionDao().getById(
            requireNotNull(db.notificationDao().getRecord(recordId)?.transactionId)))
        db.transactionDao().upsert(transaction(second.recordId).copy(description = "Javier Sabater"))
        repository.saveTemplate(structure.id, id, revised, renames)
        assertEquals("Javier", transaction(id).description)
        repository.saveRule(repository.rules(structure.id).first().single().copy(title = "Nuevo título"))
        assertEquals("Nuevo título", transaction(id).description)
        assertEquals("Javier Sabater", transaction(second.recordId).description)
    }

    @Test fun intercambiaNombresYReprocesaSoloPendientes() = runTest {
        authorizeWithAccount()
        suspend fun ingest(text: String) = (repository.ingest(notification(text)) as NotificationOutcome.Registrada).recordId
        val text = "Ana cobra 5 € para Eva"
        val id = ingest(text)
        val structure = repository.createStructureFromRecord(id, "Cobro", 4..8, 0..2, NotificationDirection.INGRESO)
        val ana = repository.rules(structure.id).first().single()
        val eva = ana.copy(id = "r2", variableKey = "eva", variableDisplay = "Eva")
        repository.saveRule(eva)
        repository.saveRule(ana.copy(id = "r3", variableKey = "luz", variableDisplay = "Luz"))
        val untouched = repository.rules(structure.id).first().single { it.id == "r3" }
        ingest("Eva cobra 6 € para Ana")
        val unmatched = ingest("Sol cobra 7 €")
        val pending = ingest("8 € para Mar")
        val dao = db.notificationDao()
        assertEquals(NotificationRecordStatus.PENDIENTE_ESTRUCTURA.name, dao.getRecord(pending)?.status)
        val template = NotificationTemplateBuilder.build(text, 14..17, 19..21)
        repository.saveTemplate(structure.id, id, template, mapOf(ana.id to "Eva", eva.id to "Ana"))
        val rules = repository.rules(structure.id).first().associateBy { it.id }
        assertEquals("eva", rules.getValue(ana.id).variableKey)
        assertEquals("ana", rules.getValue(eva.id).variableKey)
        assertEquals(untouched, rules.getValue(untouched.id))
        assertEquals("Sol", dao.getRecord(unmatched)?.variableText)
        assertNotNull(dao.getRecord(pending)?.transactionId)
    }

    @Test fun ampliarVariablePreservaReglaYApunte() = runTest {
        authorizeWithAccount()
        db.categoryDao().upsert(CategoryEntity("general", "General", "GASTO", null, 0, false, 0))
        val text = "Pago a Javier Sabater de 5 €"
        val id = (repository.ingest(notification(text)) as NotificationOutcome.Registrada).recordId
        val structure = repository.createStructureFromRecord(id, "Pago", 0..5, 7..12,
            NotificationDirection.GASTO, ruleValues = NotificationRuleValues("Título", "Detalle", "general"))
        val rules = repository.rules(structure.id).first()
        val records = repository.structureRecords(structure.id).first()
        val transactionId = requireNotNull(records.single().transactionId)
        val before = db.transactionDao().getById(transactionId)
        val renames = mapOf(rules.single().id to "Javier Sabater")
        repository.saveTemplate(structure.id, id, NotificationTemplateBuilder.build(text, 0..5, 7..20), renames)
        val after = repository.rules(structure.id).first().single()
        assertEquals(rules.single().copy(variableDisplay = "Javier Sabater", variableKey = "javier sabater",
            updatedAt = after.updatedAt), after)
        assertEquals(records.single().copy(variableText = "Javier Sabater"), repository.structureRecords(structure.id).first().single())
        assertEquals(before, db.transactionDao().getById(transactionId))
        assertTrue(runCatching { repository.saveTemplate(structure.id, id, structure.template, emptyMap()) }.isFailure)
    }

    @Test fun `no autorizada no guarda y autenticacion solo diagnostico`() = runTest {
        assertEquals(NotificationOutcome.AppNoAutorizada, repository.ingest(notification("Pago 10 EUR")))
        assertTrue(db.notificationDao().getAllRecordsForBackup().isEmpty())
        repository.setAuthorized(PACKAGE, true, null)
        val result = repository.ingest(notification("Tu CÓDIGO de verificación es 123456"))
        assertTrue(result is NotificationOutcome.NoInterpretable)
        assertTrue(db.notificationDao().getAllRecordsForBackup().isEmpty())
        assertNull(repository.diagnostics.first().single().sampleText)
    }

    @Test fun `desconocida queda pendiente estructura con texto saneado y duplicada se registra`() = runTest {
        authorizeWithAccount()
        val text = "Tarjeta 1234-5678-9012-3456: Has pagado 1,60 € a CAFÉ"
        val first = repository.ingest(notification(text, 1_000)) as NotificationOutcome.Registrada
        assertEquals(NotificationRecordStatus.PENDIENTE_ESTRUCTURA, first.status)
        val stored = db.notificationDao().getRecord(first.recordId)!!
        assertFalse(stored.text.contains("1234-5678")); assertTrue(stored.text.contains("••••"))
        assertEquals(160L, stored.amountMinor)
        assertTrue(repository.ingest(notification(text, 1_001)) is NotificationOutcome.Duplicada)
        assertEquals(NotificationRecordStatus.DUPLICADA.name, db.notificationDao().getAllRecordsForBackup().last().status)
    }

    @Test fun `archiva la mas reciente del grupo y actualiza sin avisar ni duplicar`() = runTest {
        authorizeWithAccount()
        val dao = db.notificationDao()
        val january = "Tu recibo de 45,30 € se cargará el 5 de enero"
        val february = "Tu recibo de 52,10 € se cargará el 5 de febrero"
        val latest = repository.ingest(notification(february, 2_000)) as NotificationOutcome.Registrada
        val older = repository.ingest(notification(january)) as NotificationOutcome.Registrada
        repository.archiveRecord(older.recordId)
        repository.archiveRecord(latest.recordId)
        assertEquals(NotificationRecordStatus.DESCARTADA.name, dao.getRecord(older.recordId)?.status)
        assertEquals(latest.recordId, dao.getArchivedRecords(PACKAGE).single().id)
        for (time in listOf(3_000L, 3_001L)) {
            val (result, alert) = repository.ingestWithPendingAlert(notification(january, time))
            assertEquals(NotificationOutcome.Archivada(latest.recordId), result)
            assertNull(alert)
        }
        assertEquals(2, dao.getAllRecordsForBackup().size)
        assertEquals(2, repository.diagnostics.first().count { it.outcome == DiagnosticOutcome.ARCHIVADA })
        assertTrue(repository.undefinedAutomation.first().isEmpty)
        assertEquals(1, dao.deleteDiscardedRecordsOlderThan(Long.MAX_VALUE))
        val archived = dao.getArchivedRecords(PACKAGE).single()
        assertEquals(january, archived.text)
        assertEquals(4_530L, archived.amountMinor)
        assertEquals(3_001L, archived.postedAt)
        val different = repository.ingest(notification("Tu recibo ha sido devuelto")) as NotificationOutcome.Registrada
        assertEquals(NotificationRecordStatus.PENDIENTE_CUENTA, different.status)
        assertNull(dao.getRecord(different.recordId)?.currency)
    }

    @Test fun `archivar sin cuenta respeta la app y devolver vuelve a resolver la cuenta`() = runTest {
        repository.setAuthorized(PACKAGE, true, null)
        repository.setAuthorized("otro.banco", true, null)
        val payment = notification("Pago 1 EUR en Uno")
        val first = repository.ingest(payment) as NotificationOutcome.Registrada
        val other = repository.ingest(payment.copy(packageName = "otro.banco")) as NotificationOutcome.Registrada
        assertEquals(NotificationRecordStatus.PENDIENTE_CUENTA, first.status)
        repository.archiveRecord(first.recordId)
        assertEquals(NotificationRecordStatus.PENDIENTE_CUENTA.name, db.notificationDao().getRecord(other.recordId)?.status)
        assertEquals(NotificationOutcome.Archivada(first.recordId), repository.ingest(payment))
        repository.restoreArchivedRecord(first.recordId)
        assertEquals(NotificationRecordStatus.PENDIENTE_CUENTA.name, db.notificationDao().getRecord(first.recordId)?.status)
        assertTrue(db.notificationDao().getArchivedRecords(PACKAGE).isEmpty())
    }

    @Test fun archivarConOtraIgualConservaSoloLaMasReciente() = runTest {
        authorizeWithAccount()
        val dao = db.notificationDao()
        val older = repository.ingest(notification("Pago 1 EUR en Uno")) as NotificationOutcome.Registrada
        val newer = repository.ingest(notification("Pago 2 EUR en Uno", 2_000)) as NotificationOutcome.Registrada
        dao.upsertRecord(requireNotNull(dao.getRecord(older.recordId)).copy(status = NotificationRecordStatus.ARCHIVADA.name))
        repository.archiveRecord(newer.recordId)
        val saved = dao.getArchivedRecords(PACKAGE).single()
        assertEquals(newer.recordId, saved.id)
        assertEquals(NotificationRecordStatus.DESCARTADA.name, dao.getRecord(older.recordId)?.status)
        assertEquals(NotificationOutcome.Archivada(saved.id), repository.ingest(notification("Pago 3 EUR en Uno", 1_500)))
        assertEquals(saved, dao.getArchivedRecords(PACKAGE).single())
    }

    @Test fun `devolver permite enseñar la estructura y automatizar el siguiente pago`() = runTest {
        authorizeWithAccount()
        val seed = repository.ingest(notification("Pago 1 EUR en Uno")) as NotificationOutcome.Registrada
        repository.archiveRecord(seed.recordId)
        repository.restoreArchivedRecord(seed.recordId)
        assertEquals(NotificationRecordStatus.PENDIENTE_ESTRUCTURA.name, db.notificationDao().getRecord(seed.recordId)?.status)
        repository.createStructureFromRecord(seed.recordId, "Pago", 0..3, 14..16, NotificationDirection.GASTO)
        val next = repository.ingest(notification("Pago 2 EUR en Uno")) as NotificationOutcome.Registrada
        assertNotNull(db.notificationDao().getRecord(next.recordId)?.transactionId)
    }

    @Test fun `estructura activa prevalece sobre archivo identico dentro de cinco minutos`() = runTest {
        authorizeWithAccount()
        val payment = notification("Pago 1 EUR en Uno")
        val archived = repository.ingest(payment) as NotificationOutcome.Registrada
        repository.archiveRecord(archived.recordId)
        val seed = repository.ingest(notification("Pago 2 EUR en Dos")) as NotificationOutcome.Registrada
        repository.createStructureFromRecord(seed.recordId, "Pago", 0..3, 14..16, NotificationDirection.GASTO)
        val next = repository.ingest(payment) as NotificationOutcome.Registrada
        assertEquals(NotificationRecordStatus.AUTOMATIZADA, next.status)
        assertNotNull(db.notificationDao().getRecord(next.recordId)?.transactionId)
        assertEquals(archived.recordId, db.notificationDao().getArchivedRecords(PACKAGE).single().id)
        repository.restoreArchivedRecord(archived.recordId)
        assertNotNull(db.notificationDao().getRecord(archived.recordId)?.transactionId)
        assertTrue(db.notificationDao().getArchivedRecords(PACKAGE).isEmpty())
    }

    @Test fun `comercio nuevo usa valores generales y regla deshabilitada tambien`() = runTest {
        authorizeWithAccount()
        db.categoryDao().upsert(CategoryEntity("general", "General", "GASTO", null, 0, false, 0))
        val recordId = (repository.ingest(notification("Has pagado 1,60 € a CAFÉ")) as NotificationOutcome.Registrada).recordId
        val structure = repository.createStructureFromRecord(
            recordId, "Pago", 0..9, 20..23, NotificationDirection.SEGUN_SIGNO,
            NotificationDefaults("Título general", "Detalle general", "general"),
        )
        val created = db.notificationDao().getRecord(recordId)!!
        repository.setRuleEnabled(requireNotNull(created.ruleId), false)

        val next = repository.ingest(notification("Has pagado 2,00 € a CAFÉ", 500_000)) as NotificationOutcome.Registrada
        assertEquals(NotificationRecordStatus.AUTOMATIZADA, next.status)
        val stored = db.notificationDao().getRecord(next.recordId)!!
        assertNull(stored.ruleId)
        val transaction = db.transactionDao().getById(requireNotNull(stored.transactionId))!!
        assertEquals("general", transaction.categoryId)
        assertEquals("Título general", transaction.description)
        assertEquals("Detalle general", transaction.notes)
        assertEquals("CAFÉ", transaction.merchant)

        repository.setStructureEnabled(structure.id, false)
        val disabled = repository.ingest(notification("Has pagado 3,00 € a CAFÉ", 900_000)) as NotificationOutcome.Registrada
        assertEquals(NotificationRecordStatus.PENDIENTE_ESTRUCTURA, disabled.status)
    }

    @Test fun `estructura sin valores usa texto variable titulo vacio notas y categoria`() = runTest {
        authorizeWithAccount()
        val seed = (repository.ingest(notification("Pago 1 EUR en Uno")) as NotificationOutcome.Registrada).recordId
        repository.createStructureFromRecord(seed, "Pago", 0..3, 14..16, NotificationDirection.GASTO)

        val recordId = (repository.ingest(notification("Pago 2 EUR en Dos", 500_000)) as NotificationOutcome.Registrada).recordId
        val record = db.notificationDao().getRecord(recordId)!!
        val transaction = db.transactionDao().getById(requireNotNull(record.transactionId))!!

        assertEquals(NotificationRecordStatus.AUTOMATIZADA.name, record.status)
        assertNull(record.ruleId)
        assertEquals("Dos", transaction.description)
        assertEquals("", transaction.notes)
        assertNull(transaction.categoryId)
    }

    @Test fun `automatiza con prioridades signo fecha y como maximo un apunte`() = runTest {
        authorizeWithAccount()
        db.categoryDao().upsert(CategoryEntity("default", "General", "GASTO", null, 0, false, 0))
        db.categoryDao().upsert(CategoryEntity("rule", "Café", "GASTO", null, 0, false, 0))
        val seed = (repository.ingest(notification("Has pagado +1,60 € a CAFÉ", 86_400_000)) as NotificationOutcome.Registrada).recordId
        repository.createStructureFromRecord(seed, "Pago", 0..9, 21..24, NotificationDirection.SEGUN_SIGNO,
            NotificationDefaults("Título estructura", "Detalle estructura", "default"), NotificationRuleValues("Título regla", "Detalle regla", "rule"))
        val record = db.notificationDao().getRecord(seed)!!
        assertEquals(NotificationRecordStatus.AUTOMATIZADA.name, record.status)
        val txn = db.transactionDao().getById(record.transactionId!!)!!
        assertEquals(TransactionType.INGRESO.name, txn.type); assertEquals("Título regla", txn.description)
        assertEquals("Detalle regla", txn.notes); assertEquals("rule", txn.categoryId); assertEquals("CAFÉ", txn.merchant)
        repository.reprocessPending()
        assertEquals(1, db.transactionDao().getAllLive().size)
        assertEquals(record.id, repository.recordForTransaction(txn.id)?.id)
    }

    @Test fun `bizum fijo sin mas es ingreso y cuenta invalida queda pendiente`() = runTest {
        repository.setAuthorized(PACKAGE, true, null)
        val recordId = (repository.ingest(notification("Bizum recibido 10 EUR de Ana")) as NotificationOutcome.Registrada).recordId
        repository.createStructureFromRecord(recordId, "Bizum recibido", 0..13, 25..27, NotificationDirection.INGRESO)
        assertEquals(NotificationRecordStatus.PENDIENTE_CUENTA.name, db.notificationDao().getRecord(recordId)?.status)
        saveAccount("usd", "USD"); repository.updateAccount(PACKAGE, "usd")
        assertEquals(NotificationRecordStatus.PENDIENTE_CUENTA.name, db.notificationDao().getRecord(recordId)?.status)
        saveAccount("eur", "EUR"); repository.updateAccount(PACKAGE, "eur")
        val txn = db.transactionDao().getAllLive().single()
        assertEquals(TransactionType.INGRESO.name, txn.type)
    }

    @Test fun `pendiente regla preexistente espera regla y entonces se automatiza`() = runTest {
        authorizeWithAccount()
        val seed = (repository.ingest(notification("Has pagado 1 EUR a Uno")) as NotificationOutcome.Registrada).recordId
        val structure = repository.createStructureFromRecord(seed, "Pago", 0..9, 19..21, NotificationDirection.GASTO)
        val pending = NotificationRecordEntity(
            "legacy", PACKAGE, 500_000, "Has pagado 2 EUR a Dos", 200, "EUR", structure.id, null, "Dos",
            NotificationRecordStatus.PENDIENTE_REGLA.name, null, now++,
        )
        db.notificationDao().upsertRecord(pending)

        repository.reprocessPending()
        assertEquals(NotificationRecordStatus.PENDIENTE_REGLA.name, db.notificationDao().getRecord(pending.id)?.status)
        assertNull(db.notificationDao().getRecord(pending.id)?.transactionId)
        assertNull(repository.pendingAlertFor(pending.id))
        repository.createRuleForRecord(pending.id, NotificationRuleValues(title = "Dos específico"))
        val automated = db.notificationDao().getRecord(pending.id)!!
        assertEquals(NotificationRecordStatus.AUTOMATIZADA.name, automated.status)
        assertEquals("Dos específico", db.transactionDao().getById(requireNotNull(automated.transactionId))?.description)
    }

    @Test fun `crear regla tras usar general no cambia apunte previo y se aplica al siguiente`() = runTest {
        authorizeWithAccount()
        val seed = (repository.ingest(notification("Pago 1 EUR en Uno")) as NotificationOutcome.Registrada).recordId
        repository.createStructureFromRecord(
            seed, "Pago", 0..3, 14..16, NotificationDirection.GASTO,
            NotificationDefaults("General", "Detalle general"),
        )
        val generalId = (repository.ingest(notification("Pago 2 EUR en Dos", 500_000)) as NotificationOutcome.Registrada).recordId
        val generalRecord = db.notificationDao().getRecord(generalId)!!
        val before = db.transactionDao().getById(requireNotNull(generalRecord.transactionId))!!

        now = 2 * DAY   // al día siguiente: el apunte de ayer no se toca
        repository.createRuleForRecord(generalId, NotificationRuleValues("Específico", "Detalle específico"))
        val unchangedRecord = db.notificationDao().getRecord(generalId)!!
        val unchanged = db.transactionDao().getById(requireNotNull(unchangedRecord.transactionId))!!
        assertEquals(before.description, unchanged.description)
        assertEquals(before.categoryId, unchanged.categoryId)
        assertEquals(before.notes, unchanged.notes)
        assertEquals(before.updatedAt, unchanged.updatedAt)
        assertNull(unchangedRecord.ruleId)

        val nextId = (repository.ingest(notification("Pago 3 EUR en Dos", 900_000)) as NotificationOutcome.Registrada).recordId
        val next = db.notificationDao().getRecord(nextId)!!
        assertNotNull(next.ruleId)
        assertEquals("Específico", db.transactionDao().getById(requireNotNull(next.transactionId))?.description)
    }

    @Test fun `pendiente cuenta usa general al asignar cuenta`() = runTest {
        repository.setAuthorized(PACKAGE, true, null)
        val seed = (repository.ingest(notification("Pago 1 EUR en Uno")) as NotificationOutcome.Registrada).recordId
        repository.createStructureFromRecord(seed, "Pago", 0..3, 14..16, NotificationDirection.GASTO)
        val pendingId = (repository.ingest(notification("Pago 2 EUR en Dos", 500_000)) as NotificationOutcome.Registrada).recordId
        assertEquals(NotificationRecordStatus.PENDIENTE_CUENTA.name, db.notificationDao().getRecord(pendingId)?.status)

        saveAccount("account", "EUR")
        repository.updateAccount(PACKAGE, "account")
        val automated = db.notificationDao().getRecord(pendingId)!!
        assertEquals(NotificationRecordStatus.AUTOMATIZADA.name, automated.status)
        assertNull(automated.ruleId)
        assertNotNull(automated.transactionId)
    }

    @Test fun `comercios generales agrupan normalizado separan estructura y excluyen regla habilitada`() = runTest {
        authorizeWithAccount()
        val firstSeed = (repository.ingest(notification("Pago 1 EUR en Semilla", 1_000)) as NotificationOutcome.Registrada).recordId
        repository.createStructureFromRecord(firstSeed, "Pago", 0..3, 14..20, NotificationDirection.GASTO)
        repository.ingest(notification("Pago 2 EUR en CAFÉ", 500_000))
        val latestCafe = (repository.ingest(notification("Pago 3 EUR en cafe", 900_000)) as NotificationOutcome.Registrada).recordId
        repository.ingest(notification("Pago 4 EUR en Otro", 1_300_000))
        val secondSeed = (repository.ingest(notification("Compra 1 EUR a Semilla", 1_700_000)) as NotificationOutcome.Registrada).recordId
        repository.createStructureFromRecord(secondSeed, "Compra", 0..5, 15..21, NotificationDirection.GASTO)
        repository.ingest(notification("Compra 5 EUR a cafe", 2_100_000))

        val grouped = repository.merchantsUsingStructureDefaults.first { it.size == 3 }
        assertEquals(2, grouped.single { it.recordId == latestCafe }.transactionCount)
        assertEquals(2, grouped.count { it.variableKey == normalizeVariable("café") })
        assertEquals("cafe", grouped.first().variableText)

        repository.createRuleForRecord(latestCafe, NotificationRuleValues())
        val afterRule = repository.merchantsUsingStructureDefaults.first { it.size == 2 }
        assertFalse(afterRule.any { it.structureName == "Pago" && it.variableKey == normalizeVariable("café") })
    }

    @Test fun `por definir avisa de notificaciones y comercios y calla cuando todo esta definido`() = runTest {
        authorizeWithAccount()
        assertTrue(repository.undefinedAutomation.first().isEmpty)
        val seed = (repository.ingest(notification("Pago 1 EUR en Uno")) as NotificationOutcome.Registrada).recordId
        assertEquals(UndefinedAutomation(notifications = 1), repository.undefinedAutomation.first { !it.isEmpty })

        repository.createStructureFromRecord(seed, "Pago", 0..3, 14..16, NotificationDirection.GASTO)
        repository.ingest(notification("Pago 2 EUR en Dos", 500_000))
        val undefined = repository.undefinedAutomation.first { it.notifications == 0 && it.merchants > 0 }
        assertTrue(undefined.mostlyNewMerchants)

        repository.merchantsUsingStructureDefaults.first().forEach {
            repository.createRuleForRecord(it.recordId, NotificationRuleValues())
        }
        assertTrue(repository.undefinedAutomation.first { it.merchants == 0 }.isEmpty)
    }

    @Test fun `general cuyo apunte se borra no se lista ni se reprocesa`() = runTest {
        authorizeWithAccount()
        val seed = (repository.ingest(notification("Pago 1 EUR en Uno")) as NotificationOutcome.Registrada).recordId
        repository.createStructureFromRecord(seed, "Pago", 0..3, 14..16, NotificationDirection.GASTO)
        val generalId = (repository.ingest(notification("Pago 2 EUR en Dos", 500_000)) as NotificationOutcome.Registrada).recordId
        val record = db.notificationDao().getRecord(generalId)!!
        LedgerRepository(db).deleteTransaction(requireNotNull(record.transactionId))

        val afterDelete = db.notificationDao().getRecord(generalId)!!
        assertEquals(NotificationRecordStatus.AUTOMATIZADA.name, afterDelete.status)
        assertNull(afterDelete.transactionId)
        assertTrue(repository.merchantsUsingStructureDefaults.first().none { it.recordId == generalId })
        repository.reprocessPending()
        assertNull(db.notificationDao().getRecord(generalId)?.transactionId)
    }

    @Test fun `categoria eliminada produce apunte sin categoria`() = runTest {
        authorizeWithAccount(); db.categoryDao().upsert(CategoryEntity("cat", "Temporal", "GASTO", null, 0, false, 0))
        val seed = (repository.ingest(notification("Pago 1 EUR en Uno")) as NotificationOutcome.Registrada).recordId
        val structure = repository.createStructureFromRecord(seed, "Pago", 0..3, 14..16, NotificationDirection.GASTO)
        now = 2 * DAY   // el apunte inicial es de otro día: no recibe la categoría de la regla
        val row = db.notificationDao().getAllRulesForBackup().single()
        repository.saveRule(NotificationRule(row.id, row.structureId, row.variableKey, row.variableDisplay,
            row.title, row.detail, "cat", row.enabled, row.createdAt, row.updatedAt))
        LedgerRepository(db).deleteCategory("cat", null)
        assertNull(db.notificationDao().getRule(row.id)?.categoryId)
        val next = (repository.ingest(notification("Pago 2 EUR en Uno", 500_000)) as NotificationOutcome.Registrada).recordId
        assertNull(db.transactionDao().getById(db.notificationDao().getRecord(next)!!.transactionId!!)?.categoryId)
        assertNotNull(db.notificationDao().getStructure(structure.id))
    }

    @Test fun `cuenta archivada queda pendiente y registros pueden descartarse o asociarse manualmente`() = runTest {
        saveAccount("archived", "EUR", archived = true)
        repository.setAuthorized(PACKAGE, true, "archived")
        val archivedRecord = (repository.ingest(notification("Pago 4 EUR en Archivo")) as NotificationOutcome.Registrada).recordId
        assertEquals(NotificationRecordStatus.PENDIENTE_CUENTA.name, db.notificationDao().getRecord(archivedRecord)?.status)
        repository.discardRecord(archivedRecord)
        assertEquals(NotificationRecordStatus.DESCARTADA.name, db.notificationDao().getRecord(archivedRecord)?.status)

        saveAccount("active", "EUR")
        repository.updateAccount(PACKAGE, "active")
        val manualRecord = (repository.ingest(notification("Formato nuevo 7 EUR", 500_000)) as NotificationOutcome.Registrada).recordId
        val transaction = Transaction("manual", TransactionType.GASTO, 700, "EUR", java.time.LocalDate.ofEpochDay(0),
            "active", null, "Manual", "", "", TransactionSource.MANUAL, now, now)
        LedgerRepository(db, clock = { now++ }).saveTransaction(transaction)
        repository.markRecordCreatedManually(manualRecord, transaction.id)
        assertEquals(NotificationRecordStatus.CREADA_MANUAL.name, db.notificationDao().getRecord(manualRecord)?.status)
        assertTrue(runCatching { repository.markRecordCreatedManually(manualRecord, transaction.id) }.exceptionOrNull() is IllegalStateException)
    }

    @Test fun `avisa de estructura nueva con recuentos y excluye resultados no avisables`() = runTest {
        val (unauthorized, unauthorizedAlert) = repository.ingestWithPendingAlert(notification("Formato nuevo 1 EUR"))
        assertEquals(NotificationOutcome.AppNoAutorizada, unauthorized)
        assertNull(unauthorizedAlert)
        authorizeWithAccount()
        val (firstOutcome, firstAlert) = repository.ingestWithPendingAlert(notification("Formato nuevo 1 EUR"))
        val first = firstOutcome as NotificationOutcome.Registrada
        assertEquals(PendingAutomationAlert(1, 0), firstAlert)

        val (duplicate, duplicateAlert) = repository.ingestWithPendingAlert(notification("Formato nuevo 1 EUR", 1_001))
        assertTrue(duplicate is NotificationOutcome.Duplicada)
        assertNull(duplicateAlert)

        val (sensitive, sensitiveAlert) = repository.ingestWithPendingAlert(notification("Código de verificación 123456", 500_000))
        assertTrue(sensitive is NotificationOutcome.NoInterpretable)
        assertNull(sensitiveAlert)

        repository.setAuthorized("sin.cuenta", true, null)
        val pendingAccount = repository.ingest(BankNotification("sin.cuenta", "", "Otro formato 2 EUR", 500_000)) as NotificationOutcome.Registrada
        assertEquals(NotificationRecordStatus.PENDIENTE_CUENTA, pendingAccount.status)
        assertNull(repository.pendingAlertFor(pendingAccount.recordId))
    }

    @Test fun `comercio general solo avisa la primera vez usando clave normalizada y cuenta grupos`() = runTest {
        authorizeWithAccount()
        val seed = (repository.ingest(notification("Pago 1 EUR en Semilla")) as NotificationOutcome.Registrada).recordId
        repository.createStructureFromRecord(seed, "Pago", 0..3, 14..20, NotificationDirection.GASTO)

        val first = (repository.ingest(notification("Pago 2 EUR en CAFÉ", 500_000)) as NotificationOutcome.Registrada).recordId
        val firstAlert = repository.pendingAlertFor(first)
        assertEquals(1, firstAlert?.newMerchantCount)
        // El aviso nombra el comercio y la regla general (la estructura) que se le ha aplicado.
        assertEquals("CAFÉ", firstAlert?.newMerchant?.merchant)
        assertEquals("Pago", firstAlert?.newMerchant?.generalRuleName)
        assertEquals(first, firstAlert?.newMerchant?.recordId)
        val repeated = (repository.ingest(notification("Pago 3 EUR en cafe", 900_000)) as NotificationOutcome.Registrada).recordId
        assertNull(repository.pendingAlertFor(repeated))
        val second = (repository.ingest(notification("Pago 4 EUR en Otro", 1_300_000)) as NotificationOutcome.Registrada).recordId
        assertEquals(2, repository.pendingAlertFor(second)?.newMerchantCount)

        val (_, combinedAlert) = repository.ingestWithPendingAlert(notification("Estructura distinta 6 EUR", 1_500_000))
        assertEquals(PendingAutomationAlert(1, 2), combinedAlert)   // sin comercio nuevo: aviso general

        repository.createRuleForRecord(first, NotificationRuleValues())
        val configured = (repository.ingest(notification("Pago 5 EUR en CAFE", 1_700_000)) as NotificationOutcome.Registrada).recordId
        assertNotNull(db.notificationDao().getRecord(configured)?.ruleId)
        assertNull(repository.pendingAlertFor(configured))
    }

    @Test fun `comercio puede volver a avisar si se borro el unico apunte general vivo`() = runTest {
        authorizeWithAccount()
        val seed = (repository.ingest(notification("Pago 1 EUR en Uno")) as NotificationOutcome.Registrada).recordId
        repository.createStructureFromRecord(seed, "Pago", 0..3, 14..16, NotificationDirection.GASTO)
        val first = (repository.ingest(notification("Pago 2 EUR en Dos", 500_000)) as NotificationOutcome.Registrada).recordId
        assertNotNull(repository.pendingAlertFor(first))
        LedgerRepository(db).deleteTransaction(requireNotNull(db.notificationDao().getRecord(first)?.transactionId))

        val returned = (repository.ingest(notification("Pago 3 EUR en DÓS", 900_000)) as NotificationOutcome.Registrada).recordId
        assertEquals(1, repository.pendingAlertFor(returned)?.newMerchantCount)
    }

    @Test fun `multicuenta elige conjunta conserva principal y desactivada ignora filas`() = runTest {
        saveAccount("main", "EUR")
        saveAccount("joint", "EUR")
        repository.setAuthorized(PACKAGE, true, "main")
        repository.updateMultiAccount(PACKAGE, true)
        repository.addAccountMapping(PACKAGE, "Javier & Juan", "joint")
        val newText = "Javier & Juan • Gastaste 23,23 € en Lidl."
        val seed = (repository.ingest(notification(newText)) as NotificationOutcome.Registrada).recordId
        repository.createStructureFromRecord(
            seed,
            "Compra con tarjeta",
            newText.indexOf("Gastaste")..newText.indexOf("Gastaste") + 7,
            newText.indexOf("Lidl")..newText.indexOf("Lidl") + 3,
            NotificationDirection.GASTO,
        )
        val seedTransaction = db.transactionDao().getById(db.notificationDao().getRecord(seed)!!.transactionId!!)!!
        assertEquals("joint", seedTransaction.accountId)

        val old = (repository.ingest(notification("Gastaste 149,99 € en Lidl", 500_000)) as NotificationOutcome.Registrada).recordId
        val oldTransaction = db.transactionDao().getById(db.notificationDao().getRecord(old)!!.transactionId!!)!!
        assertEquals("main", oldTransaction.accountId)
        assertEquals("Lidl", oldTransaction.merchant)

        repository.updateMultiAccount(PACKAGE, false)
        val disabled = (repository.ingest(notification(newText, 900_000)) as NotificationOutcome.Registrada).recordId
        assertEquals(
            "main",
            db.transactionDao().getById(db.notificationDao().getRecord(disabled)!!.transactionId!!)!!.accountId,
        )
    }

    @Test fun `cuenta multicuenta invalida deja pendiente`() = runTest {
        saveAccount("main", "EUR")
        saveAccount("usd", "USD")
        saveAccount("archived-joint", "EUR", archived = true)
        repository.setAuthorized(PACKAGE, true, "main")
        repository.updateMultiAccount(PACKAGE, true)
        repository.addAccountMapping(PACKAGE, "USD", "usd")
        repository.addAccountMapping(PACKAGE, "Archivada", "archived-joint")

        val usd = repository.ingest(notification("USD Pago 1 EUR en Lidl")) as NotificationOutcome.Registrada
        val archived = repository.ingest(notification("Archivada Pago 2 EUR en Lidl", 500_000)) as NotificationOutcome.Registrada

        assertEquals(NotificationRecordStatus.PENDIENTE_CUENTA, usd.status)
        assertEquals(NotificationRecordStatus.PENDIENTE_CUENTA, archived.status)
    }

    @Test fun `valida altas multicuenta`() = runTest {
        saveAccount("main", "EUR")
        repository.setAuthorized(PACKAGE, true, "main")
        repository.updateMultiAccount(PACKAGE, true)

        assertEquals(
            "El texto clave es obligatorio",
            runCatching { repository.addAccountMapping(PACKAGE, "  ", "main") }.exceptionOrNull()?.message,
        )
        repository.addAccountMapping(PACKAGE, "Jávier  & Juan", "main")
        assertEquals(
            "Ya existe una asignación con ese texto clave",
            runCatching { repository.addAccountMapping(PACKAGE, "JAVIER &  JUAN", "main") }.exceptionOrNull()?.message,
        )
        assertEquals(
            "La cuenta no existe",
            runCatching { repository.addAccountMapping(PACKAGE, "Otra", "missing") }.exceptionOrNull()?.message,
        )
        assertEquals(
            "La aplicación no existe",
            runCatching { repository.addAccountMapping("missing.app", "Otra", "main") }.exceptionOrNull()?.message,
        )
    }

    private suspend fun authorizeWithAccount() { saveAccount("account", "EUR"); repository.setAuthorized(PACKAGE, true, "account") }
    private suspend fun saveAccount(id: String, currency: String, archived: Boolean = false) =
        LedgerRepository(db, clock = { now++ }).saveAccount(Account(id, id, AccountType.CORRIENTE, currency, 0, archived, now))
    private fun notification(text: String, postedAt: Long = 1_000) = BankNotification(PACKAGE, "", text, postedAt)
    @Test fun `cambiar una regla actualiza los apuntes de hoy de ese comercio y respeta lo editado`() = runTest {
        authorizeWithAccount()
        db.categoryDao().upsert(CategoryEntity("cafe", "Cafés", "GASTO", null, 0, false, 0))
        val seed = (repository.ingest(notification("Pago 1 EUR en Uno")) as NotificationOutcome.Registrada).recordId
        repository.createStructureFromRecord(seed, "Pago", 0..3, 14..16, NotificationDirection.GASTO,
            NotificationDefaults("General", "Detalle general"))
        now = 10 * DAY + 5_000   // «hoy» es el día 10
        val yesterday = (repository.ingest(notification("Pago 2 EUR en Bar", 9 * DAY + 1_000)) as NotificationOutcome.Registrada).recordId
        val today1 = (repository.ingest(notification("Pago 3 EUR en Bar", 10 * DAY + 1_000)) as NotificationOutcome.Registrada).recordId
        val today2 = (repository.ingest(notification("Pago 4 EUR en bar", 10 * DAY + 2_000)) as NotificationOutcome.Registrada).recordId
        val other = (repository.ingest(notification("Pago 5 EUR en Otro", 10 * DAY + 3_000)) as NotificationOutcome.Registrada).recordId
        fun tx(record: String) = kotlinx.coroutines.runBlocking {
            db.transactionDao().getById(requireNotNull(db.notificationDao().getRecord(record)?.transactionId))!!
        }
        // Retoque manual del detalle en uno de los de hoy.
        db.transactionDao().upsert(tx(today2).copy(notes = "Lo cambié yo"))

        // Nueva regla de comercio sobre apuntes creados con la regla general.
        repository.createRuleForRecord(today1, NotificationRuleValues("Bar de la esquina", "Café", "cafe"))
        assertEquals("Bar de la esquina", tx(today1).description)
        assertEquals("Café", tx(today1).notes)
        assertEquals("cafe", tx(today1).categoryId)
        assertEquals("Bar de la esquina", tx(today2).description)
        assertEquals("Lo cambié yo", tx(today2).notes)        // lo editado a mano se respeta
        assertEquals("General", tx(yesterday).description)     // otro día: no se toca
        assertEquals("General", tx(other).description)         // otro comercio: no se toca
        assertNotNull(db.notificationDao().getRecord(today2)?.ruleId)

        // Cambiar la regla vuelve a actualizar los de hoy.
        val rule = db.notificationDao().getAllRulesForBackup().single { it.variableKey == "bar" }
        repository.saveRule(NotificationRule(rule.id, rule.structureId, rule.variableKey, rule.variableDisplay,
            "Bar Pepe", rule.detail, rule.categoryId, true, rule.createdAt, rule.updatedAt))
        assertEquals("Bar Pepe", tx(today1).description)
        assertEquals("Bar Pepe", tx(today2).description)
        assertEquals("General", tx(yesterday).description)
    }

    private companion object { const val PACKAGE = "app.bank"; const val DAY = 86_400_000L }
}
