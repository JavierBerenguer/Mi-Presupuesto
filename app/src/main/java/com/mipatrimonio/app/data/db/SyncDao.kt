package com.mipatrimonio.app.data.db

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException
import kotlinx.coroutines.flow.Flow

private fun instant(value: String) = try {
    OffsetDateTime.parse(value.trim().replace(' ', 'T')).toInstant()
} catch (_: DateTimeParseException) {
    null
}

@Dao
interface SyncDao {
    @Query("SELECT * FROM sync_perfil WHERE deletedAt IS NULL ORDER BY orden, nombre") fun observePerfiles(): Flow<List<SyncPerfilEntity>>
    @Query("SELECT * FROM sync_producto WHERE perfilId = :perfilId AND deletedAt IS NULL ORDER BY nombre") fun observeProductos(perfilId: String): Flow<List<SyncProductoEntity>>
    @Query("SELECT * FROM sync_movimiento WHERE perfilId = :perfilId AND deletedAt IS NULL ORDER BY fecha DESC") fun observeMovimientos(perfilId: String): Flow<List<SyncMovimientoEntity>>
    @Query("SELECT * FROM sync_resumen WHERE perfilId = :perfilId") fun observeResumen(perfilId: String): Flow<SyncResumenEntity?>
    @Query("SELECT perfilId FROM sync_resumen") suspend fun summaryProfiles(): List<String>
    @Query("SELECT generadoAt FROM sync_resumen WHERE perfilId = :perfilId") suspend fun summaryTime(perfilId: String): String?

    // El cursor conserva la fecha incluso para una base sin movimientos.
    @Transaction
    @Query("SELECT :perfilId AS perfilId, ultimoUpdatedAt AS generadoAt FROM sync_cursor WHERE tabla = '" + LedgerNames.BASE + "' || :perfilId")
    fun observeBase(perfilId: String): Flow<MovementBase?>

    @Query("SELECT * FROM sync_movimiento_base WHERE perfilId = :perfilId")
    suspend fun baseMovimientos(perfilId: String): List<SyncMovimientoEntity>
    @Query("SELECT * FROM sync_movimiento WHERE perfilId = :perfilId")
    suspend fun movimientosOf(perfilId: String): List<SyncMovimientoEntity>
    @Query("SELECT filaId FROM sync_outbox WHERE tabla = 'movimientos'")
    suspend fun pendingMovementIds(): List<String>
    @Upsert suspend fun upsertBase(values: List<SyncMovimientoBaseEntity>)
    @Query("DELETE FROM sync_movimiento_base WHERE perfilId IN (:ids)") suspend fun deleteBaseRows(ids: List<String>)
    @Query("DELETE FROM sync_movimiento_base") suspend fun clearBaseRows()
    @Query("DELETE FROM sync_cursor WHERE tabla GLOB '" + LedgerNames.BASE + "*'") suspend fun clearBaseMarkers()
    @Query("DELETE FROM sync_cursor WHERE tabla NOT GLOB '" + LedgerNames.BASE + "*'") suspend fun clearSyncCursors()

    @Transaction
    suspend fun clearBases() {
        clearBaseRows()
        clearBaseMarkers()
    }

    @Transaction
    suspend fun deleteBasesOf(ids: List<String>) {
        deleteBaseRows(ids)
        ids.forEach { deleteCursor(LedgerNames.BASE + it) }
    }

    @Transaction
    suspend fun ensureBase(perfilId: String) {
        val generated = summaryTime(perfilId) ?: return
        val cutoff = instant(generated) ?: return
        val key = LedgerNames.BASE + perfilId
        val previous = cursor(key)?.ultimoUpdatedAt
        if (previous == generated) return
        if (previous?.let(::instant) != cutoff) {
            val pending = pendingMovementIds().toSet()
            val old = baseMovimientos(perfilId).associateBy { it.id }
            val rows = movimientosOf(perfilId).mapNotNull { row ->
                val updated = instant(row.updatedAt)
                when {
                    row.id in pending || updated == null || updated > cutoff -> old[row.id]
                    row.deletedAt == null -> row
                    else -> null
                }
            }
            deleteBaseRows(listOf(perfilId))
            upsertBase(rows.map(::SyncMovimientoBaseEntity))
        }
        upsertCursor(SyncCursorEntity(key, generated))
    }

