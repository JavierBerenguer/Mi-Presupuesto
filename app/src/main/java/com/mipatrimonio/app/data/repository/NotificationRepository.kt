package com.mipatrimonio.app.data.repository

import androidx.room.withTransaction
import com.mipatrimonio.app.data.db.*
import com.mipatrimonio.app.data.sync.LOCAL_PROFILE
import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.Transaction
import com.mipatrimonio.app.domain.model.TransactionSource
import com.mipatrimonio.app.domain.model.TransactionType
import com.mipatrimonio.app.domain.model.Transfer
import com.mipatrimonio.app.domain.calc.BalanceCalculator
import com.mipatrimonio.app.domain.calc.RoundUpCalculator
import com.mipatrimonio.app.domain.notifications.*
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart

/** [mostlyNewMerchants]: lo que falta por definir está sobre todo entre los comercios que usan la regla general. */
data class UndefinedAutomation(val notifications: Int = 0, val merchants: Int = 0, val mostlyNewMerchants: Boolean = false) {
    val isEmpty: Boolean get() = notifications == 0 && merchants == 0
}

class NotificationRepository(
    private val db: AppDatabase,
    @Suppress("UNUSED_PARAMETER") engine: NotificationEngine,
    private val clock: () -> Long = System::currentTimeMillis,
    private val idFactory: () -> String = { UUID.randomUUID().toString() },
    initialDiagnosticTextEnabled: Boolean = false,
    private val persistDiagnosticTextEnabled: (Boolean) -> Unit = {},
    private val zoneId: ZoneId = ZoneId.systemDefault(),
    private val saveAutoTransaction: suspend (Transaction) -> Unit = LedgerRepository(db, clock)::saveTransaction,
    private val hasSyncSession: suspend () -> Boolean = { false },
    private val localOnly: suspend () -> Boolean = { false },
    private val createInvestmentPurchase: suspend (String, java.time.LocalDate, Long, String?, String?) -> String =
        { _, _, _, _, _ -> throw IllegalStateException("No hay una sesión de sincronización activa") },
    private val createInvestmentDividend: suspend (String, java.time.LocalDate, Long, String?, String?) -> String =
        { _, _, _, _, _ -> throw IllegalStateException("No hay una sesión de sincronización activa") },
) {
    private val dao = db.notificationDao()
    private val diagnosticTextState = MutableStateFlow(initialDiagnosticTextEnabled)

    val authorizationRules: Flow<List<AuthorizationRule>> = dao.observeAuthorizationRules().map { rows -> rows.map { it.toDomain() } }
    val accountMappings: Flow<List<NotificationAccountMapping>> =
        dao.observeAccountMappings().map { rows -> rows.map { it.toDomain() } }
    val pendingProposals: Flow<List<PendingProposal>> = dao.observePendingProposals().map { rows -> rows.map { it.toDomain() } }
    val diagnostics: Flow<List<NotificationDiagnostic>> = dao.observeDiagnostics().onStart { pruneDiagnostics() }
        .map { rows -> rows.map { it.toDomain() } }
    val structures: Flow<List<NotificationStructure>> =
        dao.observeStructures().map { rows -> rows.mapNotNull { runCatching { it.toDomain() }.getOrNull() } }
    val merchantsUsingStructureDefaults: Flow<List<MerchantUsingStructureDefaults>> = combine(
        dao.observeRecordsUsingStructureDefaults(),
        dao.observeEnabledRules(),
        structures,
    ) { records, enabledRules, currentStructures ->
        val enabledKeys = enabledRules.map { it.structureId to it.variableKey }.toSet()
        val structuresById = currentStructures.associateBy(NotificationStructure::id)
        records.groupBy { record -> requireNotNull(record.structureId) to normalizeVariable(requireNotNull(record.variableText)) }
            .mapNotNull { (key, groupedRecords) ->
                if (key in enabledKeys) return@mapNotNull null
                val latest = groupedRecords.maxWithOrNull(compareBy<NotificationRecordEntity> { it.postedAt }.thenBy { it.createdAt })
                    ?: return@mapNotNull null
                val structure = structuresById[key.first] ?: return@mapNotNull null
                MerchantUsingStructureDefaults(
                    recordId = latest.id,
                    structureId = structure.id,
                    variableKey = key.second,
                    variableText = requireNotNull(latest.variableText),
                    structureName = structure.name,
                    packageName = latest.packageName,
                    transactionCount = groupedRecords.size,
                    latestPostedAt = latest.postedAt,
                    latestAmountMinor = requireNotNull(latest.amountMinor),
                    currency = requireNotNull(latest.currency),
                )
            }.sortedByDescending(MerchantUsingStructureDefaults::latestPostedAt)
    }
    /** Lo que la app no sabe clasificar sola y espera a que la persona lo defina. */
    val undefinedAutomation: Flow<UndefinedAutomation> = combine(
        dao.observeRecordsByStatus(NotificationRecordStatus.PENDIENTE_ESTRUCTURA.name),
        dao.observeRecordsByStatus(NotificationRecordStatus.PENDIENTE_REGLA.name),
        merchantsUsingStructureDefaults,
    ) { withoutStructure, withoutRule, usingDefaults ->
        val pendingMerchants = withoutRule.map { it.structureId to it.variableText?.let(::normalizeVariable) }.toSet()
        val newMerchants = usingDefaults.map { it.structureId to it.variableKey }.toSet()
        UndefinedAutomation(
            notifications = withoutStructure.size,
            merchants = (pendingMerchants + newMerchants).size,
            mostlyNewMerchants = withoutStructure.isEmpty() && (newMerchants - pendingMerchants).size > pendingMerchants.size,
        )
    }
    val diagnosticTextEnabled: Flow<Boolean> = diagnosticTextState

    fun records(status: NotificationRecordStatus): Flow<List<NotificationRecord>> =
        dao.observeRecordsByStatus(status.name).map { rows -> rows.map { it.toDomain() } }
    fun rules(structureId: String): Flow<List<NotificationRule>> =
        dao.observeRules(structureId).map { rows -> rows.map { it.toDomain() } }

    suspend fun ensureKnown(packageName: String) = db.withTransaction {
        val value = packageName.trim()
        require(value.isNotEmpty()) { "El paquete de la aplicación es obligatorio" }
        if (dao.getAuthorizationRule(value) == null) dao.upsertAuthorizationRule(NotificationAuthorizationEntity(value, false, null, clock()))
    }

    suspend fun setAuthorized(packageName: String, authorized: Boolean, accountId: String?) = db.withTransaction {
        val value = packageName.trim()
        require(value.isNotEmpty()) { "El paquete de la aplicación es obligatorio" }
        val existing = dao.getAuthorizationRule(value)
        val mode = if (authorized && (existing == null || existing.autoConfirmMode == AutoConfirmMode.OFF.name)) AutoConfirmMode.TODAS.name
        else existing?.autoConfirmMode ?: AutoConfirmMode.OFF.name
        val cleanAccountId = accountId.clean()
        requireEligibleAccount(cleanAccountId)
        dao.upsertAuthorizationRule(
            NotificationAuthorizationEntity(
                value,
                authorized,
                cleanAccountId,
                existing?.createdAt ?: clock(),
                mode,
                existing?.multiAccount ?: false,
            ),
        )
    }
    suspend fun updateAuthorized(packageName: String, authorized: Boolean) = db.withTransaction {
        dao.getAuthorizationRule(packageName)?.let {
            val mode = if (authorized && !it.authorized && it.autoConfirmMode == AutoConfirmMode.OFF.name) AutoConfirmMode.TODAS.name else it.autoConfirmMode
            dao.upsertAuthorizationRule(it.copy(authorized = authorized, autoConfirmMode = mode))
        }
    }
    suspend fun updateAccount(packageName: String, accountId: String?) = db.withTransaction {
        val cleanAccountId = accountId.clean()
        requireEligibleAccount(cleanAccountId)
        dao.getAuthorizationRule(packageName)?.let { dao.upsertAuthorizationRule(it.copy(accountId = cleanAccountId)) }
        reprocessPendingLocked()
    }

    suspend fun updateMultiAccount(packageName: String, enabled: Boolean) = db.withTransaction {
        val authorization = requireNotNull(dao.getAuthorizationRule(packageName)) { "La aplicación no existe" }
        require(authorization.authorized) { "La aplicación no está autorizada" }
        dao.upsertAuthorizationRule(authorization.copy(multiAccount = enabled))
        reprocessPendingLocked()
    }

    suspend fun addAccountMapping(packageName: String, keyText: String, accountId: String): NotificationAccountMapping =
        db.withTransaction {
            val authorization = requireNotNull(dao.getAuthorizationRule(packageName)) { "La aplicación no existe" }
            require(authorization.authorized) { "La aplicación no está autorizada" }
            val normalized = normalizeAccountKey(keyText)
            require(normalized.isNotEmpty()) { "El texto clave es obligatorio" }
            require(dao.getAccountMapping(packageName, normalized) == null) {
                "Ya existe una asignación con ese texto clave"
            }
            requireEligibleAccount(accountId)
            val mapping = NotificationAccountMappingEntity(
                id = idFactory(),
                packageName = packageName,
                keyText = keyText.trim(),
                keyNormalized = normalized,
                accountId = accountId,
                createdAt = clock(),
            )
            dao.insertAccountMapping(mapping)
            reprocessPendingLocked()
            mapping.toDomain()
        }

    suspend fun removeAccountMapping(packageName: String, id: String) = db.withTransaction {
        requireNotNull(dao.getAuthorizationRule(packageName)) { "La aplicación no existe" }
        dao.deleteAccountMapping(packageName, id)
        reprocessPendingLocked()
    }

    private suspend fun requireEligibleAccount(accountId: String?) {
        if (accountId == null) return
        val account = db.accountDao().getById(accountId) ?: throw IllegalArgumentException("La cuenta no existe")
        require(account.useInApp) { "La cuenta no está disponible para notificaciones" }
    }
    suspend fun updateAutoConfirmMode(packageName: String, mode: AutoConfirmMode) = db.withTransaction {
        dao.getAuthorizationRule(packageName)?.let { dao.upsertAuthorizationRule(it.copy(autoConfirmMode = mode.name)) }
    }

    fun setDiagnosticTextEnabled(enabled: Boolean) { persistDiagnosticTextEnabled(enabled); diagnosticTextState.value = enabled }
    suspend fun clearDiagnostics() = dao.clearDiagnostics()
    suspend fun pruneDiagnostics() = db.withTransaction {
        val now = clock()
        dao.clearExpiredSamples(now.saturatedMinus(SAMPLE_RETENTION_MILLIS))
        dao.deleteDiagnosticsOlderThan(now.saturatedMinus(DIAGNOSTIC_RETENTION_MILLIS))
        dao.trimDiagnostics(MAX_DIAGNOSTICS)
        dao.deleteDiscardedRecordsOlderThan(now.saturatedMinus(DISCARDED_RETENTION_MILLIS))
    }

    suspend fun ingest(notification: BankNotification): NotificationOutcome = db.withTransaction {
        ingestLocked(notification)
    }

    suspend fun ingestWithPendingAlert(
        notification: BankNotification,
    ): Pair<NotificationOutcome, PendingAutomationAlert?> = db.withTransaction {
        val outcome = ingestLocked(notification)
        outcome to if (outcome is NotificationOutcome.Registrada) pendingAlertForLocked(outcome.recordId) else null
    }

    private suspend fun ingestLocked(notification: BankNotification): NotificationOutcome {
        val authorization = dao.getAuthorizationRule(notification.packageName)
        if (authorization?.authorized != true) return NotificationOutcome.AppNoAutorizada
        val rawText = listOf(notification.title, notification.text).map(String::trim).filter(String::isNotEmpty)
            .distinctBy { normalizeNotificationText(it) }.joinToString("\n")
        if (rawText.isBlank()) return rejectWithoutRecord(notification, NoInterpretableReason.SIN_TEXTO, false)
        val amounts = NotificationAmountRecognizer.findAll(rawText)
        if (containsAuthenticationContent(rawText)) {
            return rejectWithoutRecord(notification, NoInterpretableReason.CONTENIDO_SENSIBLE, amounts.isNotEmpty())
        }
        val sanitized = sanitizeNotificationText(rawText, amounts.map { it.range })
        val amount = NotificationAmountRecognizer.first(sanitized)
        val selected = selectStructure(notification.packageName, sanitized)
        if (selected == null) {
            val skeleton = notificationSkeleton(sanitized)
            val archived = dao.getArchivedRecords(notification.packageName).firstOrNull {
                notificationSkeleton(it.text) == skeleton
            }
            if (archived != null) {
                if (notification.postedAt >= archived.postedAt) {
                    dao.upsertRecord(archived.copy(postedAt = notification.postedAt, text = sanitized,
                        amountMinor = amount?.amountMinor, currency = amount?.currency))
                }
                saveDiagnostic(notification, DiagnosticOutcome.ARCHIVADA, null, amount != null)
                return NotificationOutcome.Archivada(archived.id)
            }
        }
        val from = notification.postedAt.saturatedMinus(NotificationEngine.DEDUPLICATION_WINDOW_MILLIS)
        val to = notification.postedAt.saturatedPlus(NotificationEngine.DEDUPLICATION_WINDOW_MILLIS)
        val duplicate = dao.getRecordsBetween(notification.packageName, from, to).firstOrNull {
            it.text == sanitized && it.amountMinor == amount?.amountMinor && it.currency == amount?.currency
        }
        if (duplicate != null) {
            dao.upsertRecord(NotificationRecordEntity(idFactory(), notification.packageName, notification.postedAt, sanitized,
                amount?.amountMinor, amount?.currency, null, null, null, NotificationRecordStatus.DUPLICADA.name, null, clock()))
            saveDiagnostic(notification, DiagnosticOutcome.DUPLICADA, null, amount != null)
            return NotificationOutcome.Duplicada(duplicate.id)
        }
        val initial = NotificationRecordEntity(idFactory(), notification.packageName, notification.postedAt, sanitized,
            amount?.amountMinor, amount?.currency, null, null, null, NotificationRecordStatus.PENDIENTE_ESTRUCTURA.name, null, clock())
        val resolved = resolveRecord(initial, authorization) { selected }
        dao.upsertRecord(resolved)
        saveDiagnostic(notification, if (resolved.status == NotificationRecordStatus.AUTOMATIZADA.name) DiagnosticOutcome.AUTO_CONFIRMADA else DiagnosticOutcome.PENDIENTE, null, amount != null)
        return NotificationOutcome.Registrada(resolved.id, enumValueOf(resolved.status))
    }

    suspend fun pendingAlertFor(recordId: String): PendingAutomationAlert? = db.withTransaction {
        pendingAlertForLocked(recordId)
    }

    private suspend fun pendingAlertForLocked(recordId: String): PendingAutomationAlert? {
        val record = dao.getRecord(recordId) ?: return null
        var newMerchant: NewMerchantAlert? = null
        val shouldAlert = when {
            record.status == NotificationRecordStatus.PENDIENTE_ESTRUCTURA.name -> true
            record.status == NotificationRecordStatus.PENDIENTE_REGLA.name &&
                record.structureId?.let { dao.getStructure(it) }?.target in INVESTMENT_TARGETS -> true
            record.status == NotificationRecordStatus.AUTOMATIZADA.name &&
                record.ruleId == null && (record.transactionId != null || record.syncMovementId != null) &&
                record.structureId != null && record.variableText != null -> {
                val key = requireNotNull(record.structureId) to normalizeVariable(requireNotNull(record.variableText))
                val isFirst = dao.getRecordsUsingStructureDefaults().count {
                    (it.structureId to normalizeVariable(requireNotNull(it.variableText))) == key
                } == 1
                if (isFirst) {
                    // Primer apunte de este comercio con la regla general de la estructura: el aviso lo nombra.
                    dao.getStructure(key.first)?.let { structure ->
                        newMerchant = NewMerchantAlert(record.id, requireNotNull(record.variableText), structure.name, key.first, key.second)
                    }
                }
                isFirst
            }
            else -> false
        }
        if (!shouldAlert) return null

        val generalRecords = dao.getRecordsUsingStructureDefaults()
        val enabledKeys = dao.getEnabledRules().map { it.structureId to it.variableKey }.toSet()
        val newMerchantCount = generalRecords
            .map { requireNotNull(it.structureId) to normalizeVariable(requireNotNull(it.variableText)) }
            .distinct()
            .count { it !in enabledKeys } + dao.getPendingRecords().mapNotNull { pending ->
                val isMissingPurchase = pending.status == NotificationRecordStatus.PENDIENTE_REGLA.name &&
                    pending.structureId?.let { dao.getStructure(it) }?.target in INVESTMENT_TARGETS
                if (isMissingPurchase && pending.structureId != null && pending.variableText != null) {
                    pending.structureId to normalizeVariable(pending.variableText)
                } else null
            }.distinct().count()
        return PendingAutomationAlert(
            pendingStructureCount = dao.countPendingStructures(),
            newMerchantCount = newMerchantCount,
            newMerchant = newMerchant,
        )
    }

    suspend fun previewFromRecord(
        recordId: String, keyRange: IntRange, variableRange: IntRange, direction: NotificationDirection,
        defaults: NotificationDefaults = NotificationDefaults(), ruleValues: NotificationRuleValues = NotificationRuleValues(),
        target: NotificationTarget = NotificationTarget.APUNTE,
        amountRange: IntRange? = null,
    ): NotificationPreview = db.withTransaction {
        val record = requireNotNull(dao.getRecord(recordId)) { "El registro no existe" }
        preview(record, NotificationTemplateBuilder.build(record.text, keyRange, variableRange, amountRange), direction, defaults, ruleValues, target)
    }

    suspend fun createStructureFromRecord(
        recordId: String, name: String, keyRange: IntRange, variableRange: IntRange, direction: NotificationDirection,
        defaults: NotificationDefaults = NotificationDefaults(), ruleValues: NotificationRuleValues = NotificationRuleValues(),
        target: NotificationTarget = NotificationTarget.APUNTE,
        generatesRoundUp: Boolean = false, isRoundUpInvestment: Boolean = false,
        reinvestsDividend: Boolean = false,
        amountRange: IntRange? = null,
    ): NotificationStructure = db.withTransaction {
        val record = requireNotNull(dao.getRecord(recordId)) { "El registro no existe" }
        val result = preview(record, NotificationTemplateBuilder.build(record.text, keyRange, variableRange, amountRange), direction, defaults, ruleValues, target)
        val now = clock()
        val structure = NotificationStructure(idFactory(), record.packageName, name.trim().also { require(it.isNotEmpty()) { "El nombre es obligatorio" } },
            result.template, direction, defaults.title.clean(), defaults.detail.clean(), defaults.categoryId.clean(), true, now, now,
            target, defaults.defaultProductId.clean(), generatesRoundUp && target == NotificationTarget.APUNTE,
            isRoundUpInvestment && target == NotificationTarget.COMPRA,
            reinvestsDividend && target == NotificationTarget.DIVIDENDO)
        dao.upsertStructure(structure.toEntity())
        val rule = NotificationRule(idFactory(), structure.id, normalizeVariable(result.variableText), result.variableText,
            ruleValues.title.clean(), ruleValues.detail.clean(), ruleValues.categoryId.clean(), true, now, now,
            ruleValues.productId.clean(), ruleValues.transferAccountId.clean().takeIf { target == NotificationTarget.TRANSFERENCIA })
        dao.upsertRule(rule.toEntity())
        dao.upsertRecord(resolveRecord(record, requireNotNull(dao.getAuthorizationRule(record.packageName))))
        reprocessPendingLocked()
        structure
    }

    suspend fun createRuleForRecord(recordId: String, values: NotificationRuleValues): NotificationRule = db.withTransaction {
        val record = requireNotNull(dao.getRecord(recordId)) { "El registro no existe" }
        val structureId = requireNotNull(record.structureId) { "El registro no tiene una estructura" }
        val display = requireNotNull(record.variableText) { "El registro no tiene texto variable" }
        val now = clock()
        val key = normalizeVariable(display)
        val existing = dao.getRuleForKey(structureId, key)
        val rule = NotificationRule(existing?.id ?: idFactory(), structureId, key, display,
            values.title.clean(), values.detail.clean(), values.categoryId.clean(), true, existing?.createdAt ?: now, now,
            values.productId.clean(), values.transferAccountId.clean())
        dao.upsertRule(rule.toEntity())
        applyRuleToRecords(existing?.toDomain(), rule, record.id)
        reprocessPendingLocked()
        rule
    }

    fun structureRecords(id: String): Flow<List<NotificationRecord>> =
        dao.observeStructureRecords(id).map { rows -> rows.map { it.toDomain() } }

    suspend fun saveTemplate(revision: TemplateRevision, exampleId: String, template: NotificationTemplate) =
        db.withTransaction {
            val id = revision.structure.id
            val structure = requireNotNull(dao.getStructure(id))
            val rules = dao.getStructureRules(id)
            val records = dao.getStructureRecords(id)
            val current = TemplateRevision(structure.toDomain(), rules.map { it.toDomain() }, records.map { it.toDomain() })
            require(current == revision)
            val effect = current.effect(exampleId, template)
            require(effect.problem == null)
            val now = clock()
            dao.upsertStructure(structure.copy(template = NotificationTemplateJson.encode(template), updatedAt = now))
            for (record in records) {
                val variable = effect.variables[record.id] ?: continue
                if (variable != record.variableText) dao.upsertRecord(record.copy(variableText = variable))
            }
            // Libera las claves únicas antes de intercambiar nombres entre reglas.
            val changing = rules.filter { it.id in effect.renames }
            changing.forEach { dao.upsertRule(it.copy(variableKey = UUID.randomUUID().toString())) }
            changing.forEach { rule ->
                val display = effect.renames.getValue(rule.id)
                dao.upsertRule(rule.copy(variableKey = normalizeVariable(display), variableDisplay = display, updatedAt = now))
            }
            reprocessPendingLocked()
        }

    suspend fun saveStructure(value: NotificationStructure) = db.withTransaction {
        dao.upsertStructure(
            value.copy(
                generatesRoundUp = value.generatesRoundUp && value.target == NotificationTarget.APUNTE,
                isRoundUpInvestment = value.isRoundUpInvestment && value.target == NotificationTarget.COMPRA,
                reinvestsDividend = value.reinvestsDividend && value.target == NotificationTarget.DIVIDENDO,
                updatedAt = clock(),
            ).toEntity(),
        )
        reprocessPendingLocked()
    }
    suspend fun saveRule(value: NotificationRule) = db.withTransaction {
        val previous = dao.getRule(value.id)?.toDomain()
        val saved = value.copy(variableKey = normalizeVariable(value.variableDisplay), updatedAt = clock())
        dao.upsertRule(saved.toEntity()); applyRuleToRecords(previous, saved); reprocessPendingLocked()
    }

    /**
     * Al crear o cambiar una regla, la aplica a lo que ya se anotó **hoy** con ese nombre en esa estructura, tanto si
     * seguía la regla como si se creó con la general. Campo a campo, solo si el campo sigue como lo dejó la regla
     * anterior: lo que se editó a mano se respeta. Con cuenta en una estructura de transferencias, los apuntes pasan a
     * ser transferencias, también el de [sourceId] (la notificación desde la que se crea la regla) aunque no sea de hoy.
     * Quitar la cuenta no toca lo ya anotado.
     */
    private suspend fun applyRuleToRecords(previous: NotificationRule?, rule: NotificationRule, sourceId: String? = null) {
        if (!rule.enabled) return
        val structure = dao.getStructure(rule.structureId)?.let { runCatching { it.toDomain() }.getOrNull() } ?: return
        val today = Instant.ofEpochMilli(clock()).atZone(zoneId).toLocalDate()
        val from = today.atStartOfDay(zoneId).toInstant().toEpochMilli()
        val to = today.plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli() - 1
        val transfers = structure.target == NotificationTarget.TRANSFERENCIA
        val toTransfer = transfers && rule.transferAccountId != null
        val accountRemoved = transfers && !toTransfer && previous?.transferAccountId != null
        for (record in dao.getLinkedRecords(rule.structureId, from, to, sourceId.takeIf { toTransfer })) {
            if (record.variableText?.let(::normalizeVariable) != rule.variableKey) continue
            if (record.ruleId != null && record.ruleId != rule.id) continue
            when {
                record.transferId != null -> if (toTransfer && record.postedAt in from..to) refreshTransfer(record, structure, previous, rule)
                toTransfer -> convertTransaction(record, structure, rule)
                accountRemoved -> Unit
                else -> refreshTransaction(record, structure, previous, rule)
            }
        }
    }

    private fun titleFor(rule: NotificationRule?, structure: NotificationStructure, variable: String) =
        rule?.title.clean() ?: structure.defaultTitle.clean() ?: variable

    private suspend fun refreshTransaction(
        record: NotificationRecordEntity, structure: NotificationStructure, previous: NotificationRule?, rule: NotificationRule,
    ) {
        val transaction = record.transactionId?.let { db.transactionDao().getById(it) } ?: return
        val variable = record.variableText.orEmpty()
        val before = if (record.ruleId == null) null else previous?.takeIf { it.enabled }
        fun title(r: NotificationRule?) = titleFor(r, structure, variable)
        fun detail(r: NotificationRule?) = r?.detail.clean() ?: structure.defaultDetail.clean().orEmpty()
        fun category(r: NotificationRule?) = r?.categoryId ?: structure.defaultCategoryId
        val updated = transaction.copy(
            description = if (transaction.description == title(before)) title(rule) else transaction.description,
            notes = if (transaction.notes == detail(before)) detail(rule) else transaction.notes,
            categoryId = if (transaction.categoryId == category(before)) category(rule) else transaction.categoryId,
        )
        if (updated != transaction) db.transactionDao().upsert(updated.copy(updatedAt = clock()))
        if (record.ruleId == null) dao.upsertRecord(record.copy(ruleId = rule.id))
    }

    /** Cambia el apunte por una transferencia si sigue tal como lo creó la notificación. */
    private suspend fun convertTransaction(record: NotificationRecordEntity, structure: NotificationStructure, rule: NotificationRule) {
        val transaction = record.transactionId?.let { db.transactionDao().getById(it) } ?: return
        if (transaction.source != TransactionSource.NOTIFICACION.name || transaction.groupParentId != null ||
            db.transactionDao().countChildren(transaction.id) != 0) return
        val authorization = dao.getAuthorizationRule(record.packageName) ?: return
        val account = accountFor(record, authorization)?.takeIf { it.id == transaction.accountId } ?: return
        val match = NotificationTemplateMatcher.match(structure.template, record.text) ?: return
        val expected = record.toTransaction(transaction.id, account.id, structure, rule, match.amount, transaction.createdAt, zoneId)
        if (transaction.amountMinor != record.amountMinor || transaction.currency != record.currency ||
            transaction.epochDay != expected.date.toEpochDay() || transaction.type != expected.type.name) return
        val transferId = createTransfer(record, account, structure, rule, match) ?: return
        db.transactionDao().markDeleted(transaction.id, clock())
        dao.upsertRecord(record.copy(ruleId = rule.id, transactionId = null, transferId = transferId))
    }

    /** Crea la transferencia y devuelve su id, o nulo si la cuenta de la regla no sirve. El vínculo lo guarda quien llama. */
    private suspend fun createTransfer(
        record: NotificationRecordEntity, account: Account, structure: NotificationStructure,
        rule: NotificationRule, match: TemplateMatch,
    ): String? {
        val amount = record.amountMinor ?: return null
        val other = rule.transferAccountId?.let { db.accountDao().getById(it)?.toDomain() }
        if (other == null || transferAccountProblem(other, account.id, account.currency) != null) return null
        val (from, to) = transferRoute(structure.direction.kindFor(match.amount), account, other)
        if (BalanceCalculator.validateTransfer(from, to, amount, amount) != null) return null
        val now = clock()
        val transfer = Transfer(
            idFactory(), from.id, to.id, amount, amount, Instant.ofEpochMilli(record.postedAt).atZone(zoneId).toLocalDate(),
            titleFor(rule, structure, match.variableText), now, rule.categoryId,
        )
        db.transferDao().upsert(transfer.toEntity(updatedAt = now))
        return transfer.id
    }

    private suspend fun refreshTransfer(
        record: NotificationRecordEntity, structure: NotificationStructure, previous: NotificationRule?, rule: NotificationRule,
    ) {
        val transfer = record.transferId?.let { db.transferDao().getById(it) } ?: return
        val variable = record.variableText.orEmpty()
        val (fromId, toId) = refreshedRoute(record, structure, previous, rule, transfer) ?: (transfer.fromAccountId to transfer.toAccountId)
        val updated = transfer.copy(
            fromAccountId = fromId, toAccountId = toId,
            description = if (transfer.description == titleFor(previous, structure, variable)) titleFor(rule, structure, variable)
            else transfer.description,
            categoryId = if (transfer.categoryId == previous?.categoryId) rule.categoryId else transfer.categoryId,
        )
        if (updated != transfer) db.transferDao().upsert(updated.copy(updatedAt = clock()))
    }

    /** Las cuentas con la de la regla nueva, o nulo si no ha cambiado, si se editó a mano o si la nueva no sirve. */
    private suspend fun refreshedRoute(
        record: NotificationRecordEntity, structure: NotificationStructure, previous: NotificationRule?,
        rule: NotificationRule, transfer: TransferEntity,
    ): Pair<String, String>? {
        if (previous?.transferAccountId == rule.transferAccountId) return null
        val match = NotificationTemplateMatcher.match(structure.template, record.text) ?: return null
        val kind = structure.direction.kindFor(match.amount)
        val (current, own) = if (kind == ProposalKind.INGRESO) transfer.fromAccountId to transfer.toAccountId
            else transfer.toAccountId to transfer.fromAccountId
        if (current != previous?.transferAccountId) return null
        val account = db.accountDao().getById(own)?.toDomain()?.takeIf { it.acceptsNotification(record.currency) } ?: return null
        val other = rule.transferAccountId?.let { db.accountDao().getById(it)?.toDomain() }
        if (other == null || transferAccountProblem(other, own, account.currency) != null) return null
        val (from, to) = transferRoute(kind, account, other)
        return from.id to to.id
    }

    suspend fun setStructureEnabled(id: String, enabled: Boolean) = db.withTransaction { dao.getStructure(id)?.let { dao.upsertStructure(it.copy(enabled = enabled, updatedAt = clock())) }; reprocessPendingLocked() }
    suspend fun setRuleEnabled(id: String, enabled: Boolean) = db.withTransaction { dao.getRule(id)?.let { dao.upsertRule(it.copy(enabled = enabled, updatedAt = clock())) }; reprocessPendingLocked() }
    suspend fun deleteStructure(id: String) = db.withTransaction { dao.deleteStructure(id); reprocessPendingLocked() }
    suspend fun deleteRule(id: String) = db.withTransaction { dao.deleteRule(id); reprocessPendingLocked() }
    suspend fun archiveRecord(id: String) = db.withTransaction {
        val pending = dao.getPendingRecords()
        val source = pending.firstOrNull { it.id == id && it.structureId == null } ?: return@withTransaction
        val skeleton = notificationSkeleton(source.text)
        val group = pending.filter {
            it.packageName == source.packageName && it.structureId == null &&
                notificationSkeleton(it.text) == skeleton && selectStructure(it.packageName, it.text) == null
        }
        if (source !in group) return@withTransaction
        val existing = dao.getArchivedRecords(source.packageName).firstOrNull {
            notificationSkeleton(it.text) == skeleton
        }
        val latest = (group + listOfNotNull(existing)).maxWith(
            compareBy<NotificationRecordEntity> { it.postedAt }.thenBy { it.createdAt },
        )
        val archiveId = existing?.id ?: latest.id
        group.filterNot { it.id == archiveId }.forEach { dao.discardRecord(it.id) }
        dao.upsertRecord(latest.copy(id = archiveId, status = NotificationRecordStatus.ARCHIVADA.name))
    }

    suspend fun restoreArchivedRecord(id: String) = db.withTransaction {
        val row = dao.getRecord(id)?.takeIf { it.status == NotificationRecordStatus.ARCHIVADA.name }
            ?: return@withTransaction
        val pending = row.copy(status = NotificationRecordStatus.PENDIENTE_ESTRUCTURA.name)
        val authorization = dao.getAuthorizationRule(row.packageName)
        dao.upsertRecord(if (authorization == null) pending else resolveRecord(pending, authorization))
    }

    suspend fun discardRecord(id: String) { dao.discardRecord(id) }
    suspend fun markRecordCreatedManually(id: String, transactionId: String) {
        require(transactionId.isNotBlank()) { "El identificador del apunte es obligatorio" }
        check(dao.markRecordCreatedManually(id, transactionId) == 1) { "El registro ya tiene un apunte asociado" }
    }
    suspend fun recordForTransaction(transactionId: String): NotificationRecord? = dao.getRecordForTransaction(transactionId)?.toDomain()
    suspend fun recordForTransfer(transferId: String): NotificationRecord? = dao.getRecordForTransfer(transferId)?.toDomain()
    suspend fun hasEnabledRule(structureId: String, variableText: String): Boolean =
        dao.getEnabledRule(structureId, normalizeVariable(variableText)) != null
    suspend fun reprocessPending() = db.withTransaction { reprocessPendingLocked() }

    suspend fun markConfirmed(id: String, resultingTransactionId: String) { require(resultingTransactionId.isNotBlank()); dao.updatePendingStatus(id, ProposalStatus.CONFIRMADA.name, resultingTransactionId) }
    suspend fun markDiscarded(id: String) { dao.updatePendingStatus(id, ProposalStatus.DESCARTADA.name, null) }

    private suspend fun reprocessPendingLocked() {
        dao.getPendingRecords().forEach { record ->
            dao.getAuthorizationRule(record.packageName)?.let { dao.upsertRecord(resolveRecord(record, it)) }
        }
    }

    private suspend fun selectStructure(packageName: String, text: String) =
        NotificationTemplateMatcher.select(
            dao.getEnabledStructures(packageName).mapNotNull { runCatching { it.toDomain() }.getOrNull() }, text,
        )

    private suspend fun resolveRecord(
        row: NotificationRecordEntity,
        authorization: NotificationAuthorizationEntity,
        select: suspend () -> Pair<NotificationStructure, TemplateMatch>? = { selectStructure(row.packageName, row.text) },
    ): NotificationRecordEntity {
        if (row.transactionId != null || row.transferId != null || row.syncMovementId != null) return row
        val selected = select()
        val structure = selected?.first
        val match = selected?.second
        val rule = if (structure != null && match != null) {
            dao.getEnabledRule(structure.id, normalizeVariable(match.variableText))?.toDomain()
        } else null
        val base = row.copy(amountMinor = match?.amount?.amountMinor ?: row.amountMinor, currency = match?.amount?.currency ?: row.currency,
            structureId = structure?.id, ruleId = rule?.id, variableText = match?.variableText)
        if (structure != null && structure.target.isInvestment && match != null) {
            return resolveInvestment(base, authorization, structure, rule, match)
        }
        val account = accountFor(base, authorization) ?: return base.copy(status = NotificationRecordStatus.PENDIENTE_CUENTA.name)
        if (structure == null || match == null) return base.copy(status = NotificationRecordStatus.PENDIENTE_ESTRUCTURA.name)
        if (structure.target == NotificationTarget.TRANSFERENCIA && rule?.transferAccountId != null) {
            val transferId = createTransfer(base, account, structure, rule, match)
                ?: return base.copy(status = NotificationRecordStatus.PENDIENTE_CUENTA.name)
            return base.copy(status = NotificationRecordStatus.AUTOMATIZADA.name, transferId = transferId)
        }
        if (structure.target != NotificationTarget.TRANSFERENCIA && rule == null && row.status == NotificationRecordStatus.PENDIENTE_REGLA.name) {
            return base.copy(status = NotificationRecordStatus.PENDIENTE_REGLA.name)
        }
        val transactionId = idFactory()
        saveAutoTransaction(base.toTransaction(transactionId, account.id, structure, rule, match.amount, clock(), zoneId))
        return base.copy(status = NotificationRecordStatus.AUTOMATIZADA.name, transactionId = transactionId)
    }

    /** Compra o dividendo: crea el movimiento en la cartera sincronizada con la cuenta de liquidez de la app, si es EUR. */
    private suspend fun resolveInvestment(
        row: NotificationRecordEntity,
        authorization: NotificationAuthorizationEntity,
        structure: NotificationStructure,
        rule: NotificationRule?,
        match: TemplateMatch,
    ): NotificationRecordEntity {
        if (structure.target == NotificationTarget.COMPRA && match.amount.hasExplicitPlus) {
            return row.copy(status = NotificationRecordStatus.PENDIENTE_REGLA.name)
        }
        val productId = rule?.productId.clean() ?: structure.defaultProductId.clean()
        val product = productId?.let { db.syncDao().producto(it) }
        if (product == null || product.deletedAt != null || !structure.target.acceptsProductType(product.tipo)) {
            return row.copy(status = NotificationRecordStatus.PENDIENTE_REGLA.name)
        }
        val reinvestsDividend = structure.target == NotificationTarget.DIVIDENDO && structure.reinvestsDividend
        if (reinvestsDividend && !NotificationTarget.COMPRA.acceptsProductType(product.tipo)) {
            return row.copy(status = NotificationRecordStatus.PENDIENTE_REGLA.name)
        }
        if (!hasSyncSession() || (product.perfilId == LOCAL_PROFILE && !localOnly())) {
            return row.copy(status = NotificationRecordStatus.PENDIENTE_SINCRONIZACION.name)
        }
        val selection = selectAccount(row.text, authorization)
        val selectedAccount = selection.accountId?.let { db.accountDao().getById(it) }
        if (selection.mappingMatched && selectedAccount?.toDomain()?.acceptsNotification(row.currency) != true) {
            return row.copy(status = NotificationRecordStatus.PENDIENTE_CUENTA.name)
        }
        val accountId = selectedAccount
            ?.takeIf { !it.archived && it.currency == "EUR" }
            ?.id
        val date = Instant.ofEpochMilli(row.postedAt).atZone(zoneId).toLocalDate()
        val movementId = (if (structure.target == NotificationTarget.DIVIDENDO) createInvestmentDividend else createInvestmentPurchase)(
            product.id,
            date,
            match.amount.amountMinor,
            accountId,
            match.variableText,
        )
        if (reinvestsDividend) {
            createInvestmentPurchase(product.id, date, match.amount.amountMinor, accountId, match.variableText)
        }
        if (structure.target == NotificationTarget.COMPRA && structure.isRoundUpInvestment && accountId != null) {
            val account = requireNotNull(db.accountDao().getById(accountId))
            val estimated = roundUpPending(account.toDomain(), row.postedAt)
            db.accountDao().upsert(
                account.copy(
                    roundUpSettledAt = row.postedAt,
                    roundUpLastEstimatedMinor = estimated,
                    roundUpLastRealMinor = match.amount.amountMinor,
                    updatedAt = clock(),
                ),
            )
        }
        return row.copy(
            status = NotificationRecordStatus.AUTOMATIZADA.name,
            transactionId = null,
            syncMovementId = movementId,
        )
    }

    private suspend fun selectAccount(text: String, authorization: NotificationAuthorizationEntity): AccountSelection =
        selectAccount(text, authorization.accountId, authorization.multiAccount,
            dao.getAccountMappings(authorization.packageName).map { it.toDomain() })

    /** La cuenta de la notificación, o nulo si no hay o no sirve. */
    private suspend fun accountFor(record: NotificationRecordEntity, authorization: NotificationAuthorizationEntity): Account? =
        selectAccount(record.text, authorization).accountId?.let { db.accountDao().getById(it)?.toDomain() }
            ?.takeIf { it.acceptsNotification(record.currency) }

    private suspend fun roundUpPending(account: com.mipatrimonio.app.domain.model.Account, through: Long): Long =
        RoundUpCalculator.pendingForAccount(
            account = account,
            transactions = db.transactionDao().getAllLive().map { it.toDomain() },
            records = dao.getAllRecordsForBackup().filter { it.postedAt <= through }.map { it.toDomain() },
            structures = dao.getAllStructuresForBackup().mapNotNull { runCatching { it.toDomain() }.getOrNull() },
        )

    private fun preview(record: NotificationRecordEntity, template: NotificationTemplate, direction: NotificationDirection,
                        defaults: NotificationDefaults, values: NotificationRuleValues,
                        target: NotificationTarget): NotificationPreview {
        val match = requireNotNull(NotificationTemplateMatcher.match(template, record.text)) { "La plantilla no coincide con el registro" }
        val kind = direction.kindFor(match.amount)
        return NotificationPreview(template, match.variableText, match.amount.amountMinor, match.amount.currency, kind,
            values.title.clean() ?: defaults.title.clean() ?: match.variableText,
            values.detail.clean() ?: defaults.detail.clean().orEmpty(), values.categoryId.clean() ?: defaults.categoryId.clean(),
            target, values.productId.clean() ?: defaults.defaultProductId.clean())
    }

    private suspend fun rejectWithoutRecord(notification: BankNotification, reason: NoInterpretableReason, amountFound: Boolean): NotificationOutcome {
        saveDiagnostic(notification, DiagnosticOutcome.NO_INTERPRETABLE, reason, amountFound)
        return NotificationOutcome.NoInterpretable(reason, amountFound)
    }
    private suspend fun saveDiagnostic(notification: BankNotification, outcome: DiagnosticOutcome, reason: NoInterpretableReason?, amountFound: Boolean) {
        val now = clock(); val f = notification.fields
        dao.upsertDiagnostic(NotificationDiagnosticEntity(idFactory(), notification.packageName, notification.postedAt, outcome.name, reason?.name,
            f.hadTitle, f.hadText, f.hadBigText, f.hadSubText, f.hadTextLines, f.hadMessages, f.hadTicker, amountFound, null, now))
        dao.deleteDiagnosticsOlderThan(now.saturatedMinus(DIAGNOSTIC_RETENTION_MILLIS)); dao.trimDiagnostics(MAX_DIAGNOSTICS)
    }

    companion object {
        const val MAX_DIAGNOSTICS = 100
        const val SAMPLE_RETENTION_MILLIS = 24 * 60 * 60 * 1_000L
        const val DIAGNOSTIC_RETENTION_MILLIS = 7 * SAMPLE_RETENTION_MILLIS
        const val DISCARDED_RETENTION_MILLIS = 30 * SAMPLE_RETENTION_MILLIS
        private val INVESTMENT_TARGETS = NotificationTarget.entries.filter { it.isInvestment }.map { it.name }.toSet()
    }
}

