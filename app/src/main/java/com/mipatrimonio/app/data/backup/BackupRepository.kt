package com.mipatrimonio.app.data.backup

import androidx.room.withTransaction
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.repository.SettingsRepository

class BackupRepository(
    private val db: AppDatabase,
    private val settings: SettingsRepository,
    private val appVersion: String,
    private val clock: () -> Long = System::currentTimeMillis,
    private val restoreCheckpoint: (String) -> Unit = {},
) {
    suspend fun export(): BackupData {
        val exportedSettings = settings.exportForBackup()
        return db.withTransaction {
            BackupData(
                createdAt = clock(),
                appVersion = appVersion,
                settings = exportedSettings,
                accounts = db.accountDao().getAllForBackup(),
                accountBalances = db.accountBalanceDao().getAllForBackup(),
                categories = db.categoryDao().getAllIncludingDeleted(),
                transactions = db.transactionDao().getAllIncludingDeleted(),
                transfers = db.transferDao().getAllIncludingDeleted(),
                budgets = db.budgetDao().getAllIncludingDeleted(),
                budgetCategories = db.budgetDao().getAllRulesIncludingDeleted(),
                recurringRules = db.recurringRuleDao().getAllForBackup(),
                authorizations = db.notificationDao().getAllAuthorizationsForBackup(),
                notificationAccountMappings = db.notificationDao().getAllAccountMappingsForBackup(),
                proposals = db.notificationDao().getAllProposalsForBackup(),
                notificationStructures = db.notificationDao().getAllStructuresForBackup(),
                notificationRules = db.notificationDao().getAllRulesForBackup(),
                notificationRecords = db.notificationDao().getAllRecordsForBackup(),
            )
        }
    }

    suspend fun restore(data: BackupData) {
        BackupValidator.validate(data)
        db.withTransaction {
            val sync = db.syncDao()
            sync.clearOutbox()
            sync.clearResumen()
            sync.clearBases()
            db.clearPriceCache()
            sync.clearMovimientos()
            sync.clearValoraciones()
            sync.clearProductos()
            sync.clearPerfiles()
            sync.clearCursors()
            sync.clearFingerprints()
            val notification = db.notificationDao()
            val budget = db.budgetDao()
            notification.deleteAllRecordsForRestore()
            notification.deleteAllRulesForRestore()
            notification.deleteAllStructuresForRestore()
            notification.deleteAllProposalsForRestore()
            notification.deleteAllAccountMappingsForRestore()
            notification.deleteAllAuthorizationsForRestore()
            db.recurringRuleDao().deleteAllForRestore()
            budget.deleteAllRulesForRestore()
            db.transferDao().deleteAllForRestore()
            db.transactionDao().deleteAllForRestore()
            budget.deleteAllForRestore()
            db.categoryDao().deleteAllForRestore()
            db.accountBalanceDao().deleteAllForRestore()
            db.accountDao().deleteAllForRestore()
            restoreCheckpoint("deleted")

            db.accountDao().insertAllForRestore(data.accounts)
            db.accountBalanceDao().insertAllForRestore(data.accountBalances)
            db.categoryDao().insertAllForRestore(data.categories)
            budget.insertAllForRestore(data.budgets)
            budget.insertAllRulesForRestore(data.budgetCategories)
            db.transactionDao().insertAllForRestore(data.transactions)
            db.transferDao().insertAllForRestore(data.transfers)
            db.recurringRuleDao().insertAllForRestore(data.recurringRules)
            notification.insertAllAuthorizationsForRestore(data.authorizations)
            notification.insertAllAccountMappingsForRestore(data.notificationAccountMappings)
            notification.insertAllStructuresForRestore(data.notificationStructures)
            notification.insertAllRulesForRestore(data.notificationRules)
            restoreCheckpoint("before_proposals")
            notification.insertAllProposalsForRestore(data.proposals)
            notification.insertAllRecordsForRestore(data.notificationRecords)
        }
        settings.applyBackup(data.settings)
        // Lo restaurado no debe fusionarse con Supabase sin querer: el usuario vuelve a encender la puerta.
        settings.setSyncLedgerEnabled(false)
    }
}