    @Query("SELECT productoId, MAX(fecha) AS fecha FROM sync_valoracion GROUP BY productoId") fun observeLastValuations(): Flow<List<LastValuation>>
    @Upsert suspend fun upsertValoracion(value: SyncValoracionEntity)
    @Query("DELETE FROM sync_valoracion WHERE id = :id") suspend fun deleteValoracion(id: String)
    @Query("DELETE FROM sync_valoracion WHERE perfilId IN (:ids)") suspend fun deleteValoracionesOf(ids: List<String>)
    @Query("DELETE FROM sync_valoracion") suspend fun clearValoraciones()
    @Query("SELECT * FROM sync_cierre") fun observeCierres(): Flow<List<SyncCierreEntity>>
    @Upsert suspend fun upsertCierres(values: List<SyncCierreEntity>)
    @Query("DELETE FROM sync_cierre") suspend fun clearCierres()
    @Query("DELETE FROM sync_cierre WHERE productoId IN (:ids)") suspend fun deleteCierres(ids: List<String>)
    @Query("SELECT DISTINCT productoId FROM sync_cierre") suspend fun cierreIds(): List<String>
    @Query("SELECT * FROM sync_precio") fun observePrecios(): Flow<List<SyncPrecioEntity>>
    @Query("SELECT * FROM sync_precio") suspend fun allPrecios(): List<SyncPrecioEntity>
    @Query("SELECT * FROM sync_producto") fun observeAllProductos(): Flow<List<SyncProductoEntity>>
    @Query("SELECT * FROM sync_movimiento WHERE id = :id") suspend fun movimiento(id: String): SyncMovimientoEntity?
    @Query("SELECT * FROM sync_movimiento") suspend fun allMovimientos(): List<SyncMovimientoEntity>
    @Query("SELECT * FROM sync_movimiento WHERE cuentaId = :remoteAccountId AND deletedAt IS NULL")
    suspend fun movementsForAccount(remoteAccountId: String): List<SyncMovimientoEntity>
    @Query("SELECT COUNT(*) FROM sync_movimiento WHERE cuentaId = :remoteAccountId AND deletedAt IS NULL")
    suspend fun countMovementsForAccount(remoteAccountId: String): Int
    @Query("SELECT * FROM sync_producto WHERE id = :id") suspend fun producto(id: String): SyncProductoEntity?
    @Query("SELECT COUNT(*) FROM sync_producto") suspend fun productCount(): Int
    /** Primero las cuentas: los saldos y movimientos las referencian (clave foránea en Supabase). */
    @Query("SELECT * FROM sync_outbox ORDER BY CASE tabla WHEN 'cuentas_app' THEN 0 WHEN 'saldos_cuenta' THEN 1 ELSE 2 END, id LIMIT 1")
    suspend fun firstOutbox(): SyncOutboxEntity?
    @Query("SELECT COUNT(*) FROM sync_outbox WHERE tabla = :table AND filaId = :rowId")
    suspend fun pendingCount(table: String, rowId: String): Int
    @Query("SELECT json FROM sync_outbox WHERE tabla = 'movimientos' AND filaId = :id ORDER BY id DESC LIMIT 1")
    suspend fun latestMovementPayload(id: String): String?
    @Query("SELECT * FROM sync_outbox ORDER BY id") fun observeOutbox(): Flow<List<SyncOutboxEntity>>
    @Query("SELECT * FROM sync_cursor WHERE tabla = :tabla") suspend fun cursor(tabla: String): SyncCursorEntity?
    @Query("SELECT * FROM sync_account_fingerprint WHERE accountId = :id") suspend fun fingerprint(id: String): SyncAccountFingerprintEntity?
    // Tablas del libro (T-139): lecturas con filas marcadas, necesarias para enviar y recibir borrados.
    @Query("SELECT * FROM txn WHERE id > :after ORDER BY id LIMIT :limit")
    suspend fun transactionsAfterIncludingDeleted(after: String, limit: Int): List<TransactionEntity>
    @Query("SELECT * FROM transfer WHERE id > :after ORDER BY id LIMIT :limit")
    suspend fun transfersAfterIncludingDeleted(after: String, limit: Int): List<TransferEntity>
    @Query("SELECT id FROM txn") suspend fun transactionIdsIncludingDeleted(): List<String>
    @Query("SELECT id FROM transfer") suspend fun transferIdsIncludingDeleted(): List<String>
    @Query("SELECT id FROM category") suspend fun categoryIdsIncludingDeleted(): List<String>
    @Query("SELECT id FROM budget") suspend fun budgetIdsIncludingDeleted(): List<String>
    @Query("SELECT * FROM category WHERE id = :id") suspend fun categoryIncludingDeleted(id: String): CategoryEntity?
    @Query("SELECT * FROM budget WHERE id = :id") suspend fun budgetIncludingDeleted(id: String): BudgetEntity?
    @Query("SELECT id FROM category WHERE investmentKind = :kind AND id != :id LIMIT 1")
    suspend fun otherCategoryWithKindIncludingDeleted(kind: String, id: String): String?
    /** Marcas de envío del libro: clave `env:<tabla>:<id local>` y huella de lo último enviado (reutiliza `sync_cursor`). */
    @Query("SELECT * FROM sync_cursor WHERE substr(tabla, 1, length(:prefix)) = :prefix") suspend fun cursorsWithPrefix(prefix: String): List<SyncCursorEntity>
    @Upsert suspend fun upsertCursors(values: List<SyncCursorEntity>)
    /** Apuntes y transferencias de la cuenta, marcados o no, cuya fila no se ha enviado nunca. */
    @Query(
        "SELECT (SELECT COUNT(*) FROM txn WHERE accountId = :accountId AND NOT EXISTS " +
            "(SELECT 1 FROM sync_cursor WHERE tabla = '" + LedgerNames.MARK + LedgerNames.APUNTES + ":' || txn.id)) + " +
            "(SELECT COUNT(*) FROM transfer WHERE (fromAccountId = :accountId OR toAccountId = :accountId) AND NOT EXISTS " +
            "(SELECT 1 FROM sync_cursor WHERE tabla = '" + LedgerNames.MARK + LedgerNames.TRANSFERENCIAS + ":' || transfer.id))",
    )
    suspend fun countUnsentRowsOfAccountIncludingDeleted(accountId: String): Int
    @Query("SELECT * FROM sync_account_fingerprint") suspend fun allFingerprints(): List<SyncAccountFingerprintEntity>
    @Upsert suspend fun upsertPerfil(value: SyncPerfilEntity)
    @Upsert suspend fun upsertProducto(value: SyncProductoEntity)
    @Upsert suspend fun upsertMovimiento(value: SyncMovimientoEntity)
    @Upsert suspend fun upsertResumen(value: SyncResumenEntity)
    @Upsert suspend fun upsertPrecios(values: List<SyncPrecioEntity>)
    @Upsert suspend fun upsertCursor(value: SyncCursorEntity)
    @Upsert suspend fun upsertFingerprint(value: SyncAccountFingerprintEntity)
    @Upsert suspend fun upsertOutbox(value: SyncOutboxEntity)
    @Query("DELETE FROM sync_outbox WHERE id = :id") suspend fun deleteOutbox(id: Long)
    @Query("DELETE FROM sync_movimiento WHERE id = :id") suspend fun deleteMovement(id: String)
    @Query("DELETE FROM account_balance WHERE id = :id") suspend fun deleteBalance(id: String)
    @Query("""
        SELECT id FROM account_balance
        WHERE accountId = :account AND epochDay = :day AND deletedAt IS NULL AND id != :remoteId
          AND id IN (SELECT filaId FROM sync_outbox WHERE tabla = 'saldos_cuenta')
    """)
    suspend fun conflictingBalances(account: String, day: Long, remoteId: String): List<String>
    @Query("DELETE FROM sync_outbox WHERE tabla = :table AND filaId = :rowId") suspend fun deletePendingFor(table: String, rowId: String)
    @Query("SELECT id FROM sync_perfil") suspend fun perfilIds(): List<String>
    @Query("SELECT * FROM sync_outbox WHERE tabla = :table") suspend fun outboxFor(table: String): List<SyncOutboxEntity>
    @Query("UPDATE sync_outbox SET intentos = 0") suspend fun resetOutboxAttempts()
    /** UPDATE y no upsert: si la fila se sustituyó mientras se enviaba, no debe resucitar. */
    @Query("UPDATE sync_outbox SET intentos = intentos + 1, ultimoError = :error WHERE id = :id") suspend fun markOutboxFailed(id: Long, error: String?)
    /** Cada envío es el estado completo de la fila: solo vale el último encolado de cada una. */
    @Query("DELETE FROM sync_outbox WHERE id NOT IN (SELECT MAX(id) FROM sync_outbox GROUP BY tabla, filaId)") suspend fun dropSupersededOutbox()
    @Query("DELETE FROM sync_account_fingerprint WHERE accountId = :id") suspend fun deleteFingerprint(id: String)
    @Query("DELETE FROM sync_perfil WHERE id IN (:ids)") suspend fun deletePerfiles(ids: List<String>)
    @Query("DELETE FROM sync_producto WHERE perfilId IN (:ids)") suspend fun deleteProductosOf(ids: List<String>)
    @Query("DELETE FROM sync_movimiento WHERE perfilId IN (:ids)") suspend fun deleteMovimientosOf(ids: List<String>)
    @Query("DELETE FROM sync_resumen WHERE perfilId IN (:ids)") suspend fun deleteResumenOf(ids: List<String>)
    @Query("DELETE FROM sync_perfil") suspend fun clearPerfiles()
    @Query("DELETE FROM sync_producto") suspend fun clearProductos()
    @Query("DELETE FROM sync_movimiento") suspend fun clearMovimientos()
    @Query("DELETE FROM sync_resumen") suspend fun clearResumen()
    @Query("DELETE FROM sync_precio") suspend fun clearPrecios()
    @Query("DELETE FROM sync_precio WHERE productoId IN (:ids)") suspend fun deletePrecios(ids: List<String>)
    @Query("DELETE FROM sync_outbox") suspend fun clearOutbox()
    @Query("DELETE FROM sync_cursor") suspend fun clearCursors()
    @Query("DELETE FROM sync_cursor WHERE tabla = :tabla") suspend fun deleteCursor(tabla: String)
    @Query("DELETE FROM sync_account_fingerprint") suspend fun clearFingerprints()
}
