package com.mipatrimonio.app.data.backup

import com.mipatrimonio.app.data.db.AccountEntity
import com.mipatrimonio.app.data.db.AccountBalanceEntity
import com.mipatrimonio.app.data.db.BudgetCategoryEntity
import com.mipatrimonio.app.data.db.BudgetEntity
import com.mipatrimonio.app.data.db.CategoryEntity
import com.mipatrimonio.app.data.db.NotificationAuthorizationEntity
import com.mipatrimonio.app.data.db.NotificationAccountMappingEntity
import com.mipatrimonio.app.data.db.NotificationRecordEntity
import com.mipatrimonio.app.data.db.NotificationRuleEntity
import com.mipatrimonio.app.data.db.NotificationStructureEntity
import com.mipatrimonio.app.data.db.PendingProposalEntity
import com.mipatrimonio.app.data.db.RecurringRuleEntity
import com.mipatrimonio.app.data.db.TransactionEntity
import com.mipatrimonio.app.data.db.TransferEntity

const val BACKUP_FORMAT = "mipatrimonio-backup"
const val BACKUP_FORMAT_VERSION = 1
const val BACKUP_DB_VERSION = 27

val BACKUP_TABLE_NAMES = listOf(
    "account", "account_balance", "category", "txn", "transfer", "budget", "budget_category",
    "recurring_rule", "notification_authorization", "notification_account_mapping", "pending_proposal",
    "notification_structure", "notification_rule", "notification_record",
)

data class BackupData(
    val createdAt: Long,
    val appVersion: String,
    val settings: Map<String, Any?>,
    val accounts: List<AccountEntity> = emptyList(),
    val accountBalances: List<AccountBalanceEntity> = emptyList(),
    val categories: List<CategoryEntity> = emptyList(),
    val transactions: List<TransactionEntity> = emptyList(),
    val transfers: List<TransferEntity> = emptyList(),
    val budgets: List<BudgetEntity> = emptyList(),
    val budgetCategories: List<BudgetCategoryEntity> = emptyList(),
    val recurringRules: List<RecurringRuleEntity> = emptyList(),
    val authorizations: List<NotificationAuthorizationEntity> = emptyList(),
    val notificationAccountMappings: List<NotificationAccountMappingEntity> = emptyList(),
    val proposals: List<PendingProposalEntity> = emptyList(),
    val notificationStructures: List<NotificationStructureEntity> = emptyList(),
    val notificationRules: List<NotificationRuleEntity> = emptyList(),
    val notificationRecords: List<NotificationRecordEntity> = emptyList(),
) {
    fun counts(): Map<String, Int> = linkedMapOf(
        "account" to accounts.size,
        "account_balance" to accountBalances.size,
        // Lo marcado como borrado no se cuenta: la pantalla muestra lo mismo que antes de las marcas.
        "category" to categories.count { it.deletedAt == null },
        "txn" to transactions.count { it.deletedAt == null },
        "transfer" to transfers.count { it.deletedAt == null },
        "budget" to budgets.count { it.deletedAt == null },
        "budget_category" to budgetCategories.count { it.deletedAt == null },
        "recurring_rule" to recurringRules.size,
        "notification_authorization" to authorizations.size,
        "notification_account_mapping" to notificationAccountMappings.size,
        "pending_proposal" to proposals.size,
        "notification_structure" to notificationStructures.size,
        "notification_rule" to notificationRules.size,
        "notification_record" to notificationRecords.size,
    )
}

data class BackupSummary(val createdAt: Long, val counts: Map<String, Int>)

sealed class BackupException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class InvalidPasswordOrDamaged(cause: Throwable? = null) :
        BackupException("Contraseña incorrecta o copia dañada", cause)
    class NotABackup : BackupException("El fichero no es una copia de Mi Patrimonio")
    class NewerVersion : BackupException("La copia es de una versión más nueva de la app")
    class InvalidData(message: String) : BackupException(message)
}

