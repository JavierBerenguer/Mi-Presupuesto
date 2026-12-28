package com.mipatrimonio.app.data.db

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "sync_serie", primaryKeys = ["clave", "fecha"])
data class SyncSerieEntity(val clave: String, val fecha: String, val valor: String)

@Entity(tableName = "sync_historico")
data class SyncHistoricoEntity(@PrimaryKey val clave: String, val desde: String)

@Entity(tableName = "sync_ajustes")
data class SyncAjustesEntity(@PrimaryKey val perfilId: String, val datosJson: String, val updatedAt: String)

/** El último día guardado de un producto o una serie, con la misma clave que `sync_historico`. */
data class LastDate(val clave: String, val fecha: String)
