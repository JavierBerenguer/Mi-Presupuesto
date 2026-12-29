package com.mipatrimonio.app.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
abstract class AccountDao {
    @Query("SELECT * FROM account ORDER BY id")
    abstract suspend fun getAllForBackup(): List<AccountEntity>

    @Query("DELETE FROM account")
    abstract suspend fun deleteAllForRestore()

    @Insert
    abstract suspend fun insertAllForRestore(entities: List<AccountEntity>)

    @Query("SELECT * FROM account WHERE deletedAt IS NULL ORDER BY archived, createdAt")
    abstract fun observeAll(): Flow<List<AccountEntity>>

    @Query("SELECT * FROM account WHERE id = :id AND deletedAt IS NULL")
    abstract suspend fun getById(id: String): AccountEntity?

    @Upsert
    abstract suspend fun upsert(entity: AccountEntity)

    @Query("DELETE FROM txn WHERE accountId = :accountId AND deletedAt IS NOT NULL")
    protected abstract suspend fun purgeMarkedTransactions(accountId: String)

    @Query("DELETE FROM transfer WHERE (fromAccountId = :accountId OR toAccountId = :accountId) AND deletedAt IS NOT NULL")
    protected abstract suspend fun purgeMarkedTransfers(accountId: String)

    @Query("DELETE FROM recurring_rule WHERE (accountId = :accountId OR destinationAccountId = :accountId) AND deletedAt IS NOT NULL")
    protected abstract suspend fun purgeMarkedOrders(accountId: String)

    @Query("DELETE FROM account WHERE id = :id")
    protected abstract suspend fun deleteRow(id: String)

    /** Borrado físico de la cuenta: antes purga los apuntes, transferencias y órdenes ya marcados, que su clave foránea bloquearía. */
    @Transaction
    open suspend fun deleteById(id: String) {
        purgeMarkedTransactions(id)
        purgeMarkedTransfers(id)
        purgeMarkedOrders(id)
        deleteRow(id)
    }
}

@Dao
interface AccountBalanceDao {
    @Query("SELECT * FROM account_balance ORDER BY accountId, epochDay, updatedAt")
    suspend fun getAllForBackup(): List<AccountBalanceEntity>

    @Query("SELECT * FROM account_balance WHERE deletedAt IS NULL ORDER BY epochDay DESC, updatedAt DESC")
    fun observeAll(): Flow<List<AccountBalanceEntity>>

    @Query("SELECT * FROM account_balance WHERE accountId = :accountId ORDER BY epochDay DESC, updatedAt DESC")
    fun observeForAccount(accountId: String): Flow<List<AccountBalanceEntity>>

    @Query("SELECT * FROM account_balance WHERE id = :id")
    suspend fun getById(id: String): AccountBalanceEntity?

    @Query("SELECT * FROM account_balance WHERE accountId = :accountId AND deletedAt IS NULL ORDER BY epochDay DESC, updatedAt DESC LIMIT 1")
    suspend fun latest(accountId: String): AccountBalanceEntity?

    @Query("SELECT * FROM account_balance WHERE accountId = :accountId AND epochDay = :epochDay AND deletedAt IS NULL ORDER BY updatedAt DESC LIMIT 1")
    suspend fun liveOnDate(accountId: String, epochDay: Long): AccountBalanceEntity?

    @Upsert suspend fun upsert(entity: AccountBalanceEntity)
    @Query("SELECT COUNT(*) FROM account_balance WHERE accountId = :accountId") suspend fun countForAccount(accountId: String): Int
    @Insert suspend fun insertAllForRestore(entities: List<AccountBalanceEntity>)
    @Query("DELETE FROM account_balance") suspend fun deleteAllForRestore()
}

@Dao
interface CategoryDao {
    /** Solo las vivas; la copia de seguridad usa [getAllIncludingDeleted]. */
    @Query("SELECT * FROM category WHERE deletedAt IS NULL ORDER BY id")
    suspend fun getAllLive(): List<CategoryEntity>

    @Query("SELECT * FROM category ORDER BY id")
    suspend fun getAllIncludingDeleted(): List<CategoryEntity>

    @Query("DELETE FROM category")
    suspend fun deleteAllForRestore()

    @Insert
    suspend fun insertAllForRestore(entities: List<CategoryEntity>)

    @Query("SELECT * FROM category WHERE deletedAt IS NULL ORDER BY kind, sortOrder, name")
    fun observeAll(): Flow<List<CategoryEntity>>

    @Query("SELECT COUNT(*) FROM category WHERE deletedAt IS NULL")
    suspend fun count(): Int

