package com.mipatrimonio.app.data.db.migrations

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

val MIGRATION_31_32 = object : Migration(31, 32) {
    override fun migrate(db: SupportSQLiteDatabase) {
        for (table in listOf("sync_movimiento", "sync_movimiento_base", "sync_movimiento_anterior")) {
            db.execSQL("ALTER TABLE $table ADD COLUMN total TEXT")
        }
        db.execSQL("CREATE TABLE sync_intento (perfilId TEXT NOT NULL PRIMARY KEY, marca TEXT NOT NULL)")
        db.execSQL("DELETE FROM sync_historico WHERE clave = 'intento'")   // la marca pasa a su propia tabla
        db.execSQL("DELETE FROM sync_cursor WHERE tabla IN ('movimientos', 'valoraciones')")
    }
}
