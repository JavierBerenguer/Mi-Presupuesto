package com.mipatrimonio.app.data.backup

import com.mipatrimonio.app.data.db.*
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

class BackupJson {
    fun encode(data: BackupData): ByteArray {
        val tables = JSONObject()
            .putRows("account", data.accounts) { account(it) }
            .putRows("account_balance", data.accountBalances) { accountBalance(it) }
            .putRows("category", data.categories) { category(it) }
            .putRows("txn", data.transactions) { transaction(it) }
            .putRows("transfer", data.transfers) { transfer(it) }
            .putRows("budget", data.budgets) { budget(it) }
            .putRows("budget_category", data.budgetCategories) { budgetCategory(it) }
            .putRows("recurring_rule", data.recurringRules) { recurring(it) }
            .putRows("notification_authorization", data.authorizations) { authorization(it) }
            .putRows("notification_account_mapping", data.notificationAccountMappings) { accountMapping(it) }
            .putRows("pending_proposal", data.proposals) { proposal(it) }
            .putRows("notification_structure", data.notificationStructures) { notificationStructure(it) }
            .putRows("notification_rule", data.notificationRules) { notificationRule(it) }
            .putRows("notification_record", data.notificationRecords) { notificationRecord(it) }
        if (data.hasInvestments) {
            tables.putRows("investment_product", data.investmentProducts, ::product)
                .putRows("investment_movement", data.investmentMovements, ::movement)
                .putRows("investment_valuation", data.investmentValuations, ::valuation)
        }
        if (data.investmentGoals.isNotEmpty()) tables.putRows("investment_goals", data.investmentGoals, ::goals)
        val dbVersion = when {
            data.notificationStructures.any { it.target == "TRANSFERENCIA" } ||
                data.notificationRules.any { it.transferAccountId != null } ||
                data.notificationRecords.any { it.transferId != null } -> BACKUP_DB_VERSION
            data.recurringRules.any { it.deletedAt != null } -> DELETED_RULE_BACKUP_DB_VERSION
            else -> LEGACY_BACKUP_DB_VERSION
        }
        val root = JSONObject()
            .put("format", BACKUP_FORMAT)
            .put("formatVersion", data.formatVersion)
            .put("dbVersion", dbVersion)
            .put("createdAt", data.createdAt)
            .put("appVersion", data.appVersion)
            .put("counts", JSONObject(data.counts()))
            .put("settings", JSONObject(data.settings))
            .put("tables", tables)
        return root.toString().toByteArray(Charsets.UTF_8)
    }

    fun decode(bytes: ByteArray): BackupData = try {
        val root = JSONObject(bytes.toString(Charsets.UTF_8))
        if (root.optString("format") != BACKUP_FORMAT) throw BackupException.NotABackup()
        val version = root.requiredInt("formatVersion")
        if (version > BACKUP_FORMAT_VERSION || root.requiredInt("dbVersion") > BACKUP_DB_VERSION) {
            throw BackupException.NewerVersion()
        }
        val tables = root.requiredObject("tables")
        val declared = root.requiredObject("counts")
        val required = investmentTables.associateWith { INVESTMENTS_FORMAT_VERSION } + ("investment_goals" to GOALS_FORMAT_VERSION)
        for ((table, since) in required) {
            if (version >= since) {
                if (tables.getJSONArray(table).length() != declared.requiredInt(table)) {
                    throw BackupException.InvalidData("El recuento de $table no coincide")
                }
            } else if (tables.has(table) || declared.has(table)) {
                throw BackupException.InvalidData("La versión de la copia no admite inversiones")
            }
        }
        val data = BackupData(
            createdAt = root.requiredLong("createdAt"),
            appVersion = root.requiredString("appVersion"),
            settings = settings(root.requiredObject("settings")),
            accounts = tables.rows("account", ::readAccount),
            accountBalances = tables.rows("account_balance", ::readAccountBalance),
            categories = tables.rows("category", ::readCategory),
            transactions = tables.rows("txn", ::readTransaction),
            transfers = tables.rows("transfer", ::readTransfer),
            budgets = tables.rows("budget", ::readBudget),
            budgetCategories = tables.rows("budget_category", ::readBudgetCategory),
            recurringRules = tables.rows("recurring_rule", ::readRecurring),
            authorizations = tables.rows("notification_authorization", ::readAuthorization),
            notificationAccountMappings = tables.rows("notification_account_mapping", ::readAccountMapping),
            proposals = tables.rows("pending_proposal", ::readProposal),
            notificationStructures = tables.rows("notification_structure", ::readNotificationStructure),
            notificationRules = tables.rows("notification_rule", ::readNotificationRule),
            notificationRecords = tables.rows("notification_record", ::readNotificationRecord),
            investmentProducts = tables.rows("investment_product", ::readProduct),
            investmentMovements = tables.rows("investment_movement", ::readMovement),
            investmentValuations = tables.rows("investment_valuation", ::readValuation),
            investmentGoals = tables.rows("investment_goals", ::readGoals),
        )
        data.counts().forEach { (table, count) ->
            val declaredCount = if (!declared.has(table)) 0 else declared.requiredInt(table)
            if (declaredCount != count) throw BackupException.InvalidData("El recuento de $table no coincide")
        }
        data
    } catch (error: BackupException) {
        throw error
    } catch (error: Exception) {
        throw BackupException.InvalidData("La copia contiene JSON no válido: ${error.message.orEmpty()}")
    }

