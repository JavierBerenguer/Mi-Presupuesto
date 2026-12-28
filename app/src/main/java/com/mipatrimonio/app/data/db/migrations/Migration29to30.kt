package com.mipatrimonio.app.data.db.migrations

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

val MIGRATION_29_30 = object : Migration(29, 30) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE sync_producto ADD COLUMN codigo TEXT")
        db.execSQL("ALTER TABLE sync_producto ADD COLUMN extra TEXT")
        db.execSQL("ALTER TABLE sync_valoracion ADD COLUMN valorMinor INTEGER")
        db.execSQL("ALTER TABLE sync_valoracion ADD COLUMN aportadoMinor INTEGER")
    }
}
