package com.mipatrimonio.app.data.db

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "sync_serie", primaryKeys = ["clave", "fecha"])
data class SyncSerieEntity(val clave: String, val fecha: String, val valor: String)

@Entity(tableName = "sync_historico")
data class SyncHistoricoEntity(@PrimaryKey val clave: String, val desde: String)

@Entity(tableName = "sync_ajustes")
data class SyncAjustesEntity(@PrimaryKey val perfilId: String, val datosJson: String, val updatedAt: String)

data class LastDate(val clave: String, val fecha: String)

/** La última vez que se intentó completar el historial y lo que quedó sin conseguir, ver `HistoryPlan.kt`. */
@Entity(tableName = "sync_intento")
data class SyncIntentoEntity(@PrimaryKey val perfilId: String, val marca: String)