    private fun settings(json: JSONObject): Map<String, Any?> = buildMap {
        json.keys().forEach { key ->
            val value = json.get(key)
            put(key, when (value) {
                JSONObject.NULL -> null
                is JSONArray -> List(value.length()) { value.getString(it) }
                is String, is Boolean -> value
                is Number -> if (key == "category_catalog_version") value.toInt() else throw JSONException("Ajuste $key no válido")
                else -> throw JSONException("Ajuste $key no válido")
            })
        }
    }

    private fun goals(v: SyncAjustesEntity) = row("perfilId" to v.perfilId, "datosJson" to v.datosJson, "updatedAt" to v.updatedAt)
    private fun readGoals(j: JSONObject) = SyncAjustesEntity(j.s("perfilId"), j.s("datosJson"), j.s("updatedAt"))

    private fun product(v: SyncProductoEntity) = row(
        "id" to v.id, "perfilId" to v.perfilId, "nombre" to v.nombre, "corto" to v.corto,
        "tipo" to v.tipo, "moneda" to v.moneda, "identificador" to v.identificador,
        "deletedAt" to v.deletedAt, "updatedAt" to v.updatedAt, "fuente" to v.fuente,
        "clase" to v.clase, "entidad" to v.entidad, "codigo" to v.codigo, "extra" to v.extra,
    )

    private fun readProduct(j: JSONObject) = SyncProductoEntity(
        j.s("id"), j.s("perfilId"), j.s("nombre"), j.ns("corto"), j.s("tipo"), j.s("moneda"),
        j.ns("identificador"), j.ns("deletedAt"), j.s("updatedAt"), j.ns("fuente"),
        j.ns("clase"), j.ns("entidad"), codigo = j.ns("codigo"), extra = j.ns("extra"),
    )

    private fun movement(v: SyncMovimientoEntity) = row(
        "id" to v.id, "perfilId" to v.perfilId, "productoId" to v.productoId, "fecha" to v.fecha,
        "tipo" to v.tipo, "unidades" to v.unidades, "importeMinor" to v.importeMinor,
        "comisionMinor" to v.comisionMinor, "cuentaId" to v.cuentaId, "origen" to v.origen,
        "nota" to v.nota, "deletedAt" to v.deletedAt, "updatedAt" to v.updatedAt,
        "destinoId" to v.destinoId, "unidadesDestino" to v.unidadesDestino,
        "retencionMinor" to v.retencionMinor, "creadoAt" to v.creadoAt,
        "total" to v.total, "extra" to v.extra,
    )