data class MerchantUsingStructureDefaults(
    val recordId: String,
    val structureId: String,
    val variableKey: String,
    val variableText: String,
    val structureName: String,
    val packageName: String,
    val transactionCount: Int,
    val latestPostedAt: Long,
    val latestAmountMinor: Long,
    val currency: String,
)

data class PendingAutomationAlert(
    val pendingStructureCount: Int,
    val newMerchantCount: Int,
    /** Solo si el aviso lo provoca un comercio nuevo que ya se ha apuntado con la regla general de su estructura. */
    val newMerchant: NewMerchantAlert? = null,
)

data class NewMerchantAlert(
    val recordId: String,
    val merchant: String,
    val generalRuleName: String,
    val structureId: String,
    val variableKey: String,
)

private fun NotificationRecordEntity.toTransaction(id: String, accountId: String, structure: NotificationStructure, rule: NotificationRule?, amount: RecognizedAmount, now: Long, zoneId: ZoneId): Transaction {
    return Transaction(id, structure.direction.kindFor(amount).let { if (it == ProposalKind.INGRESO) TransactionType.INGRESO else TransactionType.GASTO },
        requireNotNull(amountMinor), requireNotNull(currency), Instant.ofEpochMilli(postedAt).atZone(zoneId).toLocalDate(), accountId,
        rule?.categoryId ?: structure.defaultCategoryId, rule?.title.clean() ?: structure.defaultTitle.clean() ?: variableText.orEmpty(),
        variableText.orEmpty(), rule?.detail.clean() ?: structure.defaultDetail.clean().orEmpty(), TransactionSource.NOTIFICACION, now, now)
}