    @Query("SELECT * FROM category WHERE id IN (:ids) AND deletedAt IS NULL")
    suspend fun getByIds(ids: List<String>): List<CategoryEntity>

    @Query("SELECT * FROM category WHERE id = :id AND deletedAt IS NULL")
    suspend fun getById(id: String): CategoryEntity?

    @Query("SELECT * FROM category WHERE parentId = :parentId AND deletedAt IS NULL ORDER BY sortOrder, name")
    suspend fun getChildren(parentId: String): List<CategoryEntity>

    @Query("SELECT * FROM category WHERE parentId IS :parentId AND deletedAt IS NULL")
    suspend fun getSiblings(parentId: String?): List<CategoryEntity>

    // Siempre posterior a la versión leída: con una hora anterior, el servidor descartaría el cambio sin avisar.
    @Query("UPDATE category SET sortOrder = :sortOrder, updatedAt = MAX(:updatedAt, updatedAt + 1) WHERE id = :id")
    suspend fun updateSortOrder(id: String, sortOrder: Int, updatedAt: Long)

    @Upsert
    suspend fun upsert(entity: CategoryEntity)

    @Upsert
    suspend fun upsertAll(entities: List<CategoryEntity>)

    /** Marca como borradas; el tipo de inversión se limpia para no bloquear el índice único. */
    @Query("UPDATE category SET deletedAt = :at, updatedAt = :at, investmentKind = NULL WHERE id IN (:ids) AND deletedAt IS NULL")
    suspend fun markDeleted(ids: List<String>, at: Long)
}

data class RecurringOccurrence(val id: String, val epochDay: Long)

@Dao
abstract class TransactionDao {
    /** Solo los vivos; la copia de seguridad usa [getAllIncludingDeleted]. */
    @Query("SELECT * FROM txn WHERE deletedAt IS NULL ORDER BY id")
    abstract suspend fun getAllLive(): List<TransactionEntity>

    @Query("SELECT * FROM txn ORDER BY id")
    abstract suspend fun getAllIncludingDeleted(): List<TransactionEntity>

    @Query("DELETE FROM txn")
    abstract suspend fun deleteAllForRestore()

    @Insert
    abstract suspend fun insertAllForRestore(entities: List<TransactionEntity>)

    @Query("SELECT * FROM txn WHERE deletedAt IS NULL ORDER BY epochDay DESC, createdAt DESC")
    abstract fun observeAll(): Flow<List<TransactionEntity>>

    @Query("SELECT * FROM txn WHERE id = :id AND deletedAt IS NULL")
    abstract suspend fun getById(id: String): TransactionEntity?

    /** Solo para regenerar repeticiones con id determinista: incluye la fila marcada. */
    @Query("SELECT * FROM txn WHERE id = :id")
    abstract suspend fun getByIdIncludingDeleted(id: String): TransactionEntity?

    @Query("SELECT * FROM txn WHERE groupParentId = :parentId AND deletedAt IS NULL ORDER BY epochDay DESC, createdAt DESC")
    abstract suspend fun getChildren(parentId: String): List<TransactionEntity>

    @Query("SELECT COUNT(*) FROM txn WHERE groupParentId = :parentId AND deletedAt IS NULL")
    abstract suspend fun countChildren(parentId: String): Int

    @Query("UPDATE txn SET groupParentId = :parentId, updatedAt = :updatedAt WHERE id IN (:ids) AND deletedAt IS NULL")
    abstract suspend fun setGroupParent(ids: List<String>, parentId: String?, updatedAt: Long)

    /** Suelta también a los hijos marcados; solo los vivos cambian de hora de edición. */
    @Query("UPDATE txn SET groupParentId = NULL, updatedAt = CASE WHEN deletedAt IS NULL THEN :updatedAt ELSE updatedAt END WHERE groupParentId = :parentId")
    abstract suspend fun clearGroup(parentId: String, updatedAt: Long)

