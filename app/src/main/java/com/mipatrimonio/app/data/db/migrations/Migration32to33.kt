package com.mipatrimonio.app.data.db.migrations

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

val MIGRATION_32_33 = object : Migration(32, 33) {
    override fun migrate(db: SupportSQLiteDatabase) {
        for (table in listOf("sync_movimiento", "sync_movimiento_base", "sync_movimiento_anterior")) {
            db.execSQL("ALTER TABLE $table ADD COLUMN extra TEXT")
        }
    }
}
