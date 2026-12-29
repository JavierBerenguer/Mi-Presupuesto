package com.mipatrimonio.app.data.db.migrations

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

val MIGRATION_30_31 = object : Migration(30, 31) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE sync_serie (clave TEXT NOT NULL, fecha TEXT NOT NULL, valor TEXT NOT NULL, PRIMARY KEY(clave, fecha))")
        db.execSQL("CREATE TABLE sync_historico (clave TEXT NOT NULL PRIMARY KEY, desde TEXT NOT NULL)")
        db.execSQL("CREATE TABLE sync_ajustes (perfilId TEXT NOT NULL PRIMARY KEY, datosJson TEXT NOT NULL, updatedAt TEXT NOT NULL)")
    }
}
