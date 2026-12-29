package com.mipatrimonio.app.data.backup

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.data.db.AccountEntity
import com.mipatrimonio.app.data.db.AccountBalanceEntity
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.db.CategoryEntity
import com.mipatrimonio.app.data.db.NotificationRecordEntity
import com.mipatrimonio.app.data.db.NotificationAuthorizationEntity
import com.mipatrimonio.app.data.db.NotificationAccountMappingEntity
import com.mipatrimonio.app.data.db.NotificationRuleEntity
import com.mipatrimonio.app.data.db.NotificationStructureEntity
import com.mipatrimonio.app.data.db.RecurringRuleEntity
import com.mipatrimonio.app.data.db.SyncPerfilEntity
import com.mipatrimonio.app.data.db.SyncPrecioEntity
import com.mipatrimonio.app.data.db.TransactionEntity
import com.mipatrimonio.app.data.db.TransferEntity
import com.mipatrimonio.app.testutil.SettingsStoreRule
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.AccountType
import com.mipatrimonio.app.domain.model.InvestmentKind
import com.mipatrimonio.app.domain.model.Transaction
import com.mipatrimonio.app.domain.model.TransactionSource
import com.mipatrimonio.app.domain.model.TransactionType
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONObject
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupTest {
    @get:Rule val settingsRule = SettingsStoreRule()
    private lateinit var db: AppDatabase

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
    }

    @After fun tearDown() = db.close()

    @Test fun `copia v14 restaura ignorando tablas antiguas`() = runBlocking {
        val decoded = BackupJson().decode(legacyV14().toByteArray())
        BackupRepository(db, settingsRule.repository, "test").restore(decoded)
        assertEquals(listOf("a"), db.accountDao().getAllForBackup().map { it.id })
        assertFalse(decoded.counts().keys.any { it in setOf("portfolio", "asset", "investment_operation", "asset_price") })
    }

    @Test fun `ida y vuelta v15`() = runBlocking {
        db.accountDao().insertAllForRestore(listOf(AccountEntity("a", "Cuenta", "CORRIENTE", "EUR", 100, false, 1, 1)))
        val repository = BackupRepository(db, settingsRule.repository, "test", clock = { 7 })
        val encoded = BackupJson().encode(repository.export())
        db.accountDao().deleteAllForRestore()
        repository.restore(BackupJson().decode(encoded))
        assertEquals(100L, db.accountDao().getAllForBackup().single().initialBalanceMinor)
    }

    @Test fun `copia v15 se restaura y no incluye tablas sync`() = runBlocking {
        db.syncDao().upsertPerfil(SyncPerfilEntity("p", "Antiguo", 0, null, "2026-01-01T00:00:00Z"))
        db.syncDao().upsertPrecios(listOf(SyncPrecioEntity("a", "2026-12-22", "1.25", "Fondos", "2026-12-22T12:00:00Z")))
        val source = legacyV14().replace("\"dbVersion\":14", "\"dbVersion\":15")
        val decoded = BackupJson().decode(source.toByteArray())
        BackupRepository(db, settingsRule.repository, "test").restore(decoded)
        assertEquals(listOf("a"), db.accountDao().getAllForBackup().map { it.id })
        assertFalse(BACKUP_TABLE_NAMES.any { it.startsWith("sync_") })
        assertTrue(db.syncDao().observePerfiles().first().isEmpty())
        assertTrue(db.syncDao().observePrecios().first().isEmpty())
    }

    @Test fun `copia v16 restaura campos de inversion con valores por defecto`() = runBlocking {
        val current = BackupData(
            1, "test", emptyMap(),
            notificationStructures = listOf(NotificationStructureEntity("s", "pkg", "Pago", "{}", "GASTO", null, null, null, true, 1, 1)),
            notificationRules = listOf(NotificationRuleEntity("r", "s", "fondo", "Fondo", null, null, null, true, 1, 1)),
            notificationRecords = listOf(NotificationRecordEntity("n", "pkg", 1, "Pago 1 EUR", 100, "EUR", "s", "r", "Fondo", "AUTOMATIZADA", null, 1)),
        )
        val root = JSONObject(BackupJson().encode(current).toString(Charsets.UTF_8)).put("dbVersion", 16)
        val tables = root.getJSONObject("tables")
        tables.getJSONArray("notification_structure").getJSONObject(0).apply { remove("target"); remove("defaultProductId") }
        tables.getJSONArray("notification_rule").getJSONObject(0).remove("productId")
        tables.getJSONArray("notification_record").getJSONObject(0).remove("syncMovementId")
        tables.getJSONArray("notification_rule").getJSONObject(0).remove("transferAccountId")
        tables.getJSONArray("notification_record").getJSONObject(0).remove("transferId")

        val decoded = BackupJson().decode(root.toString().toByteArray(Charsets.UTF_8))
        BackupRepository(db, settingsRule.repository, "test").restore(decoded)

        assertEquals("APUNTE", db.notificationDao().getStructure("s")?.target)
        assertNull(db.notificationDao().getStructure("s")?.defaultProductId)
        assertNull(db.notificationDao().getRule("r")?.productId)
        assertNull(db.notificationDao().getRecord("n")?.syncMovementId)
        assertNull(db.notificationDao().getRule("r")?.transferAccountId)
        assertNull(db.notificationDao().getRecord("n")?.transferId)
    }

    @Test fun `copia v35 conserva y valida los vinculos de transferencia`() = runBlocking {
        val repo = BackupRepository(db, settingsRule.repository, "test")
        val rule = NotificationRuleEntity("r", "s", "ana", "Ana", null, null, null, true, 1, 1, transferAccountId = "a")
        val record = NotificationRecordEntity(
            "n", "pkg", 1, "Pago 1 EUR", 100, "EUR", "s", "r", "Ana", "AUTOMATIZADA", null, 1, transferId = "t",
        )
        val data = BackupData(
            1, "test", emptyMap(),
            accounts = listOf("a", "b").map { AccountEntity(it, it, "CORRIENTE", "EUR", 0, false, 1, 1) },
            transfers = listOf(TransferEntity("t", "a", "b", 100, 100, 1, "Ana", 1, 1, null)),
            notificationStructures = listOf(
                NotificationStructureEntity("s", "pkg", "Pago", "{}", "INGRESO", null, null, null, true, 1, 1, "TRANSFERENCIA"),
            ),
            notificationRules = listOf(rule),
            notificationRecords = listOf(record),
        )
        repo.restore(data)
        val bytes = BackupJson().encode(repo.export())
        assertEquals(35, JSONObject(bytes.toString(Charsets.UTF_8)).getInt("dbVersion"))
        repo.restore(BackupJson().decode(bytes))
        assertEquals(rule, db.notificationDao().getRule("r"))
        assertEquals(record, db.notificationDao().getRecord("n"))
        for (invalid in listOf(
            data.copy(notificationRules = listOf(rule.copy(transferAccountId = "ausente"))),
            data.copy(transfers = emptyList()),
            data.copy(notificationRecords = listOf(record.copy(syncMovementId = "m"))),
        )) {
            assertTrue(runCatching { BackupValidator.validate(invalid) }.exceptionOrNull() is BackupException.InvalidData)
        }
    }

    @Test fun `ida y vuelta v17 conserva destino productos y movimiento sincronizado`() = runBlocking {
        db.notificationDao().upsertStructure(NotificationStructureEntity("s", "pkg", "Compra", "{}", "GASTO", null, null, null, true, 1, 1, "COMPRA", "p-default"))
        db.notificationDao().upsertRule(NotificationRuleEntity("r", "s", "fondo", "Fondo", null, null, null, true, 1, 1, "p-rule"))
        db.notificationDao().upsertRecord(NotificationRecordEntity("n", "pkg", 1, "Compra 1 EUR", 100, "EUR", "s", "r", "Fondo", "AUTOMATIZADA", null, 1, "m"))
        val archived = NotificationRecordEntity("a", "pkg", 2, "Aviso", null, null, null, null, null, "ARCHIVADA", null, 2)
        db.notificationDao().upsertRecord(archived)
        val repository = BackupRepository(db, settingsRule.repository, "test")
        val decoded = BackupJson().decode(BackupJson().encode(repository.export()))
        repository.restore(decoded)

        assertEquals(archived, db.notificationDao().getRecord("a"))
        assertEquals("COMPRA", db.notificationDao().getStructure("s")?.target)
        assertEquals("p-default", db.notificationDao().getStructure("s")?.defaultProductId)
        assertEquals("p-rule", db.notificationDao().getRule("r")?.productId)
        assertEquals("m", db.notificationDao().getRecord("n")?.syncMovementId)
    }

    @Test fun `copia v17 restaura cuentas con valores compartidos por defecto`() = runBlocking {
        val root = JSONObject(legacyV14()).put("dbVersion", 17)
        val decoded = BackupJson().decode(root.toString().toByteArray(Charsets.UTF_8))
        BackupRepository(db, settingsRule.repository, "test").restore(decoded)
        val account = db.accountDao().getAllForBackup().single()
        assertTrue(account.liquidity)
        assertTrue(account.useInApp)
        assertNull(account.shortName)
        assertTrue(db.accountBalanceDao().getAllForBackup().isEmpty())
    }

    @Test fun `ida y vuelta v18 conserva cuenta compartida y saldos anotados`() = runBlocking {
        db.accountDao().insertAllForRestore(
            listOf(AccountEntity("a", "Cuenta", "OTRA", "EUR", 0, false, 1, 2, "C", "Banco", 4, false, false)),
        )
        db.accountBalanceDao().insertAllForRestore(listOf(AccountBalanceEntity("b", "a", 10, 12_345, 3)))
        val repository = BackupRepository(db, settingsRule.repository, "test")
        repository.restore(BackupJson().decode(BackupJson().encode(repository.export())))
        val account = db.accountDao().getAllForBackup().single()
        assertEquals("C", account.shortName)
        assertEquals("Banco", account.institution)
        assertEquals(4, account.color)
        assertFalse(account.liquidity)
        assertFalse(account.useInApp)
        assertEquals(12_345L, db.accountBalanceDao().getAllForBackup().single().balanceMinor)
    }

    @Test fun `copia v18 restaura redondeo con valores por defecto`() = runBlocking {
        val root = JSONObject(legacyV14()).put("dbVersion", 18)
        val decoded = BackupJson().decode(root.toString().toByteArray(Charsets.UTF_8))
        BackupRepository(db, settingsRule.repository, "test").restore(decoded)

        val account = db.accountDao().getAllForBackup().single()
        assertEquals(0, account.roundUpMultiplier)
        assertNull(account.roundUpSettledAt)
        assertNull(account.roundUpLastEstimatedMinor)
        assertNull(account.roundUpLastRealMinor)
    }

    @Test fun `ida y vuelta v19 conserva configuracion y conciliacion de redondeo`() = runBlocking {
        db.accountDao().insertAllForRestore(
            listOf(AccountEntity("a", "Cuenta", "CORRIENTE", "EUR", 0, false, 1, 2,
                roundUpMultiplier = 2, roundUpSettledAt = 10, roundUpLastEstimatedMinor = 40, roundUpLastRealMinor = 42)),
        )
        db.notificationDao().upsertStructure(
            NotificationStructureEntity("s", "pkg", "Pago", "{}", "GASTO", null, null, null, true, 1, 1,
                generatesRoundUp = true),
        )
        val repository = BackupRepository(db, settingsRule.repository, "test")
        repository.restore(BackupJson().decode(BackupJson().encode(repository.export())))

        val account = db.accountDao().getAllForBackup().single()
        assertEquals(2, account.roundUpMultiplier)
        assertEquals(10L, account.roundUpSettledAt)
        assertEquals(40L, account.roundUpLastEstimatedMinor)
        assertEquals(42L, account.roundUpLastRealMinor)
        assertTrue(db.notificationDao().getStructure("s")!!.generatesRoundUp)
    }

    @Test fun `copia v19 restaura sin marca y afterRestore asigna las cuatro`() = runBlocking {
        val current = BackupData(
            1, "test", emptyMap(),
            categories = listOf(
                CategoryEntity("mp-inversiones", "Inversiones", "GASTO", null, 1, false, 0, "investment"),
                CategoryEntity("fee", "Comisión", "GASTO", "mp-inversiones", 1, false, 1, "fees"),
            ),
        )
        val root = JSONObject(BackupJson().encode(current).toString(Charsets.UTF_8)).put("dbVersion", 19)
        val rows = root.getJSONObject("tables").getJSONArray("category")
        repeat(rows.length()) { rows.getJSONObject(it).remove("investmentKind") }
        val decoded = BackupJson().decode(root.toString().toByteArray(Charsets.UTF_8))
        assertTrue(decoded.categories.all { it.investmentKind == null })
        val ledger = LedgerRepository(db)
        val service = BackupService(
            BackupRepository(db, settingsRule.repository, "test"),
            afterRestore = { ledger.ensureInvestmentCategories() },
        )

        service.restore(decoded)

        assertEquals(
            InvestmentKind.entries.toSet(),
            db.categoryDao().getAllLive().mapNotNull { it.investmentKind?.let(InvestmentKind::valueOf) }.toSet(),
        )
    }

    @Test fun `ida y vuelta v20 conserva investmentKind`() = runBlocking {
        db.categoryDao().insertAllForRestore(
            listOf(CategoryEntity("purchase", "Compra", "GASTO", null, 1, false, 0, "investment", "COMPRA")),
        )
        val repository = BackupRepository(db, settingsRule.repository, "test")

        repository.restore(BackupJson().decode(BackupJson().encode(repository.export())))

        assertEquals("COMPRA", db.categoryDao().getAllLive().single().investmentKind)
    }

    @Test fun `copia v21 restaura campos recurrentes de inversion como nulos`() = runBlocking {
        val root = JSONObject(legacyV14()).put("dbVersion", 21)
        val tables = root.getJSONObject("tables")
        tables.put("recurring_rule", org.json.JSONArray().put(JSONObject().apply {
            put("id", "r"); put("kind", "GASTO"); put("amountMinor", 100); put("currency", "EUR")
            put("accountId", "a"); put("destinationAccountId", JSONObject.NULL); put("categoryId", JSONObject.NULL)
            put("description", "Alquiler"); put("merchant", ""); put("startEpochDay", 1)
            put("periodQuantity", 1); put("periodUnit", "MES"); put("endEpochDay", JSONObject.NULL)
            put("reminder", "NO"); put("reminderCustomDays", JSONObject.NULL)
            put("lastGeneratedEpochDay", 1); put("archived", false); put("createdAt", 1); put("updatedAt", 1)
        }))
        root.getJSONObject("counts").put("recurring_rule", 1)

        val decoded = BackupJson().decode(root.toString().toByteArray(Charsets.UTF_8))
        BackupRepository(db, settingsRule.repository, "test").restore(decoded)

        val rule = db.recurringRuleDao().getAllForBackup().single()
        assertNull(rule.productId)
        assertNull(rule.units)
        assertNull(rule.commissionMinor)
    }

    @Test fun `copia v22 restaura retencion recurrente como nula`() = runBlocking {
        val root = JSONObject(legacyV14()).put("dbVersion", 22)
        root.getJSONObject("tables").put("recurring_rule", org.json.JSONArray().put(JSONObject().apply {
            put("id", "r"); put("kind", "DIVIDENDO"); put("amountMinor", 100); put("currency", "EUR")
            put("accountId", "a"); put("destinationAccountId", JSONObject.NULL); put("categoryId", JSONObject.NULL)
            put("description", "Dividendo"); put("merchant", ""); put("startEpochDay", 1)
            put("periodQuantity", 1); put("periodUnit", "MES"); put("endEpochDay", JSONObject.NULL)
            put("reminder", "NO"); put("reminderCustomDays", JSONObject.NULL)
            put("lastGeneratedEpochDay", JSONObject.NULL); put("archived", false); put("createdAt", 1); put("updatedAt", 1)
            put("productId", "p"); put("units", JSONObject.NULL); put("commissionMinor", JSONObject.NULL)
        }))
        root.getJSONObject("counts").put("recurring_rule", 1)

        BackupRepository(db, settingsRule.repository, "test").restore(
            BackupJson().decode(root.toString().toByteArray(Charsets.UTF_8)),
        )

        assertNull(db.recurringRuleDao().getAllForBackup().single().withholdingMinor)
    }

    @Test fun `ida y vuelta v23 conserva campos recurrentes de inversion`() = runBlocking {
        db.accountDao().insertAllForRestore(listOf(AccountEntity("a", "Cuenta", "CORRIENTE", "EUR", 0, false, 1, 1)))
        db.recurringRuleDao().insertAllForRestore(listOf(RecurringRuleEntity(
            "r", "COMPRA", 10_000, "EUR", "a", null, null, "Fondo", "", 1, 1, "MES",
            null, "NO", null, 1, false, 1, 1, "p", "1.25", 25, 300,
        )))
        val repository = BackupRepository(db, settingsRule.repository, "test")

        repository.restore(BackupJson().decode(BackupJson().encode(repository.export())))

        val rule = db.recurringRuleDao().getAllForBackup().single()
        assertEquals("p", rule.productId)
        assertEquals("1.25", rule.units)
        assertEquals(25L, rule.commissionMinor)
        assertEquals(300L, rule.withholdingMinor)
    }

    @Test fun `copia conserva reinversion y restaura copias antiguas como false`() = runBlocking {
        db.notificationDao().upsertStructure(NotificationStructureEntity(
            "s", "pkg", "Dividendo", "{}", "INGRESO", null, null, null, true, 1, 1,
            target = "DIVIDENDO", reinvestsDividend = true,
        ))
        val repository = BackupRepository(db, settingsRule.repository, "test")
        val encoded = BackupJson().encode(repository.export())
        assertTrue(BackupJson().decode(encoded).notificationStructures.single().reinvestsDividend)

        val root = JSONObject(encoded.toString(Charsets.UTF_8))
        root.getJSONObject("tables").getJSONArray("notification_structure").getJSONObject(0).remove("reinvestsDividend")
        val decoded = BackupJson().decode(root.toString().toByteArray(Charsets.UTF_8))
        assertFalse(decoded.notificationStructures.single().reinvestsDividend)
    }

    @Test fun `copia conserva multicuenta y copia antigua usa valores por defecto`() = runBlocking {
        db.accountDao().insertAllForRestore(
            listOf(
                AccountEntity("main", "Principal", "CORRIENTE", "EUR", 0, false, 1, 1),
                AccountEntity("joint", "Conjunta", "CORRIENTE", "EUR", 0, false, 1, 1),
            ),
        )
        db.notificationDao().insertAllAuthorizationsForRestore(
            listOf(NotificationAuthorizationEntity("app.bank", true, "main", 1, "TODAS", true)),
        )
        db.notificationDao().insertAllAccountMappingsForRestore(
            listOf(NotificationAccountMappingEntity("mapping", "app.bank", "Javier & Juan", "javier & juan", "joint", 2)),
        )
        val repository = BackupRepository(db, settingsRule.repository, "test")

        repository.restore(BackupJson().decode(BackupJson().encode(repository.export())))

        assertTrue(db.notificationDao().getAuthorizationRule("app.bank")!!.multiAccount)
        assertEquals("joint", db.notificationDao().getAllAccountMappingsForBackup().single().accountId)

        val oldRoot = JSONObject(BackupJson().encode(repository.export()).toString(Charsets.UTF_8))
        oldRoot.getJSONObject("tables").getJSONArray("notification_authorization").getJSONObject(0).remove("multiAccount")
        oldRoot.getJSONObject("tables").remove("notification_account_mapping")
        oldRoot.getJSONObject("counts").remove("notification_account_mapping")
        val old = BackupJson().decode(oldRoot.toString().toByteArray(Charsets.UTF_8))
        repository.restore(old)

        assertFalse(db.notificationDao().getAuthorizationRule("app.bank")!!.multiAccount)
        assertTrue(db.notificationDao().getAllAccountMappingsForBackup().isEmpty())
    }

    @Test fun `valida claves y referencias de asignaciones multicuenta`() {
        val account = AccountEntity("a", "Cuenta", "CORRIENTE", "EUR", 0, false, 1, 1)
        val authorization = NotificationAuthorizationEntity("app.bank", true, "a", 1)
        val first = NotificationAccountMappingEntity("one", "app.bank", "Titular", "titular", "a", 1)
        val duplicate = NotificationAccountMappingEntity("two", "app.bank", "TITULAR", "titular", "a", 2)

        assertTrue(
            runCatching {
                BackupValidator.validate(
                    BackupData(1, "test", emptyMap(), accounts = listOf(account), authorizations = listOf(authorization), notificationAccountMappings = listOf(first, duplicate)),
                )
            }.exceptionOrNull() is BackupException.InvalidData,
        )
        assertTrue(
            runCatching {
                BackupValidator.validate(
                    BackupData(1, "test", emptyMap(), accounts = listOf(account), notificationAccountMappings = listOf(first)),
                )
            }.exceptionOrNull() is BackupException.InvalidData,
        )
        assertTrue(
            runCatching {
                BackupValidator.validate(
                    BackupData(1, "test", emptyMap(), authorizations = listOf(authorization), notificationAccountMappings = listOf(first)),
                )
            }.exceptionOrNull() is BackupException.InvalidData,
        )
    }

    @Test fun `valida grupos por estructura sin restringir tipos`() {
        val account = AccountEntity("a", "Cuenta", "CORRIENTE", "EUR", 0, false, 1, 1)
        val validGroups = listOf(
            txn("ge", "GASTO"), txn("ge-child", "INGRESO", "ge"),
            txn("gg", "GASTO"), txn("gg-child", "GASTO", "gg"),
            txn("ig", "INGRESO"), txn("ig-child", "GASTO", "ig"),
            txn("ii", "INGRESO"), txn("ii-child", "INGRESO", "ii"),
            txn("mixed", "GASTO"), txn("mixed-expense", "GASTO", "mixed"),
            txn("mixed-income", "INGRESO", "mixed"),
        )
        BackupValidator.validate(
            BackupData(1, "test", emptyMap(), accounts = listOf(account), transactions = validGroups),
        )

        val invalidGroups = listOf(
            listOf(txn("orphan", "GASTO", "missing")),
            listOf(txn("self", "GASTO", "self")),
            listOf(txn("parent", "GASTO"), txn("child", "INGRESO", "parent"), txn("nested", "GASTO", "child")),
            listOf(txn("eur", "GASTO"), txn("usd", "INGRESO", "eur", currency = "USD")),
        )
        invalidGroups.forEach { transactions ->
            assertTrue(
                runCatching {
                    BackupValidator.validate(
                        BackupData(1, "test", emptyMap(), accounts = listOf(account), transactions = transactions),
                    )
                }.exceptionOrNull() is BackupException.InvalidData,
            )
        }
    }

    @Test fun `grupos de todos los tipos crean verifican y restauran sin cambios`() = runBlocking {
        val ledger = LedgerRepository(db)
        ledger.saveAccount(Account("a", "Cuenta", AccountType.CORRIENTE, "EUR", 0, false, 1))
        val combinations = listOf(
            TransactionType.GASTO to TransactionType.INGRESO,
            TransactionType.GASTO to TransactionType.GASTO,
            TransactionType.INGRESO to TransactionType.GASTO,
            TransactionType.INGRESO to TransactionType.INGRESO,
        )
        combinations.forEachIndexed { index, (parentType, childType) ->
            ledger.saveTransaction(domainTxn("parent-$index", parentType))
            ledger.saveTransaction(domainTxn("child-$index", childType))
            ledger.groupTransactions("parent-$index", listOf("child-$index"))
        }
        val sourceService = BackupService(BackupRepository(db, settingsRule.repository, "test", { 7 }))
        val password = "12345678"
        val (bytes, expected) = sourceService.create(password.toCharArray())
        sourceService.verify(bytes, password.toCharArray(), expected)
        val inspected = sourceService.inspect(bytes, password.toCharArray())
        val sourceTransactions = db.transactionDao().getAllLive().sortedBy { it.id }

        val target = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java,
        ).allowMainThreadQueries().build()
        try {
            BackupService(BackupRepository(target, settingsRule.repository, "test")).restore(inspected)
            assertEquals(sourceTransactions, target.transactionDao().getAllLive().sortedBy { it.id })
        } finally {
            bytes.fill(0)
            target.close()
        }
    }

    private fun txn(
        id: String,
        type: String,
        parentId: String? = null,
        currency: String = "EUR",
    ) = TransactionEntity(
        id, type, 100, currency, 1, "a", null, id, "", "", "MANUAL", 1, 1, parentId,
    )

    private fun domainTxn(id: String, type: TransactionType) = Transaction(
        id, type, 100, "EUR", LocalDate.of(2026, 12, 18), "a", null, id, "", "",
        TransactionSource.MANUAL, 1, 1,
    )

    private fun legacyV14() = """{
      "format":"mipatrimonio-backup","formatVersion":1,"dbVersion":14,"createdAt":1,"appVersion":"old",
      "counts":{"account":1,"category":0,"txn":0,"transfer":0,"budget":0,"budget_category":0,"recurring_rule":0,"notification_authorization":0,"pending_proposal":0,"notification_structure":0,"notification_rule":0,"notification_record":0,"portfolio":1,"asset":1,"investment_operation":1,"asset_price":1},
      "settings":{"net_worth_include_investments":true,"selected_portfolio_id":"p","neverless_account_id":"a"},
      "tables":{"account":[{"id":"a","name":"Cuenta","type":"CORRIENTE","currency":"EUR","initialBalanceMinor":100,"archived":false,"createdAt":1,"updatedAt":1}],"category":[],"txn":[],"transfer":[],"budget":[],"budget_category":[],"recurring_rule":[],"notification_authorization":[],"pending_proposal":[],"notification_structure":[],"notification_rule":[],"notification_record":[],"portfolio":[{"id":"p"}],"asset":[{"id":"as"}],"investment_operation":[{"id":"op"}],"asset_price":[{"id":"pr"}]}
    }"""
}
