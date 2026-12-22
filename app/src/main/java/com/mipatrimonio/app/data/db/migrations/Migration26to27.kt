package com.mipatrimonio.app.data.db.migrations

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Borrados marcados y hora de edición (T-138). Las filas existentes no cambian: `deletedAt` queda nulo,
 * `updatedAt` vale 0 en categorías y reglas de presupuesto y `createdAt` en presupuestos.
 */
val MIGRATION_26_27 = object : Migration(26, 27) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE txn ADD COLUMN deletedAt INTEGER")
        db.execSQL("ALTER TABLE transfer ADD COLUMN deletedAt INTEGER")
        db.execSQL("ALTER TABLE category ADD COLUMN deletedAt INTEGER")
        db.execSQL("ALTER TABLE category ADD COLUMN updatedAt INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE budget ADD COLUMN deletedAt INTEGER")
        db.execSQL("ALTER TABLE budget ADD COLUMN updatedAt INTEGER NOT NULL DEFAULT 0")
        db.execSQL("UPDATE budget SET updatedAt = createdAt")
        db.execSQL("ALTER TABLE budget_category ADD COLUMN deletedAt INTEGER")
        db.execSQL("ALTER TABLE budget_category ADD COLUMN updatedAt INTEGER NOT NULL DEFAULT 0")
    }
}