    @Upsert
    abstract suspend fun upsert(entity: TransactionEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insertIfAbsent(entity: TransactionEntity): Long

    /**
     * Borrado de usuario de un apunte, en una sola transacción: suelta a sus hijos, anula el registro de
     * notificación que lo apunta y lo marca (saliendo él mismo de su grupo).
     */
    @Transaction
    open suspend fun markDeleted(id: String, at: Long) = markDeletedAll(listOf(id), at)

    /** Igual que [markDeleted] para las repeticiones futuras de una orden permanente. */
    @Transaction
    open suspend fun markRecurringFutureDeleted(
        idPrefix: String, fromEpochDay: Long, at: Long, remoteIds: List<String> = emptyList(), markPrefix: String? = null,
    ): Long? {
        val rows = liveRecurringFutureIds(idPrefix, remoteIds, fromEpochDay, markPrefix)
        rows.chunked(500).forEach { batch -> markDeletedAll(batch.map { it.id }, at) }
        return rows.minOfOrNull { it.epochDay }
    }

    private suspend fun markDeletedAll(ids: List<String>, at: Long) {
        if (ids.isEmpty()) return
        releaseChildren(ids, at)
        clearNotificationRecords(ids)
        markRows(ids, at)
    }

    @Query("""
        SELECT id, epochDay FROM txn
        WHERE (id LIKE :idPrefix OR id IN (:remoteIds)) AND epochDay >= :fromEpochDay AND deletedAt IS NULL
          AND (:markPrefix IS NULL OR NOT EXISTS (SELECT 1 FROM sync_cursor WHERE tabla = :markPrefix || txn.id))
    """)
    protected abstract suspend fun liveRecurringFutureIds(
        idPrefix: String, remoteIds: List<String>, fromEpochDay: Long, markPrefix: String?,
    ): List<RecurringOccurrence>

    /** Un hijo vivo editado después de `at` no baja de hora (T-139: gana la edición más reciente). */
    @Query("UPDATE txn SET groupParentId = NULL, updatedAt = CASE WHEN deletedAt IS NULL THEN MAX(updatedAt, :at) ELSE updatedAt END WHERE groupParentId IN (:parentIds)")
    protected abstract suspend fun releaseChildren(parentIds: List<String>, at: Long)

    /** Sustituye el SET_NULL de la clave foránea: el apunte se marca, no se elimina. */
    @Query("UPDATE notification_record SET transactionId = NULL WHERE transactionId IN (:ids)")
    protected abstract suspend fun clearNotificationRecords(ids: List<String>)

    @Query("UPDATE txn SET deletedAt = :at, updatedAt = :at, groupParentId = NULL WHERE id IN (:ids) AND deletedAt IS NULL")
    protected abstract suspend fun markRows(ids: List<String>, at: Long)

    @Query("SELECT COUNT(*) FROM txn WHERE accountId = :accountId AND deletedAt IS NULL")
    abstract suspend fun countForAccount(accountId: String): Int

    @Query("SELECT * FROM txn WHERE accountId = :accountId AND source != 'IMPORTACION' AND deletedAt IS NULL AND epochDay <= :untilEpochDay")
    abstract suspend fun getNotImportedForAccount(accountId: String, untilEpochDay: Long): List<TransactionEntity>

    @Query("SELECT COUNT(*) FROM txn WHERE categoryId IN (:categoryIds) AND deletedAt IS NULL")
    abstract suspend fun countForCategories(categoryIds: List<String>): Int

    /** Mueve también las filas marcadas (siguen existiendo); solo las vivas cambian de hora de edición. */
    @Query("UPDATE txn SET categoryId = :targetId, updatedAt = CASE WHEN deletedAt IS NULL THEN :updatedAt ELSE updatedAt END WHERE categoryId IN (:categoryIds)")
    abstract suspend fun moveCategories(categoryIds: List<String>, targetId: String?, updatedAt: Long)
}

@Dao
interface TransferDao {
    /** Solo las vivas; la copia de seguridad usa [getAllIncludingDeleted]. */
    @Query("SELECT * FROM transfer WHERE deletedAt IS NULL ORDER BY id")
    suspend fun getAllLive(): List<TransferEntity>

    @Query("SELECT * FROM transfer ORDER BY id")
    suspend fun getAllIncludingDeleted(): List<TransferEntity>

    @Query("DELETE FROM transfer")
    suspend fun deleteAllForRestore()

    @Insert
    suspend fun insertAllForRestore(entities: List<TransferEntity>)

    @Query("SELECT * FROM transfer WHERE deletedAt IS NULL ORDER BY epochDay DESC, createdAt DESC")
    fun observeAll(): Flow<List<TransferEntity>>

    @Query("SELECT * FROM transfer WHERE id = :id AND deletedAt IS NULL")
    suspend fun getById(id: String): TransferEntity?

    /** Solo para regenerar repeticiones con id determinista: incluye la fila marcada. */
    @Query("SELECT * FROM transfer WHERE id = :id")
    suspend fun getByIdIncludingDeleted(id: String): TransferEntity?

