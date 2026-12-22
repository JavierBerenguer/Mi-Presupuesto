package com.mipatrimonio.app.data.db.migrations

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

val MIGRATION_27_28 = object : Migration(27, 28) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS `sync_precio` (`productoId` TEXT NOT NULL, `fecha` TEXT NOT NULL, `precioEur` TEXT NOT NULL, `clase` TEXT NOT NULL, `descargadoAt` TEXT NOT NULL, PRIMARY KEY(`productoId`))")
    }
}