private fun NotificationAuthorizationEntity.toDomain() = AuthorizationRule(
    packageName,
    authorized,
    accountId,
    createdAt,
    runCatching { enumValueOf<AutoConfirmMode>(autoConfirmMode) }.getOrDefault(AutoConfirmMode.OFF),
    multiAccount,
)
private fun NotificationAccountMappingEntity.toDomain() = NotificationAccountMapping(
    id, packageName, keyText, keyNormalized, accountId, createdAt,
)
private fun PendingProposalEntity.toDomain() = PendingProposal(id, packageName, accountId, enumValueOf(kind), amountMinor, currency, merchant, enumValueOf(confidence), parserId, postedAt, enumValueOf(status), resultingTransactionId, createdAt)
private fun NotificationDiagnosticEntity.toDomain() = NotificationDiagnostic(id, packageName, postedAt, enumValueOf(outcome), reason?.let { enumValueOf(it) }, NotificationFields(hadTitle, hadText, hadBigText, hadSubText, hadTextLines, hadMessages, hadTicker), amountFound, sampleText, createdAt)
private fun NotificationStructureEntity.toDomain() = NotificationStructure(id, packageName, name, NotificationTemplateJson.decode(template), enumValueOf(direction), defaultTitle, defaultDetail, defaultCategoryId, enabled, createdAt, updatedAt, enumValueOf(target), defaultProductId, generatesRoundUp, isRoundUpInvestment, reinvestsDividend)
private fun NotificationStructure.toEntity() = NotificationStructureEntity(id, packageName, name, NotificationTemplateJson.encode(template), direction.name, defaultTitle, defaultDetail, defaultCategoryId, enabled, createdAt, updatedAt, target.name, defaultProductId, generatesRoundUp, isRoundUpInvestment, reinvestsDividend)
private fun NotificationRuleEntity.toDomain() = NotificationRule(id, structureId, variableKey, variableDisplay, title, detail, categoryId, enabled, createdAt, updatedAt, productId, transferAccountId)
private fun NotificationRule.toEntity() = NotificationRuleEntity(id, structureId, variableKey, variableDisplay, title, detail, categoryId, enabled, createdAt, updatedAt, productId, transferAccountId)
private fun NotificationRecordEntity.toDomain() = NotificationRecord(id, packageName, postedAt, text, amountMinor, currency, structureId, ruleId, variableText, enumValueOf(status), transactionId, createdAt, syncMovementId, transferId)
private fun String?.clean() = this?.trim()?.takeIf(String::isNotEmpty)
private fun Long.saturatedMinus(amount: Long) = runCatching { Math.subtractExact(this, amount) }.getOrDefault(Long.MIN_VALUE)
private fun Long.saturatedPlus(amount: Long) = runCatching { Math.addExact(this, amount) }.getOrDefault(Long.MAX_VALUE)