    @Upsert
    suspend fun upsert(entity: TransferEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(entity: TransferEntity): Long

    @Transaction
    suspend fun markDeleted(id: String, at: Long) = markRows(listOf(id), at)

    @Query("""
        SELECT id, epochDay FROM transfer
        WHERE (id LIKE :idPrefix OR id IN (:remoteIds)) AND epochDay >= :fromEpochDay AND deletedAt IS NULL
          AND (:markPrefix IS NULL OR NOT EXISTS (SELECT 1 FROM sync_cursor WHERE tabla = :markPrefix || transfer.id))
    """)
    suspend fun liveRecurringFutureIds(
        idPrefix: String, remoteIds: List<String>, fromEpochDay: Long, markPrefix: String?,
    ): List<RecurringOccurrence>

    @Transaction
    suspend fun markRows(ids: List<String>, at: Long) {
        clearNotificationRecords(ids)
        markTransfers(ids, at)
    }

    @Query("UPDATE notification_record SET transferId = NULL WHERE transferId IN (:ids)")
    suspend fun clearNotificationRecords(ids: List<String>)

    @Query("UPDATE transfer SET deletedAt = :at, updatedAt = :at WHERE id IN (:ids) AND deletedAt IS NULL")
    suspend fun markTransfers(ids: List<String>, at: Long)

    @Query("SELECT COUNT(*) FROM transfer WHERE (fromAccountId = :accountId OR toAccountId = :accountId) AND deletedAt IS NULL")
    suspend fun countForAccount(accountId: String): Int

    @Query("SELECT COUNT(*) FROM transfer WHERE categoryId IN (:categoryIds) AND deletedAt IS NULL")
    suspend fun countForCategories(categoryIds: List<String>): Int

    /** Mueve también las filas marcadas (siguen existiendo); solo las vivas cambian de hora de edición. */
    @Query("UPDATE transfer SET categoryId = :targetId, updatedAt = CASE WHEN deletedAt IS NULL THEN :updatedAt ELSE updatedAt END WHERE categoryId IN (:categoryIds)")
    suspend fun moveCategories(categoryIds: List<String>, targetId: String?, updatedAt: Long)
}

@Dao
interface BudgetDao {
    /** Solo los vivos; la copia de seguridad usa [getAllIncludingDeleted]. */
    @Query("SELECT * FROM budget WHERE deletedAt IS NULL ORDER BY id")
    suspend fun getAllLive(): List<BudgetEntity>

    @Query("SELECT * FROM budget ORDER BY id")
    suspend fun getAllIncludingDeleted(): List<BudgetEntity>

    /** Solo las vivas; la copia de seguridad usa [getAllRulesIncludingDeleted]. */
    @Query("SELECT * FROM budget_category WHERE deletedAt IS NULL ORDER BY budgetId, categoryId")
    suspend fun getAllRulesLive(): List<BudgetCategoryEntity>

    @Query("SELECT * FROM budget_category ORDER BY budgetId, categoryId")
    suspend fun getAllRulesIncludingDeleted(): List<BudgetCategoryEntity>

    @Query("DELETE FROM budget_category")
    suspend fun deleteAllRulesForRestore()

    @Query("DELETE FROM budget")
    suspend fun deleteAllForRestore()

    @Insert
    suspend fun insertAllForRestore(entities: List<BudgetEntity>)

    @Insert
    suspend fun insertAllRulesForRestore(entities: List<BudgetCategoryEntity>)

    @Query("SELECT * FROM budget WHERE deletedAt IS NULL ORDER BY archived, createdAt")
    fun observeAllEntities(): Flow<List<BudgetEntity>>

    @Query("SELECT * FROM budget_category WHERE deletedAt IS NULL ORDER BY budgetId, categoryId")
    fun observeAllRules(): Flow<List<BudgetCategoryEntity>>

    @Query("SELECT * FROM budget_category WHERE budgetId = :budgetId AND deletedAt IS NULL")
    suspend fun getRulesForBudget(budgetId: String): List<BudgetCategoryEntity>

    /** Reglas del presupuesto con las marcadas: para decidir qué marcar, reactivar o dejar al guardar. */
    @Query("SELECT * FROM budget_category WHERE budgetId = :budgetId")
    suspend fun getRulesForBudgetIncludingDeleted(budgetId: String): List<BudgetCategoryEntity>

    @Query("SELECT * FROM budget WHERE id = :id AND deletedAt IS NULL")
    suspend fun getById(id: String): BudgetEntity?

    @Upsert
    suspend fun upsert(entity: BudgetEntity)

    @Upsert
    suspend fun upsertRules(rules: List<BudgetCategoryEntity>)

    @Query("UPDATE budget_category SET deletedAt = :at, updatedAt = :at WHERE budgetId = :budgetId AND categoryId IN (:categoryIds) AND deletedAt IS NULL")
    suspend fun markRulesDeleted(budgetId: String, categoryIds: List<String>, at: Long)

