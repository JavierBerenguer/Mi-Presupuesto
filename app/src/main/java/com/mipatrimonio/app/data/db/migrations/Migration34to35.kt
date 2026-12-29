package com.mipatrimonio.app.data.db.migrations

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

val MIGRATION_34_35 = object : Migration(34, 35) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE notification_rule ADD COLUMN transferAccountId TEXT REFERENCES account(id) ON DELETE SET NULL")
        db.execSQL("CREATE INDEX index_notification_rule_transferAccountId ON notification_rule(transferAccountId)")
        db.execSQL("ALTER TABLE notification_record ADD COLUMN transferId TEXT REFERENCES transfer(id) ON DELETE SET NULL")
        db.execSQL("CREATE INDEX index_notification_record_transferId ON notification_record(transferId)")
    }
}
