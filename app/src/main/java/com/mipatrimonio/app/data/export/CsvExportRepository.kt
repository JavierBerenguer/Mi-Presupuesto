package com.mipatrimonio.app.data.export

import androidx.room.withTransaction
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.db.toDomain

class CsvExportRepository(private val db: AppDatabase) {
    suspend fun load(): CsvExportData = db.withTransaction {
        val budgetDao = db.budgetDao()
        val rules = budgetDao.getAllRulesLive().groupBy { it.budgetId }
        CsvExportData(
            accounts = db.accountDao().getAllForBackup().map { it.toDomain() },
            accountBalances = db.accountBalanceDao().getAllForBackup().map { it.toDomain() },
            categories = db.categoryDao().getAllLive().map { it.toDomain() },
            transactions = db.transactionDao().getAllLive().map { it.toDomain() },
            transfers = db.transferDao().getAllLive().map { it.toDomain() },
            budgets = budgetDao.getAllLive().map { it.toDomain(rules[it.id].orEmpty()) },
            notificationStructures = db.notificationDao().getAllStructuresForBackup(),
            notificationRules = db.notificationDao().getAllRulesForBackup(),
            notificationRecords = db.notificationDao().getAllRecordsForBackup(),
        )
    }
}