    @Query("UPDATE budget_category SET deletedAt = :at, updatedAt = :at WHERE budgetId = :budgetId AND deletedAt IS NULL")
    suspend fun markRulesDeletedForBudget(budgetId: String, at: Long)

    @Query("UPDATE budget SET deletedAt = :at, updatedAt = :at WHERE id = :id AND deletedAt IS NULL")
    suspend fun markDeleted(id: String, at: Long)

    @Query("SELECT id FROM budget WHERE categoryId IN (:categoryIds) AND deletedAt IS NULL")
    suspend fun getIdsForDirectCategories(categoryIds: List<String>): List<String>

    @Query("SELECT DISTINCT budgetId FROM budget_category WHERE categoryId IN (:categoryIds) AND deletedAt IS NULL")
    suspend fun getIdsForRuleCategories(categoryIds: List<String>): List<String>

    /** Mueve también los marcados (siguen existiendo); solo los vivos cambian de hora de edición. */
    @Query("UPDATE budget SET categoryId = :targetId, updatedAt = CASE WHEN deletedAt IS NULL THEN :updatedAt ELSE updatedAt END WHERE categoryId IN (:categoryIds)")
    suspend fun moveDirectCategories(categoryIds: List<String>, targetId: String, updatedAt: Long)

    @Query("SELECT * FROM budget_category WHERE categoryId IN (:categoryIds) AND deletedAt IS NULL")
    suspend fun getRulesForCategories(categoryIds: List<String>): List<BudgetCategoryEntity>

    @Query("UPDATE budget_category SET deletedAt = :at, updatedAt = :at WHERE categoryId IN (:categoryIds) AND deletedAt IS NULL")
    suspend fun markRulesForCategoriesDeleted(categoryIds: List<String>, at: Long)
}

@Dao
interface NotificationDao {
    @Query("SELECT * FROM notification_structure ORDER BY id")
    suspend fun getAllStructuresForBackup(): List<NotificationStructureEntity>

    @Query("SELECT * FROM notification_rule ORDER BY id")
    suspend fun getAllRulesForBackup(): List<NotificationRuleEntity>

    @Query("SELECT * FROM notification_record ORDER BY id")
    suspend fun getAllRecordsForBackup(): List<NotificationRecordEntity>

    @Query("SELECT * FROM notification_record ORDER BY postedAt, createdAt")
    fun observeAllRecords(): Flow<List<NotificationRecordEntity>>

    @Insert suspend fun insertAllStructuresForRestore(rows: List<NotificationStructureEntity>)
    @Insert suspend fun insertAllRulesForRestore(rows: List<NotificationRuleEntity>)
    @Insert suspend fun insertAllRecordsForRestore(rows: List<NotificationRecordEntity>)
    @Query("DELETE FROM notification_record") suspend fun deleteAllRecordsForRestore()
    @Query("DELETE FROM notification_rule") suspend fun deleteAllRulesForRestore()
    @Query("DELETE FROM notification_structure") suspend fun deleteAllStructuresForRestore()

    @Query("SELECT * FROM notification_structure ORDER BY createdAt, id")
    fun observeStructures(): Flow<List<NotificationStructureEntity>>

    @Query("SELECT * FROM notification_structure WHERE packageName = :packageName AND enabled = 1 ORDER BY createdAt, id")
    suspend fun getEnabledStructures(packageName: String): List<NotificationStructureEntity>

    @Query("SELECT * FROM notification_structure WHERE id = :id")
    suspend fun getStructure(id: String): NotificationStructureEntity?

    @Upsert suspend fun upsertStructure(row: NotificationStructureEntity)
    @Query("DELETE FROM notification_structure WHERE id = :id") suspend fun deleteStructure(id: String)

    @Query("SELECT * FROM notification_rule WHERE structureId = :structureId ORDER BY createdAt, id")
    fun observeRules(structureId: String): Flow<List<NotificationRuleEntity>>

    @Query("SELECT * FROM notification_rule WHERE structureId = :structureId ORDER BY createdAt, id")
    suspend fun getStructureRules(structureId: String): List<NotificationRuleEntity>

    @Query("SELECT * FROM notification_record WHERE structureId = :structureId ORDER BY postedAt DESC, createdAt DESC, id")
    fun observeStructureRecords(structureId: String): Flow<List<NotificationRecordEntity>>

    @Query("SELECT * FROM notification_record WHERE structureId = :structureId ORDER BY postedAt DESC, createdAt DESC, id")
    suspend fun getStructureRecords(structureId: String): List<NotificationRecordEntity>

