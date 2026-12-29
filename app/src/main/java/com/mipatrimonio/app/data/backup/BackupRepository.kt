package com.mipatrimonio.app.data.backup

import androidx.room.withTransaction
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.repository.SettingsRepository
import com.mipatrimonio.app.data.sync.LOCAL_PROFILE
import com.mipatrimonio.app.data.sync.PORTFOLIO_UPLOAD_CURSOR
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withLock

class BackupRepository(
    private val db: AppDatabase,
    private val settings: SettingsRepository,
    private val appVersion: String,
    private val clock: () -> Long = System::currentTimeMillis,
    private val restoreCheckpoint: (String) -> Unit = {},
) {
    suspend fun export(): BackupData {
        val exportedSettings = settings.exportForBackup()
        val localOnly = settings.settings.first().localOnly
        return db.withTransaction {
            // Si solo quedan marcas de borrado, la copia no lleva inversiones y se puede restaurar también con cuenta.
            val local = LOCAL_PROFILE.takeIf { db.syncDao().hasInvestments(it) }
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
                investmentProducts = local?.let { db.syncDao().productosForBackup(it) }.orEmpty(),
                investmentMovements = local?.let { db.syncDao().movimientosOf(it) }.orEmpty(),
                investmentValuations = local?.let { db.syncDao().valoracionesForBackup(it) }.orEmpty(),
                investmentGoals = if (localOnly || local != null) {
                    listOfNotNull(db.syncDao().observeAjustes(LOCAL_PROFILE).first())
                } else emptyList(),
            )
        }
    }

    suspend fun restore(data: BackupData) = settings.investmentModeLock.withLock {
        BackupValidator.validate(data)
        db.withTransaction {
            val localOnly = settings.settings.first().localOnly
            val sync = db.syncDao()
            if (!localOnly && sync.cursor(PORTFOLIO_UPLOAD_CURSOR) != null) {
                throw BackupException.InvalidData("Termina de subir las inversiones antes de restaurar la copia.")
            }
            if (!localOnly && (data.hasInvestments || sync.hasInvestments(LOCAL_PROFILE))) {
                throw BackupException.InvalidData("Cierra sesión antes de restaurar la copia para proteger las inversiones locales.")
            }
            sync.clearOutbox()
            sync.clearResumen()
            sync.clearBases()
            db.clearPriceCache()
            sync.clearMovimientos()
            sync.clearValoraciones()
            sync.clearProductos()
            if (localOnly) sync.clearAjustes()   // con cuenta quedan guardados para cuando se cierre la sesión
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
            data.investmentProducts.forEach { sync.upsertProducto(it) }
            data.investmentMovements.forEach { sync.upsertMovimiento(it) }
            data.investmentValuations.forEach { sync.upsertValoracion(it) }
            data.investmentGoals.forEach { sync.upsertAjustes(it) }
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

