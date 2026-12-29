package com.mipatrimonio.app.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.withTransaction
import com.mipatrimonio.app.data.db.migrations.MIGRATION_1_2
import com.mipatrimonio.app.data.db.migrations.MIGRATION_2_3
import com.mipatrimonio.app.data.db.migrations.MIGRATION_3_4
import com.mipatrimonio.app.data.db.migrations.MIGRATION_4_5
import com.mipatrimonio.app.data.db.migrations.MIGRATION_5_6
import com.mipatrimonio.app.data.db.migrations.MIGRATION_6_7
import com.mipatrimonio.app.data.db.migrations.MIGRATION_7_8
import com.mipatrimonio.app.data.db.migrations.MIGRATION_8_9
import com.mipatrimonio.app.data.db.migrations.MIGRATION_9_10
import com.mipatrimonio.app.data.db.migrations.MIGRATION_10_11
import com.mipatrimonio.app.data.db.migrations.MIGRATION_11_12
import com.mipatrimonio.app.data.db.migrations.MIGRATION_12_13
import com.mipatrimonio.app.data.db.migrations.MIGRATION_13_14
import com.mipatrimonio.app.data.db.migrations.MIGRATION_14_15
import com.mipatrimonio.app.data.db.migrations.MIGRATION_15_16
import com.mipatrimonio.app.data.db.migrations.MIGRATION_16_17
import com.mipatrimonio.app.data.db.migrations.MIGRATION_17_18
import com.mipatrimonio.app.data.db.migrations.MIGRATION_18_19
import com.mipatrimonio.app.data.db.migrations.MIGRATION_19_20
import com.mipatrimonio.app.data.db.migrations.MIGRATION_20_21
import com.mipatrimonio.app.data.db.migrations.MIGRATION_21_22
import com.mipatrimonio.app.data.db.migrations.MIGRATION_22_23
import com.mipatrimonio.app.data.db.migrations.MIGRATION_23_24
import com.mipatrimonio.app.data.db.migrations.MIGRATION_24_25
import com.mipatrimonio.app.data.db.migrations.MIGRATION_25_26
import com.mipatrimonio.app.data.db.migrations.MIGRATION_26_27
import com.mipatrimonio.app.data.db.migrations.MIGRATION_27_28
import com.mipatrimonio.app.data.db.migrations.MIGRATION_28_29
import com.mipatrimonio.app.data.db.migrations.MIGRATION_29_30
import com.mipatrimonio.app.data.db.migrations.MIGRATION_30_31
import com.mipatrimonio.app.data.db.migrations.MIGRATION_31_32
import com.mipatrimonio.app.data.db.migrations.MIGRATION_32_33
import com.mipatrimonio.app.data.db.migrations.MIGRATION_33_34
import com.mipatrimonio.app.data.db.migrations.MIGRATION_34_35

@Database(
    entities = [
        AccountEntity::class,
        AccountBalanceEntity::class,
        CategoryEntity::class,
        TransactionEntity::class,
        TransferEntity::class,
        BudgetEntity::class,
        BudgetCategoryEntity::class,
        NotificationAuthorizationEntity::class,
        NotificationAccountMappingEntity::class,
        PendingProposalEntity::class,
        NotificationDiagnosticEntity::class,
        RecurringRuleEntity::class,
        NotificationStructureEntity::class,
        NotificationRuleEntity::class,
        NotificationRecordEntity::class,
        SyncPerfilEntity::class, SyncProductoEntity::class, SyncMovimientoEntity::class,
        SyncResumenEntity::class, SyncPrecioEntity::class, SyncOutboxEntity::class, SyncCursorEntity::class,
        SyncAccountFingerprintEntity::class,
        SyncMovimientoBaseEntity::class, SyncMovimientoAnteriorEntity::class, SyncCierreEntity::class, SyncValoracionEntity::class,
        SyncSerieEntity::class, SyncHistoricoEntity::class, SyncAjustesEntity::class, SyncIntentoEntity::class,
    ],
    version = 35,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    private val priceClearGeneration = java.util.concurrent.atomic.AtomicLong()
    abstract fun accountDao(): AccountDao
    abstract fun accountBalanceDao(): AccountBalanceDao
    abstract fun categoryDao(): CategoryDao
    abstract fun transactionDao(): TransactionDao
    abstract fun transferDao(): TransferDao
    abstract fun budgetDao(): BudgetDao
    abstract fun notificationDao(): NotificationDao
    abstract fun recurringRuleDao(): RecurringRuleDao
    abstract fun syncDao(): SyncDao

    fun priceClearGeneration(): Long = priceClearGeneration.get()

    suspend fun clearPriceCache() = withTransaction {
        syncDao().clearPrecios()
        syncDao().clearCierres()
        syncDao().clearSeries()
        syncDao().clearHistorico()
        syncDao().clearIntentos()
        priceClearGeneration.incrementAndGet()
    }

    companion object {
        const val NAME = "mi_patrimonio.db"

        /** Las migraciones futuras se añaden con `.addMigrations(...)`; nunca `fallbackToDestructiveMigration`. */
        fun create(context: Context): AppDatabase =
            Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, NAME)
                .addMigrations(
                    MIGRATION_1_2,
                    MIGRATION_2_3,
                    MIGRATION_3_4,
                    MIGRATION_4_5,
                    MIGRATION_5_6,
                    MIGRATION_6_7,
                    MIGRATION_7_8,
                    MIGRATION_8_9,
                    MIGRATION_9_10,
                    MIGRATION_10_11,
                    MIGRATION_11_12,
                    MIGRATION_12_13,
                    MIGRATION_13_14,
                    MIGRATION_14_15,
                    MIGRATION_15_16,
                    MIGRATION_16_17,
                    MIGRATION_17_18,
                    MIGRATION_18_19,
                    MIGRATION_19_20,
                    MIGRATION_20_21,
                    MIGRATION_21_22,
                    MIGRATION_22_23,
                    MIGRATION_23_24,
                    MIGRATION_24_25,
                    MIGRATION_25_26,
                    MIGRATION_26_27,
                    MIGRATION_27_28,
                    MIGRATION_28_29,
                    MIGRATION_29_30,
                    MIGRATION_30_31,
                    MIGRATION_31_32,
                    MIGRATION_32_33,
                    MIGRATION_33_34,
                    MIGRATION_34_35,
                )
                .build()
    }
}