    @Query("SELECT * FROM notification_rule WHERE structureId = :structureId AND variableKey = :variableKey AND enabled = 1 LIMIT 1")
    suspend fun getEnabledRule(structureId: String, variableKey: String): NotificationRuleEntity?
    @Query("SELECT * FROM notification_rule WHERE structureId = :structureId AND variableKey = :variableKey LIMIT 1")
    suspend fun getRuleForKey(structureId: String, variableKey: String): NotificationRuleEntity?

    @Query("SELECT * FROM notification_rule WHERE id = :id") suspend fun getRule(id: String): NotificationRuleEntity?
    @Query("SELECT * FROM notification_rule WHERE enabled = 1 ORDER BY createdAt, id")
    fun observeEnabledRules(): Flow<List<NotificationRuleEntity>>
    @Upsert suspend fun upsertRule(row: NotificationRuleEntity)
    @Query("DELETE FROM notification_rule WHERE id = :id") suspend fun deleteRule(id: String)

    @Query("SELECT * FROM notification_record WHERE status = :status ORDER BY postedAt DESC, createdAt DESC")
    fun observeRecordsByStatus(status: String): Flow<List<NotificationRecordEntity>>

    @Query("""
        SELECT * FROM notification_record
        WHERE status = 'AUTOMATIZADA'
          AND ruleId IS NULL
          AND structureId IS NOT NULL
          AND variableText IS NOT NULL
          AND (transactionId IS NOT NULL OR syncMovementId IS NOT NULL)
        ORDER BY postedAt DESC, createdAt DESC
    """)
    fun observeRecordsUsingStructureDefaults(): Flow<List<NotificationRecordEntity>>

    @Query("""
        SELECT * FROM notification_record
        WHERE status = 'AUTOMATIZADA'
          AND ruleId IS NULL
          AND structureId IS NOT NULL
          AND variableText IS NOT NULL
          AND (transactionId IS NOT NULL OR syncMovementId IS NOT NULL)
        ORDER BY postedAt DESC, createdAt DESC
    """)
    suspend fun getRecordsUsingStructureDefaults(): List<NotificationRecordEntity>

    @Query("SELECT * FROM notification_rule WHERE enabled = 1 ORDER BY createdAt, id")
    suspend fun getEnabledRules(): List<NotificationRuleEntity>

    @Query("SELECT COUNT(*) FROM notification_record WHERE status = 'PENDIENTE_ESTRUCTURA'")
    suspend fun countPendingStructures(): Int

    @Query("SELECT * FROM notification_record WHERE id = :id") suspend fun getRecord(id: String): NotificationRecordEntity?
    @Query("SELECT * FROM notification_record WHERE transactionId = :transactionId LIMIT 1")
    suspend fun getRecordForTransaction(transactionId: String): NotificationRecordEntity?
    @Query("SELECT * FROM notification_record WHERE transferId = :transferId LIMIT 1")
    suspend fun getRecordForTransfer(transferId: String): NotificationRecordEntity?
    @Query("SELECT * FROM notification_record WHERE status IN ('PENDIENTE_ESTRUCTURA','PENDIENTE_REGLA','PENDIENTE_CUENTA','PENDIENTE_SINCRONIZACION') ORDER BY createdAt, id")
    suspend fun getPendingRecords(): List<NotificationRecordEntity>
    @Query("""
        SELECT * FROM notification_record WHERE structureId = :structureId
        AND (transactionId IS NOT NULL OR transferId IS NOT NULL)
        AND (postedAt BETWEEN :fromInclusive AND :toInclusive OR id = :sourceId)
    """)
    suspend fun getLinkedRecords(structureId: String, fromInclusive: Long, toInclusive: Long, sourceId: String?): List<NotificationRecordEntity>

    @Query("SELECT * FROM notification_record WHERE packageName = :packageName AND status = 'ARCHIVADA'")
    suspend fun getArchivedRecords(packageName: String): List<NotificationRecordEntity>

    @Query("SELECT * FROM notification_record WHERE packageName = :packageName AND status != 'ARCHIVADA' AND postedAt BETWEEN :fromInclusive AND :toInclusive")
    suspend fun getRecordsBetween(packageName: String, fromInclusive: Long, toInclusive: Long): List<NotificationRecordEntity>
    @Upsert suspend fun upsertRecord(row: NotificationRecordEntity)
    @Query("UPDATE notification_record SET status = 'DESCARTADA' WHERE id = :id AND status != 'ARCHIVADA' AND transactionId IS NULL AND transferId IS NULL AND syncMovementId IS NULL")
    suspend fun discardRecord(id: String): Int
    @Query("UPDATE notification_record SET status = 'CREADA_MANUAL', transactionId = :transactionId WHERE id = :id AND status != 'ARCHIVADA' AND transactionId IS NULL AND transferId IS NULL AND syncMovementId IS NULL")
    suspend fun markRecordCreatedManually(id: String, transactionId: String): Int
    @Query("DELETE FROM notification_record WHERE status = 'DESCARTADA' AND createdAt < :cutoff")
    suspend fun deleteDiscardedRecordsOlderThan(cutoff: Long): Int

