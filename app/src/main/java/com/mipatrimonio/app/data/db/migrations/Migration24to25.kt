package com.mipatrimonio.app.data.db.migrations

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

val MIGRATION_24_25 = object : Migration(24, 25) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "ALTER TABLE `notification_authorization` " +
                "ADD COLUMN `multiAccount` INTEGER NOT NULL DEFAULT 0",
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `notification_account_mapping` (
                `id` TEXT NOT NULL,
                `packageName` TEXT NOT NULL,
                `keyText` TEXT NOT NULL,
                `keyNormalized` TEXT NOT NULL,
                `accountId` TEXT NOT NULL,
                `createdAt` INTEGER NOT NULL,
                PRIMARY KEY(`id`),
                FOREIGN KEY(`packageName`) REFERENCES `notification_authorization`(`packageName`) ON UPDATE NO ACTION ON DELETE CASCADE,
                FOREIGN KEY(`accountId`) REFERENCES `account`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_notification_account_mapping_packageName` ON `notification_account_mapping` (`packageName`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_notification_account_mapping_accountId` ON `notification_account_mapping` (`accountId`)")
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_notification_account_mapping_packageName_keyNormalized` ON `notification_account_mapping` (`packageName`, `keyNormalized`)")
    }
}