    private fun readMovement(j: JSONObject) = SyncMovimientoEntity(
        j.s("id"), j.s("perfilId"), j.s("productoId"), j.integer("fecha"), j.s("tipo"),
        j.s("unidades"), j.integer("importeMinor"), j.optionalInteger("comisionMinor"),
        j.ns("cuentaId"), j.s("origen"), j.ns("nota"), j.ns("deletedAt"), j.s("updatedAt"),
        j.ns("destinoId"), j.ns("unidadesDestino"), j.optionalInteger("retencionMinor"), j.ns("creadoAt"),
        j.ns("total"), j.ns("extra"),
    )

    private fun valuation(v: SyncValoracionEntity) = row(
        "id" to v.id, "perfilId" to v.perfilId, "productoId" to v.productoId,
        "fecha" to v.fecha, "valorMinor" to v.valorMinor, "aportadoMinor" to v.aportadoMinor,
    )

    private fun readValuation(j: JSONObject) = SyncValoracionEntity(
        j.s("id"), j.s("perfilId"), j.s("productoId"), j.s("fecha"),
        valorMinor = j.integer("valorMinor"), aportadoMinor = j.optionalInteger("aportadoMinor"),
    )

    private fun JSONObject.integer(name: String) = get(name).toString().toLongOrNull()
        ?: throw BackupException.InvalidData("Se esperaba un entero en $name")

    private fun JSONObject.optionalInteger(name: String) = if (isNull(name)) null else integer(name)