    @Query("SELECT * FROM notification_authorization ORDER BY packageName")
    suspend fun getAllAuthorizationsForBackup(): List<NotificationAuthorizationEntity>

    @Query("SELECT * FROM notification_account_mapping ORDER BY createdAt, id")
    suspend fun getAllAccountMappingsForBackup(): List<NotificationAccountMappingEntity>

    @Query("SELECT * FROM pending_proposal ORDER BY id")
    suspend fun getAllProposalsForBackup(): List<PendingProposalEntity>

    @Query("DELETE FROM pending_proposal")
    suspend fun deleteAllProposalsForRestore()

    @Query("DELETE FROM notification_authorization")
    suspend fun deleteAllAuthorizationsForRestore()

    @Query("DELETE FROM notification_account_mapping")
    suspend fun deleteAllAccountMappingsForRestore()

    @Insert
    suspend fun insertAllAuthorizationsForRestore(entities: List<NotificationAuthorizationEntity>)

    @Insert
    suspend fun insertAllAccountMappingsForRestore(entities: List<NotificationAccountMappingEntity>)

    @Insert
    suspend fun insertAllProposalsForRestore(entities: List<PendingProposalEntity>)

    @Query("SELECT * FROM notification_authorization ORDER BY createdAt, packageName")
    fun observeAuthorizationRules(): Flow<List<NotificationAuthorizationEntity>>

    @Query("SELECT * FROM notification_account_mapping ORDER BY createdAt, id")
    fun observeAccountMappings(): Flow<List<NotificationAccountMappingEntity>>

    @Query("SELECT * FROM notification_account_mapping WHERE packageName = :packageName ORDER BY createdAt, id")
    suspend fun getAccountMappings(packageName: String): List<NotificationAccountMappingEntity>

    @Query("SELECT * FROM notification_account_mapping WHERE packageName = :packageName AND keyNormalized = :keyNormalized LIMIT 1")
    suspend fun getAccountMapping(packageName: String, keyNormalized: String): NotificationAccountMappingEntity?

    @Insert
    suspend fun insertAccountMapping(entity: NotificationAccountMappingEntity)

    @Query("DELETE FROM notification_account_mapping WHERE id = :id AND packageName = :packageName")
    suspend fun deleteAccountMapping(packageName: String, id: String): Int

    @Query("SELECT * FROM notification_authorization WHERE authorized = 1")
    suspend fun getAuthorizedRules(): List<NotificationAuthorizationEntity>

    @Query("SELECT * FROM notification_authorization WHERE packageName = :packageName")
    suspend fun getAuthorizationRule(packageName: String): NotificationAuthorizationEntity?

    @Upsert
    suspend fun upsertAuthorizationRule(entity: NotificationAuthorizationEntity)

    @Query(
        "SELECT " +
            "(SELECT COUNT(*) FROM notification_authorization WHERE accountId = :accountId) + " +
            "(SELECT COUNT(*) FROM notification_account_mapping WHERE accountId = :accountId)",
    )
    suspend fun countAuthorizationsForAccount(accountId: String): Int

    @Query("UPDATE notification_authorization SET accountId = NULL WHERE accountId = :accountId")
    suspend fun clearAccountFromAuthorizations(accountId: String)

    @Query("DELETE FROM notification_account_mapping WHERE accountId = :accountId")
    suspend fun deleteAccountMappingsForAccount(accountId: String)

    @Query("UPDATE pending_proposal SET accountId = NULL WHERE accountId = :accountId AND status = 'PENDIENTE'")
    suspend fun clearAccountFromPendingProposals(accountId: String)

    @Query("SELECT COUNT(*) FROM pending_proposal WHERE accountId = :accountId")
    suspend fun countPendingProposalsForAccount(accountId: String): Int

    @Query("SELECT * FROM pending_proposal WHERE status = 'PENDIENTE' ORDER BY postedAt DESC, createdAt DESC")
    fun observePendingProposals(): Flow<List<PendingProposalEntity>>

    @Query("SELECT * FROM pending_proposal WHERE postedAt BETWEEN :fromInclusive AND :toInclusive")
    suspend fun getProposalsBetween(fromInclusive: Long, toInclusive: Long): List<PendingProposalEntity>

