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
import com.mipatrimonio.app.data.db.SyncMovimientoEntity
import com.mipatrimonio.app.data.db.SyncProductoEntity
import com.mipatrimonio.app.data.db.SyncValoracionEntity
import com.mipatrimonio.app.data.db.TransactionEntity
import com.mipatrimonio.app.data.db.TransferEntity

const val BACKUP_FORMAT = "mipatrimonio-backup"
const val BACKUP_FORMAT_VERSION = 2
internal const val INVESTMENTS_FORMAT_VERSION = 2
const val BACKUP_DB_VERSION = 27

internal val investmentTables = listOf("investment_product", "investment_movement", "investment_valuation")
val BACKUP_TABLE_NAMES = listOf(
    "account", "account_balance", "category", "txn", "transfer", "budget", "budget_category",
    "recurring_rule", "notification_authorization", "notification_account_mapping", "pending_proposal",
    "notification_structure", "notification_rule", "notification_record",
) + investmentTables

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
    val investmentProducts: List<SyncProductoEntity> = emptyList(),
    val investmentMovements: List<SyncMovimientoEntity> = emptyList(),
    val investmentValuations: List<SyncValoracionEntity> = emptyList(),
) {
    val hasInvestments: Boolean
        get() = investmentProducts.isNotEmpty() || investmentMovements.isNotEmpty() || investmentValuations.isNotEmpty()

    fun counts(): Map<String, Int> = linkedMapOf(
        "account" to accounts.size,
        "account_balance" to accountBalances.size,
        "category" to categories.size,
        "txn" to transactions.size,
        "transfer" to transfers.size,
        "budget" to budgets.size,
        "budget_category" to budgetCategories.size,
        "recurring_rule" to recurringRules.size,
        "notification_authorization" to authorizations.size,
        "notification_account_mapping" to notificationAccountMappings.size,
        "pending_proposal" to proposals.size,
        "notification_structure" to notificationStructures.size,
        "notification_rule" to notificationRules.size,
        "notification_record" to notificationRecords.size,
    ).apply {
        if (hasInvestments) {
            put("investment_product", investmentProducts.size)
            put("investment_movement", investmentMovements.size)
            put("investment_valuation", investmentValuations.size)
        }
    }

    /** Lo que ve el usuario: sin lo marcado como borrado (cuentas y saldos, como siempre). */
    fun visibleCounts(): Map<String, Int> = counts().toMutableMap().apply {
        put("category", categories.count { it.deletedAt == null })
        put("txn", transactions.count { it.deletedAt == null })
        put("transfer", transfers.count { it.deletedAt == null })
        put("budget", budgets.count { it.deletedAt == null })
        put("budget_category", budgetCategories.count { it.deletedAt == null })
        if (hasInvestments) {
            put("investment_product", investmentProducts.count { it.deletedAt == null })
            put("investment_movement", investmentMovements.count { it.deletedAt == null })
        }
    }
}

/** `counts` es lo que muestra la pantalla (sin lo marcado); `fileCounts`, lo que lleva el archivo. */
data class BackupSummary(val createdAt: Long, val counts: Map<String, Int>, val fileCounts: Map<String, Int> = counts)

sealed class BackupException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class InvalidPasswordOrDamaged(cause: Throwable? = null) :
        BackupException("Contraseña incorrecta o copia dañada", cause)
    class NotABackup : BackupException("El fichero no es una copia de Mi Patrimonio")
    class NewerVersion : BackupException("La copia es de una versión más nueva de la app")
    class InvalidData(message: String) : BackupException(message)
}

