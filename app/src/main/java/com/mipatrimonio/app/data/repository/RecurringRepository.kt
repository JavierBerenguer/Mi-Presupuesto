package com.mipatrimonio.app.data.repository

import androidx.room.withTransaction
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.db.RecurringRuleEntity
import com.mipatrimonio.app.data.db.TransactionEntity
import com.mipatrimonio.app.data.db.TransferEntity
import com.mipatrimonio.app.data.db.insertOrRevive
import com.mipatrimonio.app.data.db.toDomain
import com.mipatrimonio.app.data.db.toEntity
import com.mipatrimonio.app.data.sync.InvestmentMovementRules
import com.mipatrimonio.app.data.sync.InvestmentMovementType
import com.mipatrimonio.app.data.sync.LOCAL_PROFILE
import com.mipatrimonio.app.data.sync.LedgerIds
import com.mipatrimonio.app.data.sync.LedgerTable
import com.mipatrimonio.app.domain.calc.RecurringGenerator
import com.mipatrimonio.app.domain.model.RecurringKind
import com.mipatrimonio.app.domain.model.RecurringRule
import com.mipatrimonio.app.domain.model.ReminderOption
import com.mipatrimonio.app.domain.model.TransactionSource
import com.mipatrimonio.app.domain.model.isInvestment
import java.math.BigDecimal
import java.nio.charset.StandardCharsets
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class GenerationResult(val movementsCreated: Int, val rulesProcessed: Int)

typealias CreateRecurringInvestmentMovement = suspend (
    id: String,
    type: String,
    productId: String,
    date: LocalDate,
    amountMinor: Long,
    units: BigDecimal?,
    commissionMinor: Long?,
    withholdingMinor: Long?,
    accountId: String,
    note: String?,
) -> Unit