    private fun account(v: AccountEntity) = row(
        "id" to v.id, "name" to v.name, "type" to v.type, "currency" to v.currency,
        "initialBalanceMinor" to v.initialBalanceMinor, "archived" to v.archived,
        "createdAt" to v.createdAt, "updatedAt" to v.updatedAt,
        "shortName" to v.shortName, "institution" to v.institution, "color" to v.color,
        "liquidity" to v.liquidity, "useInApp" to v.useInApp,
        "remoteUpdatedAt" to v.remoteUpdatedAt, "deletedAt" to v.deletedAt,
        "roundUpMultiplier" to v.roundUpMultiplier, "roundUpSettledAt" to v.roundUpSettledAt,
        "roundUpLastEstimatedMinor" to v.roundUpLastEstimatedMinor,
        "roundUpLastRealMinor" to v.roundUpLastRealMinor,
        "shareBasisPoints" to v.shareBasisPoints,
    )
    private fun accountBalance(v: AccountBalanceEntity) = row(
        "id" to v.id, "accountId" to v.accountId, "epochDay" to v.epochDay,
        "balanceMinor" to v.balanceMinor, "updatedAt" to v.updatedAt,
        "deletedAt" to v.deletedAt, "remoteUpdatedAt" to v.remoteUpdatedAt,
    )
    private fun category(v: CategoryEntity) = row(
        "id" to v.id, "name" to v.name, "kind" to v.kind, "parentId" to v.parentId,
        "colorArgb" to v.colorArgb, "archived" to v.archived, "sortOrder" to v.sortOrder, "icon" to v.icon,
        "investmentKind" to v.investmentKind,
        "deletedAt" to v.deletedAt, "updatedAt" to v.updatedAt,
    )
    private fun transaction(v: TransactionEntity) = row(
        "id" to v.id, "type" to v.type, "amountMinor" to v.amountMinor, "currency" to v.currency,
        "epochDay" to v.epochDay, "accountId" to v.accountId, "categoryId" to v.categoryId,
        "description" to v.description, "merchant" to v.merchant, "notes" to v.notes,
        "source" to v.source, "createdAt" to v.createdAt, "updatedAt" to v.updatedAt,
        "groupParentId" to v.groupParentId, "deletedAt" to v.deletedAt,
    )
    private fun transfer(v: TransferEntity) = row(
        "id" to v.id, "fromAccountId" to v.fromAccountId, "toAccountId" to v.toAccountId,
        "fromAmountMinor" to v.fromAmountMinor, "toAmountMinor" to v.toAmountMinor,
        "epochDay" to v.epochDay, "description" to v.description, "createdAt" to v.createdAt,
        "updatedAt" to v.updatedAt, "categoryId" to v.categoryId, "deletedAt" to v.deletedAt,
    )
    private fun budget(v: BudgetEntity) = row(
        "id" to v.id, "categoryId" to v.categoryId, "period" to v.period, "limitMinor" to v.limitMinor,
        "currency" to v.currency, "archived" to v.archived, "createdAt" to v.createdAt, "name" to v.name,
        "startEpochDay" to v.startEpochDay, "endEpochDay" to v.endEpochDay,
        "alertThresholdPct" to v.alertThresholdPct, "deletedAt" to v.deletedAt, "updatedAt" to v.updatedAt,
    )
    private fun budgetCategory(v: BudgetCategoryEntity) = row(
        "budgetId" to v.budgetId, "categoryId" to v.categoryId, "includeSubcategories" to v.includeSubcategories,
        "deletedAt" to v.deletedAt, "updatedAt" to v.updatedAt,
    )
    private fun recurring(v: RecurringRuleEntity) = row(
        "id" to v.id, "kind" to v.kind, "amountMinor" to v.amountMinor, "currency" to v.currency,
        "accountId" to v.accountId, "destinationAccountId" to v.destinationAccountId, "categoryId" to v.categoryId,
        "description" to v.description, "merchant" to v.merchant, "startEpochDay" to v.startEpochDay,
        "periodQuantity" to v.periodQuantity, "periodUnit" to v.periodUnit, "endEpochDay" to v.endEpochDay,
        "reminder" to v.reminder, "reminderCustomDays" to v.reminderCustomDays,
        "lastGeneratedEpochDay" to v.lastGeneratedEpochDay, "archived" to v.archived,
        "createdAt" to v.createdAt, "updatedAt" to v.updatedAt,
        "productId" to v.productId, "units" to v.units, "commissionMinor" to v.commissionMinor,
        "withholdingMinor" to v.withholdingMinor, "deletedAt" to v.deletedAt,
    )
    private fun authorization(v: NotificationAuthorizationEntity) = row(
        "packageName" to v.packageName, "authorized" to v.authorized, "accountId" to v.accountId,
        "createdAt" to v.createdAt, "autoConfirmMode" to v.autoConfirmMode, "multiAccount" to v.multiAccount,
    )
    private fun accountMapping(v: NotificationAccountMappingEntity) = row(
        "id" to v.id, "packageName" to v.packageName, "keyText" to v.keyText,
        "keyNormalized" to v.keyNormalized, "accountId" to v.accountId, "createdAt" to v.createdAt,
    )
    private fun proposal(v: PendingProposalEntity) = row(
        "id" to v.id, "packageName" to v.packageName, "accountId" to v.accountId, "kind" to v.kind,
        "amountMinor" to v.amountMinor, "currency" to v.currency, "merchant" to v.merchant,
        "confidence" to v.confidence, "parserId" to v.parserId, "postedAt" to v.postedAt,
        "status" to v.status, "resultingTransactionId" to v.resultingTransactionId, "createdAt" to v.createdAt,
    )
    private fun notificationStructure(v: NotificationStructureEntity) = row(
        "id" to v.id, "packageName" to v.packageName, "name" to v.name, "template" to v.template,
        "direction" to v.direction, "defaultTitle" to v.defaultTitle, "defaultDetail" to v.defaultDetail,
        "defaultCategoryId" to v.defaultCategoryId, "enabled" to v.enabled, "createdAt" to v.createdAt, "updatedAt" to v.updatedAt,
        "target" to v.target, "defaultProductId" to v.defaultProductId,
        "generatesRoundUp" to v.generatesRoundUp, "isRoundUpInvestment" to v.isRoundUpInvestment,
        "reinvestsDividend" to v.reinvestsDividend,
    )
    private fun notificationRule(v: NotificationRuleEntity) = row(
        "id" to v.id, "structureId" to v.structureId, "variableKey" to v.variableKey, "variableDisplay" to v.variableDisplay,
        "title" to v.title, "detail" to v.detail, "categoryId" to v.categoryId, "enabled" to v.enabled,
        "createdAt" to v.createdAt, "updatedAt" to v.updatedAt,
        "productId" to v.productId, "transferAccountId" to v.transferAccountId,
    )
    private fun notificationRecord(v: NotificationRecordEntity) = row(
        "id" to v.id, "packageName" to v.packageName, "postedAt" to v.postedAt, "text" to v.text,
        "amountMinor" to v.amountMinor, "currency" to v.currency, "structureId" to v.structureId, "ruleId" to v.ruleId,
        "variableText" to v.variableText, "status" to v.status, "transactionId" to v.transactionId, "createdAt" to v.createdAt,
        "syncMovementId" to v.syncMovementId, "transferId" to v.transferId,
    )

