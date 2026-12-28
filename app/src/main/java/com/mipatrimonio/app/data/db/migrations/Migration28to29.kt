package com.mipatrimonio.app.data.db.migrations

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

val MIGRATION_28_29 = object : Migration(28, 29) {
    override fun migrate(db: SupportSQLiteDatabase) {
        for ((table, key) in listOf("sync_movimiento_base" to "perfilId, id", "sync_movimiento_anterior" to "id, updatedAt")) {
            db.execSQL("""
                CREATE TABLE $table (
                    id TEXT NOT NULL, perfilId TEXT NOT NULL, productoId TEXT NOT NULL, fecha INTEGER NOT NULL,
                    tipo TEXT NOT NULL, unidades TEXT NOT NULL, importeMinor INTEGER NOT NULL, comisionMinor INTEGER,
                    cuentaId TEXT, origen TEXT NOT NULL, nota TEXT, deletedAt TEXT, updatedAt TEXT NOT NULL,
                    destinoId TEXT, unidadesDestino TEXT, retencionMinor INTEGER, creadoAt TEXT, PRIMARY KEY($key)
                )
            """)
        }
        db.execSQL("""
            CREATE TABLE sync_cierre (
                productoId TEXT NOT NULL, fecha TEXT NOT NULL, precioEur TEXT NOT NULL,
                PRIMARY KEY(productoId, fecha)
            )
        """)
        db.execSQL("""
            CREATE TABLE sync_valoracion (
                id TEXT NOT NULL PRIMARY KEY, perfilId TEXT NOT NULL, productoId TEXT NOT NULL, fecha TEXT NOT NULL
            )
        """)
        db.execSQL("ALTER TABLE sync_movimiento ADD COLUMN creadoAt TEXT")
        db.execSQL("ALTER TABLE sync_producto ADD COLUMN clase TEXT")
        db.execSQL("ALTER TABLE sync_producto ADD COLUMN entidad TEXT")
        db.execSQL("DELETE FROM sync_cursor WHERE tabla IN ('productos', 'movimientos')")
    }
}
