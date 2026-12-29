package com.mipatrimonio.app.data.db

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Relation

@Entity(tableName = "sync_perfil")
data class SyncPerfilEntity(@PrimaryKey val id: String, val nombre: String, val orden: Int, val deletedAt: String?, val updatedAt: String)

@Entity(tableName = "sync_producto")
data class SyncProductoEntity(
    @PrimaryKey val id: String, val perfilId: String, val nombre: String, val corto: String?,
    val tipo: String, val moneda: String, val identificador: String?, val deletedAt: String?,
    val updatedAt: String, val fuente: String? = null,
    val clase: String? = null, val entidad: String? = null,
    val codigo: String? = null, val extra: String? = null,
)

@Entity(tableName = "sync_movimiento")
data class SyncMovimientoEntity(
    @PrimaryKey val id: String, val perfilId: String, val productoId: String, val fecha: Long,
    val tipo: String, val unidades: String, val importeMinor: Long, val comisionMinor: Long?,
    val cuentaId: String?, val origen: String, val nota: String?, val deletedAt: String?, val updatedAt: String,
    val destinoId: String? = null, val unidadesDestino: String? = null,
    val retencionMinor: Long? = null,
    /** Hora en que la nube recibió la operación por primera vez; nula si aún no ha salido del móvil. */
    val creadoAt: String? = null,
    val total: String? = null,
    /** Datos de una importación local (JSON), con los mismos nombres que en la web. */
    val extra: String? = null,
)

@Entity(tableName = "sync_resumen")
data class SyncResumenEntity(@PrimaryKey val perfilId: String, val datosJson: String, val generadoAt: String, val updatedAt: String)

@Entity(tableName = "sync_movimiento_base", primaryKeys = ["perfilId", "id"])
data class SyncMovimientoBaseEntity(@Embedded val movimiento: SyncMovimientoEntity)

/** Versión que ya estuvo en la nube y después cambió: el próximo resumen puede haberse calculado con ella. */
@Entity(tableName = "sync_movimiento_anterior", primaryKeys = ["id", "updatedAt"])
data class SyncMovimientoAnteriorEntity(@Embedded val movimiento: SyncMovimientoEntity)

data class MovementBase(
    val perfilId: String,
    val generadoAt: String,
    @Relation(parentColumn = "perfilId", entityColumn = "perfilId", entity = SyncMovimientoBaseEntity::class)
    val movimientos: List<SyncMovimientoEntity>,
)

@Entity(tableName = "sync_valoracion")
data class SyncValoracionEntity(
    @PrimaryKey val id: String, val perfilId: String, val productoId: String, val fecha: String,
    val valorMinor: Long? = null, val aportadoMinor: Long? = null,
)

data class LastValuation(val productoId: String, val fecha: String)

@Entity(tableName = "sync_cierre", primaryKeys = ["productoId", "fecha"])
data class SyncCierreEntity(val productoId: String, val fecha: String, val precioEur: String)

@Entity(tableName = "sync_precio")
data class SyncPrecioEntity(
    @PrimaryKey val productoId: String, val fecha: String, val precioEur: String,
    val clase: String, val descargadoAt: String,
)

@Entity(tableName = "sync_outbox")
data class SyncOutboxEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0, val tabla: String, val filaId: String,
    val json: String, val intentos: Int = 0, val ultimoError: String? = null, val creadoAt: Long,
)

@Entity(tableName = "sync_cursor")
data class SyncCursorEntity(@PrimaryKey val tabla: String, val ultimoUpdatedAt: String)

@Entity(tableName = "sync_account_fingerprint")
data class SyncAccountFingerprintEntity(@PrimaryKey val accountId: String, val fingerprint: String)