    private fun readAccount(j: JSONObject) = AccountEntity(
        j.s("id"), j.s("name"), j.s("type"), j.s("currency"), j.l("initialBalanceMinor"),
        j.b("archived"), j.l("createdAt"), j.l("updatedAt"), j.ns("shortName"),
        j.ns("institution"), j.ni("color"), j.ob("liquidity", true), j.ob("useInApp", true),
        j.ns("remoteUpdatedAt"), j.nl("deletedAt"), j.oi("roundUpMultiplier", 0),
        j.nl("roundUpSettledAt"), j.nl("roundUpLastEstimatedMinor"), j.nl("roundUpLastRealMinor"),
        j.oi("shareBasisPoints", 10_000),
    )
    private fun readAccountBalance(j: JSONObject) = AccountBalanceEntity(
        j.s("id"), j.s("accountId"), j.l("epochDay"), j.l("balanceMinor"),
        j.l("updatedAt"), j.nl("deletedAt"), j.ns("remoteUpdatedAt"),
    )
    private fun readCategory(j: JSONObject) = CategoryEntity(j.s("id"), j.s("name"), j.s("kind"), j.ns("parentId"), j.l("colorArgb"), j.b("archived"), j.i("sortOrder"), j.ns("icon"), j.ns("investmentKind"), j.nl("deletedAt"), j.ol("updatedAt", 0))
    private fun readTransaction(j: JSONObject) = TransactionEntity(j.s("id"), j.s("type"), j.l("amountMinor"), j.s("currency"), j.l("epochDay"), j.s("accountId"), j.ns("categoryId"), j.s("description"), j.s("merchant"), j.s("notes"), j.s("source"), j.l("createdAt"), j.l("updatedAt"), j.ns("groupParentId"), j.nl("deletedAt"))
    private fun readTransfer(j: JSONObject) = TransferEntity(j.s("id"), j.s("fromAccountId"), j.s("toAccountId"), j.l("fromAmountMinor"), j.l("toAmountMinor"), j.l("epochDay"), j.s("description"), j.l("createdAt"), j.l("updatedAt"), j.ns("categoryId"), j.nl("deletedAt"))
    private fun readBudget(j: JSONObject) = BudgetEntity(j.s("id"), j.ns("categoryId"), j.s("period"), j.l("limitMinor"), j.s("currency"), j.b("archived"), j.l("createdAt"), j.os("name", ""), j.ol("startEpochDay", 0), j.nl("endEpochDay"), j.oi("alertThresholdPct", 90), j.nl("deletedAt"), j.ol("updatedAt", j.l("createdAt")))
    private fun readBudgetCategory(j: JSONObject) = BudgetCategoryEntity(j.s("budgetId"), j.s("categoryId"), j.b("includeSubcategories"), j.nl("deletedAt"), j.ol("updatedAt", 0))
    private fun readRecurring(j: JSONObject) = RecurringRuleEntity(j.s("id"), j.s("kind"), j.l("amountMinor"), j.s("currency"), j.s("accountId"), j.ns("destinationAccountId"), j.ns("categoryId"), j.s("description"), j.s("merchant"), j.l("startEpochDay"), j.i("periodQuantity"), j.s("periodUnit"), j.nl("endEpochDay"), j.s("reminder"), j.ni("reminderCustomDays"), j.nl("lastGeneratedEpochDay"), j.ob("archived", false), j.l("createdAt"), j.l("updatedAt"), j.ns("productId"), j.ns("units"), j.nl("commissionMinor"), j.nl("withholdingMinor"), j.nl("deletedAt"))
    private fun readAuthorization(j: JSONObject) = NotificationAuthorizationEntity(j.s("packageName"), j.b("authorized"), j.ns("accountId"), j.l("createdAt"), j.os("autoConfirmMode", "OFF"), j.ob("multiAccount", false))
    private fun readAccountMapping(j: JSONObject) = NotificationAccountMappingEntity(
        j.s("id"), j.s("packageName"), j.s("keyText"), j.s("keyNormalized"), j.s("accountId"), j.l("createdAt"),
    )
    private fun readProposal(j: JSONObject) = PendingProposalEntity(j.s("id"), j.s("packageName"), j.ns("accountId"), j.s("kind"), j.l("amountMinor"), j.s("currency"), j.ns("merchant"), j.s("confidence"), j.s("parserId"), j.l("postedAt"), j.s("status"), j.ns("resultingTransactionId"), j.l("createdAt"))
    private fun readNotificationStructure(j: JSONObject) = NotificationStructureEntity(j.s("id"), j.s("packageName"), j.s("name"), j.s("template"), j.s("direction"), j.ns("defaultTitle"), j.ns("defaultDetail"), j.ns("defaultCategoryId"), j.b("enabled"), j.l("createdAt"), j.l("updatedAt"), j.os("target", "APUNTE"), j.ns("defaultProductId"), j.ob("generatesRoundUp", false), j.ob("isRoundUpInvestment", false), j.ob("reinvestsDividend", false))
    private fun readNotificationRule(j: JSONObject) = NotificationRuleEntity(
        j.s("id"), j.s("structureId"), j.s("variableKey"), j.s("variableDisplay"), j.ns("title"), j.ns("detail"),
        j.ns("categoryId"), j.b("enabled"), j.l("createdAt"), j.l("updatedAt"), j.ns("productId"), j.ns("transferAccountId"),
    )
    private fun readNotificationRecord(j: JSONObject) = NotificationRecordEntity(
        j.s("id"), j.s("packageName"), j.l("postedAt"), j.s("text"), j.nl("amountMinor"), j.ns("currency"),
        j.ns("structureId"), j.ns("ruleId"), j.ns("variableText"), j.s("status"), j.ns("transactionId"),
        j.l("createdAt"), j.ns("syncMovementId"), j.ns("transferId"),
    )
}