class RecurringRepository(
    private val db: AppDatabase,
    private val clock: () -> Long = System::currentTimeMillis,
    private val today: () -> LocalDate = LocalDate::now,
    private val createInvestmentMovement: CreateRecurringInvestmentMovement = { _, _, _, _, _, _, _, _, _, _ ->
        throw IllegalStateException("La creación de operaciones de inversión no está configurada")
    },
    private val notifyInvestmentFailure: (RecurringRule, LocalDate, String) -> Unit = { _, _, _ -> },
    private val localOnly: suspend () -> Boolean = { false },
) {
    private val ruleDao = db.recurringRuleDao()
    private val generationMutex = Mutex()

    val rules: Flow<List<RecurringRule>> = ruleDao.observeAll().map { rows -> rows.map { it.toDomain() } }

    /** Cambia solo con lo que afecta a los avisos: ni la marca ni la hora de cada sincronización. */
    internal val reminderRules: Flow<List<RecurringRule>> =
        rules.map { all -> all.map { it.copy(lastGeneratedDate = null, updatedAt = 0) } }.distinctUntilChanged()

    suspend fun getRule(id: String): RecurringRule? = ruleDao.getById(id)?.toDomain()

    suspend fun productName(productId: String?): String? = productId?.let { id ->
        db.syncDao().producto(id)?.let { it.corto ?: it.nombre }
    }

    suspend fun saveRule(rule: RecurringRule) = db.withTransaction {
        validateCommon(rule)
        val source = db.accountDao().getById(rule.accountId)
            ?: throw IllegalArgumentException("La cuenta no existe")
        require(source.useInApp) { "La cuenta no admite apuntes" }
        require(!source.archived) { "La cuenta está archivada" }
        require(source.currency == rule.currency) { "La divisa debe ser la de la cuenta" }
        if (rule.kind.isInvestment()) {
            validateInvestmentRule(rule)
        } else if (rule.kind == RecurringKind.TRANSFERENCIA) {
            val destinationId = requireNotNull(rule.destinationAccountId) { "Selecciona una cuenta de destino" }
            require(destinationId != rule.accountId) { "Las cuentas deben ser distintas" }
            val destination = db.accountDao().getById(destinationId)
                ?: throw IllegalArgumentException("La cuenta de destino no existe")
            require(destination.useInApp) { "La cuenta de destino no admite apuntes" }
            require(!destination.archived) { "La cuenta de destino está archivada" }
            require(destination.currency == source.currency) {
                "Las órdenes permanentes entre cuentas requieren la misma divisa"
            }
        }
        val existing = ruleDao.getByIdIncludingDeleted(rule.id)
        val edited = rule.copy(createdAt = existing?.createdAt ?: rule.createdAt, updatedAt = editTime(existing)).toEntity()
        saveEdit(existing, edited)
    }

    suspend fun setArchived(id: String, archived: Boolean) = db.withTransaction {
        val existing = ruleDao.getById(id) ?: return@withTransaction
        if (existing.archived != archived) saveEdit(existing, existing.copy(archived = archived, updatedAt = editTime(existing)))
    }

    suspend fun deleteRule(id: String) = db.withTransaction {
        val existing = ruleDao.getById(id) ?: return@withTransaction
        val now = editTime(existing)
        saveEdit(existing, existing.copy(deletedAt = now, updatedAt = now))
    }

    private fun editTime(existing: RecurringRuleEntity?): Long =
        if (existing == null) clock() else maxOf(clock(), existing.updatedAt + 1)

    private suspend fun saveEdit(existing: RecurringRuleEntity?, edited: RecurringRuleEntity) {
        val date = today()
        ruleDao.upsert(
            if (existing == null) edited
            else db.retireGeneratedAndPrepareRule(existing, edited, date, date, edited.updatedAt),
        )
    }

    internal suspend fun deletedRuleIds(): List<String> =
        ruleDao.deletedRuleIds()

    suspend fun generatePending(limitInclusive: LocalDate): GenerationResult =
        generatePending(limitInclusive, resume = false)

    internal suspend fun resumePending(): GenerationResult =
        generatePending(generationLimit(today()), resume = true)

    private suspend fun generatePending(
        limitInclusive: LocalDate,
        resume: Boolean,
    ) = generationMutex.withLock {
        var created = 0
        var processed = 0
        ruleDao.getActive().forEach { row ->
            val count = try {
                if (RecurringKind.valueOf(row.kind).isInvestment()) {
                    // Cada operación necesita su propia transacción para que un fallo no deshaga las anteriores.
                    activeRule(row.id)?.let { generateInvestment(it, minOf(limitInclusive, today()), resume) }
                } else {
                    db.withTransaction { activeRule(row.id)?.let { generateLocal(it, limitInclusive) } }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            if (count != null) {
                created += count
                processed++
            }
        }
        GenerationResult(created, processed)
    }

    /** Releída justo antes de generar: puede haber cambiado desde que se leyó la lista. */
    private suspend fun activeRule(id: String) = ruleDao.getById(id)?.toDomain()?.takeUnless { it.archived }

    private suspend fun generateLocal(rule: RecurringRule, limitInclusive: LocalDate): Int? {
        val source = db.accountDao().getById(rule.accountId)
        val destination = rule.destinationAccountId?.let { db.accountDao().getById(it) }
        val validAccounts = source != null && !source.archived && source.currency == rule.currency &&
            (rule.kind != RecurringKind.TRANSFERENCIA ||
                (destination != null && !destination.archived && destination.currency == rule.currency))
        if (!validAccounts) return null
        var created = 0
        val dates = RecurringGenerator.pendingDates(rule, limitInclusive)
        dates.forEach { date ->
            val now = clock()
            val generatedId = generatedId(rule.id, date)
            val inserted = when (rule.kind) {
                RecurringKind.GASTO, RecurringKind.INGRESO -> {
                    val entity = TransactionEntity(
                        generatedId, rule.kind.name, rule.amountMinor, rule.currency, date.toEpochDay(),
                        rule.accountId, rule.categoryId, rule.description, rule.merchant, "",
                        TransactionSource.RECURRENTE.name, now, now,
                    )
                    db.transactionDao().insertOrRevive(entity, LedgerIds.remote(LedgerTable.APUNTES, generatedId))
                }
                RecurringKind.TRANSFERENCIA -> {
                    val entity = TransferEntity(
                        generatedId, rule.accountId, requireNotNull(rule.destinationAccountId),
                        rule.amountMinor, rule.amountMinor, date.toEpochDay(), rule.description,
                        now, now, rule.categoryId,
                    )
                    db.transferDao().insertOrRevive(entity, LedgerIds.remote(LedgerTable.TRANSFERENCIAS, generatedId))
                }
                else -> error("Tipo recurrente de inversión en generación local")
            }
            if (inserted) created++
        }
        dates.lastOrNull()?.let { ruleDao.setLastGenerated(rule.id, it.toEpochDay()) }
        return created
    }

    private suspend fun generateInvestment(rule: RecurringRule, limitInclusive: LocalDate, resume: Boolean): Int {
        val product = rule.productId?.let { db.syncDao().producto(it) }
        if (resume && product == null) return 0
        if (product?.perfilId == LOCAL_PROFILE && !localOnly()) return 0
        if (rule.productId != null && product == null && db.syncDao().productCount() == 0) return 0
        var created = 0
        RecurringGenerator.pendingDates(rule, limitInclusive).forEach { date ->
            val id = investmentGeneratedId(rule.id, date)
            if (db.syncDao().movimiento(id) == null) {
                val failure = runCatching {
                    createInvestmentMovement(
                        id, rule.kind.toWireName(), requireNotNull(rule.productId), date,
                        rule.amountMinor, rule.units, rule.commissionMinor, rule.withholdingMinor, rule.accountId,
                        rule.description.takeIf(String::isNotBlank),
                    )
                }.exceptionOrNull()
                if (failure is CancellationException) throw failure
                if (failure == null) created++ else notifyInvestmentFailure(
                    rule, date, failure.message ?: "Error desconocido",
                )
            }
            ruleDao.setLastGenerated(rule.id, date.toEpochDay())
        }
        return created
    }

    private suspend fun validateInvestmentRule(rule: RecurringRule) {
        val product = rule.productId?.let { db.syncDao().producto(it) }
        val accountEntity = db.accountDao().getById(rule.accountId)
        val type = rule.kind.toInvestmentType()
        if (type == InvestmentMovementType.SALE && rule.units != null) {
            require(rule.units >= BigDecimal.ZERO) { "Las unidades no pueden ser negativas" }
        }
        if (type == InvestmentMovementType.SALE && InvestmentMovementRules.isPrivateEquity(product)) {
            require(rule.units != null && rule.units.signum() > 0) { "Indica las unidades" }
        }
        InvestmentMovementRules.validate(
            type = type,
            product = product,
            date = today(),
            amountMinor = rule.amountMinor,
            units = if (type == InvestmentMovementType.SALE) BigDecimal.ZERO else rule.units,
            commissionMinor = rule.commissionMinor,
            withholdingMinor = rule.withholdingMinor,
            accountId = rule.accountId,
            account = accountEntity?.toDomain(),
            movements = emptyList(),
            today = today(),
            requireAccount = true,
            allowMissingPurchaseUnits = true,
        )
    }

    private fun validateCommon(rule: RecurringRule) {
        require(rule.amountMinor > 0) { "El importe debe ser mayor que cero" }
        require(rule.periodQuantity in 1..MAX_PERIOD_QUANTITY) { "El periodo debe estar entre 1 y $MAX_PERIOD_QUANTITY" }
        require(rule.endDate == null || !rule.endDate.isBefore(rule.startDate)) {
            "La fecha de expiración no puede ser anterior a la fecha de inicio"
        }
        require(rule.reminder != ReminderOption.PERSONALIZADO || (rule.reminderCustomDays ?: -1) in 0..MAX_REMINDER_DAYS) {
            "Los días de recordatorio deben estar entre 0 y $MAX_REMINDER_DAYS"
        }
    }

    companion object {
        const val GENERATION_HORIZON_DAYS = 31L

        // Los mismos topes que en la web.
        const val MAX_PERIOD_QUANTITY = 999
        const val MAX_REMINDER_DAYS = 365

        fun generationLimit(today: LocalDate): LocalDate = today.plusDays(GENERATION_HORIZON_DAYS)

        internal fun generatedPrefix(ruleId: String) = "recurrente:$ruleId:"

        fun generatedId(ruleId: String, date: LocalDate): String = generatedPrefix(ruleId) + date.toEpochDay()

        fun investmentGeneratedId(ruleId: String, date: LocalDate): String = UUID.nameUUIDFromBytes(
            generatedId(ruleId, date).toByteArray(StandardCharsets.UTF_8),
        ).toString()
    }
}

private fun RecurringKind.toInvestmentType(): InvestmentMovementType = when (this) {
    RecurringKind.COMPRA -> InvestmentMovementType.PURCHASE
    RecurringKind.VENTA -> InvestmentMovementType.SALE
    RecurringKind.DIVIDENDO -> InvestmentMovementType.DIVIDEND
    RecurringKind.COMISION -> InvestmentMovementType.FEE
    else -> error("No es un tipo de inversión")
}

private fun RecurringKind.toWireName(): String = toInvestmentType().wireName

/**
 * Aplica una edición, un archivado o un borrado: retira lo generado desde [from] y devuelve la orden, sin guardarla,
 * con la marca en la víspera. Las reactivaciones y las inversiones no retiran nada y conservan la marca.
 */
internal suspend fun AppDatabase.retireGeneratedAndPrepareRule(
    previous: RecurringRuleEntity,
    edited: RecurringRuleEntity,
    from: LocalDate,
    today: LocalDate,
    now: Long,
): RecurringRuleEntity {
    val mark = previous.lastGeneratedEpochDay
    val reactivated = previous.archived && !edited.archived && edited.deletedAt == null
    if (reactivated || RecurringKind.valueOf(previous.kind).isInvestment()) {
        return edited.copy(lastGeneratedEpochDay = mark)
    }
    retireGenerated(previous.id, from, lastGeneratedDay(today, mark, edited.lastGeneratedEpochDay), now)
    return edited.copy(lastGeneratedEpochDay = mark?.let { from.toEpochDay() - 1 })
}

/** Hasta dónde puede haber generado cualquier móvil. */
internal fun lastGeneratedDay(today: LocalDate, vararg marks: Long?): Long =
    maxOf(RecurringRepository.generationLimit(today).toEpochDay(), marks.filterNotNull().maxOrNull() ?: Long.MIN_VALUE)

/**
 * Marca como borrados los movimientos que generó la orden desde [from], con cualquiera de sus dos ids, y devuelve
 * el día del primero. Con [unsentOnly] respeta los que ya se enviaron a la nube.
 */
internal suspend fun AppDatabase.retireGenerated(
    ruleId: String, from: LocalDate, until: Long, now: Long, unsentOnly: Boolean = false,
): Long? {
    val prefix = RecurringRepository.generatedPrefix(ruleId) + "%"
    val start = from.toEpochDay()
    var first: Long? = null
    // En otro móvil solo queda el UUID del movimiento, sin el prefijo de la orden.
    (start..until).asSequence().chunked(500).forEach { batch ->
        val ids = batch.map { RecurringRepository.generatedId(ruleId, LocalDate.ofEpochDay(it)) }
        val firstTxn = transactionDao().markRecurringFutureDeleted(
            prefix, start, now, ids.map { LedgerIds.remote(LedgerTable.APUNTES, it) },
            LedgerTable.APUNTES.markPrefix.takeIf { unsentOnly },
        )
        val transfers = transferDao().liveRecurringFutureIds(
            prefix, ids.map { LedgerIds.remote(LedgerTable.TRANSFERENCIAS, it) }, start,
            LedgerTable.TRANSFERENCIAS.markPrefix.takeIf { unsentOnly },
        )
        transfers.chunked(500).forEach { rows -> transferDao().markRows(rows.map { it.id }, now) }
        first = listOfNotNull(first, firstTxn, transfers.minOfOrNull { it.epochDay }).minOrNull()
    }
    return first
}