    @Upsert
    suspend fun upsertProposal(entity: PendingProposalEntity)

    @Query(
        "UPDATE pending_proposal SET status = :status, resultingTransactionId = :resultingTransactionId " +
            "WHERE id = :id AND status = 'PENDIENTE'",
    )
    suspend fun updatePendingStatus(id: String, status: String, resultingTransactionId: String?): Int

    @Query("SELECT * FROM notification_diagnostic ORDER BY createdAt DESC")
    fun observeDiagnostics(): Flow<List<NotificationDiagnosticEntity>>

    @Upsert
    suspend fun upsertDiagnostic(entity: NotificationDiagnosticEntity)

    @Query("UPDATE notification_diagnostic SET sampleText = NULL WHERE sampleText IS NOT NULL AND createdAt < :cutoff")
    suspend fun clearExpiredSamples(cutoff: Long): Int

    @Query("DELETE FROM notification_diagnostic WHERE createdAt < :cutoff")
    suspend fun deleteDiagnosticsOlderThan(cutoff: Long): Int

    @Query(
        "DELETE FROM notification_diagnostic WHERE id NOT IN " +
            "(SELECT id FROM notification_diagnostic ORDER BY createdAt DESC, id DESC LIMIT :limit)",
    )
    suspend fun trimDiagnostics(limit: Int): Int

    @Query("DELETE FROM notification_diagnostic")
    suspend fun clearDiagnostics()

    /** Sustituye el SET_NULL de las claves foráneas: la categoría se marca, no se elimina. */
    @Query("UPDATE notification_structure SET defaultCategoryId = NULL WHERE defaultCategoryId IN (:categoryIds)")
    suspend fun clearCategoryFromStructures(categoryIds: List<String>)

    @Query("UPDATE notification_rule SET categoryId = NULL WHERE categoryId IN (:categoryIds)")
    suspend fun clearCategoryFromRules(categoryIds: List<String>)
}

@Dao
interface RecurringRuleDao {
    @Query("SELECT id FROM recurring_rule WHERE deletedAt IS NOT NULL")
    suspend fun deletedRuleIds(): List<String>

    @Query("SELECT * FROM recurring_rule ORDER BY id")
    suspend fun getAllForBackup(): List<RecurringRuleEntity>

    @Query("DELETE FROM recurring_rule")
    suspend fun deleteAllForRestore()

    @Insert
    suspend fun insertAllForRestore(entities: List<RecurringRuleEntity>)

    @Query("SELECT * FROM recurring_rule ORDER BY id")
    fun observeAllIncludingDeleted(): Flow<List<RecurringRuleEntity>>

    @Query("SELECT * FROM recurring_rule WHERE deletedAt IS NULL ORDER BY archived, startEpochDay, createdAt")
    fun observeAll(): Flow<List<RecurringRuleEntity>>

    @Query("SELECT * FROM recurring_rule WHERE id = :id")
    suspend fun getByIdIncludingDeleted(id: String): RecurringRuleEntity?

    @Query("SELECT * FROM recurring_rule WHERE id = :id AND deletedAt IS NULL")
    suspend fun getById(id: String): RecurringRuleEntity?

    @Query("SELECT * FROM recurring_rule WHERE deletedAt IS NULL AND archived = 0 ORDER BY createdAt")
    suspend fun getActive(): List<RecurringRuleEntity>

    @Upsert
    suspend fun upsert(entity: RecurringRuleEntity)

    @Query("UPDATE recurring_rule SET archived = 1, updatedAt = :updatedAt WHERE productId IS NOT NULL AND archived = 0 AND deletedAt IS NULL")
    suspend fun archiveInvestments(updatedAt: Long)

    @Query("UPDATE recurring_rule SET lastGeneratedEpochDay = :epochDay WHERE id = :id AND deletedAt IS NULL")
    suspend fun setLastGenerated(id: String, epochDay: Long)

    @Query("SELECT COUNT(*) FROM recurring_rule WHERE (accountId = :accountId OR destinationAccountId = :accountId) AND deletedAt IS NULL")
    suspend fun countForAccount(accountId: String): Int

    @Query("SELECT COUNT(*) FROM recurring_rule WHERE deletedAt IS NULL AND categoryId IN (:categoryIds)")
    suspend fun countForCategories(categoryIds: List<String>): Int

    @Query("UPDATE recurring_rule SET categoryId = :targetId, updatedAt = :updatedAt WHERE deletedAt IS NULL AND categoryId IN (:categoryIds)")
    suspend fun moveCategories(categoryIds: List<String>, targetId: String?, updatedAt: Long)
}