private fun row(vararg pairs: Pair<String, Any?>) = JSONObject().apply { pairs.forEach { (k, v) -> put(k, v ?: JSONObject.NULL) } }
private fun <T> JSONObject.putRows(name: String, values: List<T>, encode: (T) -> JSONObject) = apply {
    put(name, JSONArray().apply { values.forEach { put(encode(it)) } })
}
private fun <T> JSONObject.rows(name: String, decode: (JSONObject) -> T): List<T> {
    val array = optJSONArray(name) ?: JSONArray()
    return List(array.length()) { decode(array.getJSONObject(it)) }
}
private fun JSONObject.requiredObject(name: String) = getJSONObject(name)
private fun JSONObject.requiredString(name: String) = getString(name)
private fun JSONObject.requiredInt(name: String) = getInt(name)
private fun JSONObject.requiredLong(name: String) = getLong(name)
private fun JSONObject.s(name: String) = getString(name)
private fun JSONObject.l(name: String) = getLong(name)
private fun JSONObject.i(name: String) = getInt(name)
private fun JSONObject.b(name: String) = getBoolean(name)
private fun JSONObject.ns(name: String): String? = if (!has(name) || isNull(name)) null else getString(name)
private fun JSONObject.nl(name: String): Long? = if (!has(name) || isNull(name)) null else getLong(name)
private fun JSONObject.ni(name: String): Int? = if (!has(name) || isNull(name)) null else getInt(name)
private fun JSONObject.os(name: String, default: String) = if (!has(name) || isNull(name)) default else getString(name)
private fun JSONObject.ol(name: String, default: Long) = if (!has(name) || isNull(name)) default else getLong(name)
private fun JSONObject.oi(name: String, default: Int) = if (!has(name) || isNull(name)) default else getInt(name)
private fun JSONObject.ob(name: String, default: Boolean) = if (!has(name) || isNull(name)) default else getBoolean(name)
