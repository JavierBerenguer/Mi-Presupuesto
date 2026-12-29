package com.mipatrimonio.app.data.db

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.mipatrimonio.app.data.sync.LOCAL_PROFILE
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import org.json.JSONObject

private fun instant(value: String) = try {
    OffsetDateTime.parse(value.trim().replace(' ', 'T')).toInstant()
} catch (_: DateTimeParseException) {
    null
}

private const val CLOCK_MARGIN_SECONDS = 2L

data class SummaryTimes(val generadoAt: String, val updatedAt: String)

/** La web publica la hora sin decimales. Nada posterior a la llegada del resumen a la nube puede estar dentro. */
private fun SummaryTimes.cutoff() = instant(generadoAt)?.plusSeconds(CLOCK_MARGIN_SECONDS)
    ?.let { listOfNotNull(it, instant(updatedAt)).min() }

@Dao
interface SyncDao {
    @Query("DELETE FROM sync_movimiento WHERE perfilId = :profile AND deletedAt IS NOT NULL")
    suspend fun purgeDeletedMovements(profile: String)

    @Query("DELETE FROM sync_producto WHERE perfilId = :profile AND deletedAt IS NOT NULL")
    suspend fun purgeDeletedProducts(profile: String)

    @Query("SELECT * FROM sync_producto WHERE perfilId = :perfilId")
    suspend fun productosForBackup(perfilId: String): List<SyncProductoEntity>

    @Query("SELECT * FROM sync_valoracion WHERE perfilId = :perfilId")
    suspend fun valoracionesForBackup(perfilId: String): List<SyncValoracionEntity>

    @Query("SELECT id FROM sync_valoracion WHERE perfilId = :profile AND productoId = :product AND fecha = :date LIMIT 1")
    suspend fun valuationOn(profile: String, product: String, date: String): String?

    @Query("SELECT * FROM sync_valoracion WHERE perfilId = :perfilId ORDER BY fecha DESC")
    fun observeValoraciones(perfilId: String): Flow<List<SyncValoracionEntity>>

    @Query("""
        SELECT EXISTS(SELECT 1 FROM sync_producto WHERE perfilId = :profile AND deletedAt IS NULL)
            OR EXISTS(SELECT 1 FROM sync_movimiento WHERE perfilId = :profile AND deletedAt IS NULL)
            OR EXISTS(SELECT 1 FROM sync_valoracion WHERE perfilId = :profile)
    """)
    suspend fun hasInvestments(profile: String): Boolean

    @Query("SELECT * FROM sync_perfil WHERE deletedAt IS NULL ORDER BY orden, nombre") fun observePerfiles(): Flow<List<SyncPerfilEntity>>
    @Query("SELECT * FROM sync_producto WHERE perfilId = :perfilId AND deletedAt IS NULL ORDER BY nombre") fun observeProductos(perfilId: String): Flow<List<SyncProductoEntity>>
    @Query("SELECT * FROM sync_movimiento WHERE perfilId = :perfilId AND deletedAt IS NULL ORDER BY fecha DESC") fun observeMovimientos(perfilId: String): Flow<List<SyncMovimientoEntity>>
    @Query("SELECT * FROM sync_resumen WHERE perfilId = :perfilId")
    fun observeResumen(perfilId: String): Flow<SyncResumenEntity?>

    @Query("SELECT EXISTS(SELECT 1 FROM sync_resumen JOIN sync_cursor ON ultimoUpdatedAt = updatedAt " +
        "WHERE perfilId = :perfilId AND tabla = '" + LedgerNames.EDIT + "' || :perfilId)")
    fun observeEditMarker(perfilId: String): Flow<Boolean>

    @Query("SELECT json FROM sync_outbox WHERE tabla IN ('productos', 'valoraciones', 'ajustes_cartera')")
    fun observePendingEdits(): Flow<List<String>>

    fun observeEdited(perfilId: String): Flow<Boolean> =
        combine(observeEditMarker(perfilId), observePendingEdits()) { marked, pending ->
            marked || pending.any { JSONObject(it).optString("perfil_id") == perfilId }
        }

    @Query("SELECT perfilId FROM sync_resumen") suspend fun summaryProfiles(): List<String>
    @Query("SELECT generadoAt, updatedAt FROM sync_resumen WHERE perfilId = :perfilId") suspend fun summaryTimes(perfilId: String): SummaryTimes?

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
    @Query("SELECT * FROM sync_movimiento_anterior WHERE perfilId = :perfilId")
    suspend fun previousVersions(perfilId: String): List<SyncMovimientoEntity>
    @Upsert suspend fun upsertPreviousVersions(values: List<SyncMovimientoAnteriorEntity>)
    @Query("DELETE FROM sync_movimiento_anterior WHERE perfilId IN (:ids)") suspend fun deletePreviousVersions(ids: List<String>)
    @Query("DELETE FROM sync_movimiento_anterior WHERE id = :id AND updatedAt = :at") suspend fun deletePreviousVersion(id: String, at: String)
    @Query("DELETE FROM sync_movimiento_anterior") suspend fun clearPreviousVersions()
    @Query("UPDATE sync_movimiento SET updatedAt = :at, creadoAt = COALESCE(creadoAt, :at) WHERE id = :id") suspend fun stampMovement(id: String, at: String)

    suspend fun keepVersion(value: SyncMovimientoEntity) = upsertPreviousVersions(listOf(SyncMovimientoAnteriorEntity(value)))

    /** Sustituye la operación y conserva la versión anterior si la nube ya la tenía. */
    @Transaction
    suspend fun replaceMovimiento(value: SyncMovimientoEntity) {
        val old = movimiento(value.id)
        val changed = old != null && if (old.deletedAt != null) old.updatedAt != value.updatedAt
            else old.copy(updatedAt = value.updatedAt, creadoAt = value.creadoAt) != value
        if (old != null && changed && pendingCount("movimientos", value.id) == 0) {
            keepVersion(old)
        }
        upsertMovimiento(value)
    }

    /** La hora de una operación enviada es la de su llegada a la nube, no la de cuando se anotó sin conexión. */
    @Transaction
    suspend fun movementSent(outboxId: Long, id: String, at: String) {
        deleteOutbox(outboxId)
        if (pendingCount("movimientos", id) > 0) return
        // Un resumen que ya está en el móvil no puede contar lo que se envía ahora, aunque el reloj del móvil vaya atrasado.
        val received = movimiento(id)?.let { summaryTimes(it.perfilId) }?.cutoff()?.plusSeconds(1)
        stampMovement(id, listOfNotNull(instant(at), received).maxOrNull()?.toString() ?: at)
    }
    @Query("DELETE FROM sync_cursor WHERE tabla GLOB '" + LedgerNames.BASE + "*'") suspend fun clearBaseMarkers()
    @Query("DELETE FROM sync_cursor WHERE tabla NOT GLOB '" + LedgerNames.BASE + "*'") suspend fun clearSyncCursors()

    @Transaction
    suspend fun clearBases() {
        clearBaseRows()
        clearPreviousVersions()
        clearBaseMarkers()
    }

    @Transaction
    suspend fun deleteBasesOf(ids: List<String>) {
        deleteBaseRows(ids)
        deletePreviousVersions(ids)
        ids.forEach { deleteCursor(LedgerNames.BASE + it) }
    }

    /**
     * Guarda las operaciones que incluye el resumen: de cada una, su última versión en la nube a la hora del cálculo.
     * Se puede repetir sin efecto, y así recoge una fila que llegue después del resumen que ya la contaba.
     */
    @Transaction
    suspend fun ensureBase(perfilId: String) {
        val summary = summaryTimes(perfilId) ?: return
        val cutoff = summary.cutoff() ?: return
        fun included(at: String?) = at?.let(::instant)?.let { it <= cutoff } == true
        val pending = pendingMovementIds().toSet()
        val current = movimientosOf(perfilId)
        val key = LedgerNames.BASE + perfilId
        val marked = cursor(key)?.ultimoUpdatedAt
        // Tras actualizar la app no se sabe si estas filas son nuevas o solo editadas: hay que volver a bajarlas.
        if (marked == null && current.any { it.id !in pending && it.creadoAt == null && !included(it.updatedAt) }) return
        val base = baseMovimientos(perfilId)
        val previous = previousVersions(perfilId)
        val versions = (base + previous + current.filterNot { it.id in pending })
            .filter { included(it.updatedAt) }.groupBy { it.id }
            .mapValues { (_, rows) -> rows.maxBy { instant(it.updatedAt)!! } }
        // El resumen la contaba, pero su versión de entonces no pasó por este móvil: se toma la actual para no sumarla otra vez.
        val unseen = current.filter { it.id !in versions && included(it.creadoAt) }
            .map { it.copy(deletedAt = null, updatedAt = it.creadoAt!!) }
        val rows = versions.values.filter { it.deletedAt == null } + unseen
        if (rows.toSet() != base.toSet()) {
            deleteBaseRows(listOf(perfilId))
            upsertBase(rows.map(::SyncMovimientoBaseEntity))
        }
        // La elegida se queda aunque esté borrada: es lo único que dice que el resumen ya no la contaba.
        previous.filter { included(it.updatedAt) && versions[it.id] != it }.forEach { deletePreviousVersion(it.id, it.updatedAt) }
        if (marked != summary.generadoAt) upsertCursor(SyncCursorEntity(key, summary.generadoAt))
    }

    @Query("SELECT productoId, MAX(fecha) AS fecha FROM sync_valoracion GROUP BY productoId") fun observeLastValuations(): Flow<List<LastValuation>>
    @Query("SELECT * FROM sync_valoracion WHERE id = :id") suspend fun valuation(id: String): SyncValoracionEntity?
    @Upsert suspend fun upsertValoracion(value: SyncValoracionEntity)
    @Query("DELETE FROM sync_valoracion WHERE id = :id") suspend fun deleteValoracion(id: String)
    @Query("DELETE FROM sync_valoracion WHERE perfilId IN (:ids)") suspend fun deleteValoracionesOf(ids: List<String>)
    @Query("DELETE FROM sync_valoracion") suspend fun clearValoraciones()
    @Query("""
        SELECT MIN(day) FROM (
            SELECT epochDay AS day FROM account_balance WHERE accountId = :id AND deletedAt IS NULL AND NOT :active
            UNION ALL SELECT epochDay - 1 FROM txn WHERE accountId = :id AND deletedAt IS NULL AND :active
            UNION ALL SELECT epochDay - 1 FROM transfer WHERE (fromAccountId = :id OR toAccountId = :id)
                AND deletedAt IS NULL AND :active
        )
    """)
    suspend fun firstBalanceDay(id: String, active: Boolean): Long?

    /** Cambia cuando un producto pasa a tener una primera operación distinta. */
    @Query("""
        SELECT id || ' ' || MIN(day) FROM (
            SELECT productoId AS id, fecha AS day FROM sync_movimiento WHERE perfilId = :profile AND deletedAt IS NULL
            UNION ALL SELECT destinoId, fecha FROM sync_movimiento
                WHERE perfilId = :profile AND deletedAt IS NULL AND destinoId IS NOT NULL
        ) GROUP BY id ORDER BY id
    """)
    fun observeFirstOperations(profile: String): Flow<List<String>>

    @Query("SELECT * FROM sync_serie") fun observeSeries(): Flow<List<SyncSerieEntity>>
    @Upsert suspend fun upsertSeries(values: List<SyncSerieEntity>)
    @Query("DELETE FROM sync_serie") suspend fun clearSeries()
    @Query("SELECT * FROM sync_historico") suspend fun historico(): List<SyncHistoricoEntity>
    @Query("SELECT 'p:' || productoId AS clave, MAX(fecha) AS fecha FROM sync_cierre GROUP BY productoId")
    suspend fun lastCloses(): List<LastDate>
    @Query("SELECT 's:' || clave AS clave, MAX(fecha) AS fecha FROM sync_serie GROUP BY clave")
    suspend fun lastSeries(): List<LastDate>
    @Query("SELECT EXISTS(SELECT 1 FROM sync_historico)") fun observeHasHistory(): Flow<Boolean>
    @Upsert suspend fun upsertHistorico(values: List<SyncHistoricoEntity>)
    @Query("DELETE FROM sync_historico") suspend fun clearHistorico()
    @Query("DELETE FROM sync_historico WHERE clave = :key") suspend fun deleteHistorico(key: String)
    @Query("DELETE FROM sync_precio WHERE productoId NOT IN (SELECT id FROM sync_producto WHERE perfilId = :keep)")
    suspend fun clearOtherPrices(keep: String)
    @Query("DELETE FROM sync_cierre WHERE productoId NOT IN (SELECT id FROM sync_producto WHERE perfilId = :keep)")
    suspend fun clearOtherCloses(keep: String)
    @Query("DELETE FROM sync_historico WHERE clave GLOB 'p:*' AND clave NOT IN (SELECT 'p:' || id FROM sync_producto WHERE perfilId = :keep)")
    suspend fun clearOtherHistory(keep: String)
    @Query("DELETE FROM sync_intento WHERE perfilId != :keep")
    suspend fun clearOtherAttempts(keep: String)

    @Query("SELECT id FROM sync_producto WHERE perfilId = :profile AND deletedAt IS NULL")
    suspend fun productIds(profile: String): List<String>
    @Query("SELECT id FROM sync_movimiento WHERE perfilId = :profile")
    suspend fun movementIds(profile: String): List<String>
    @Query("SELECT id FROM sync_valoracion WHERE perfilId = :profile")
    suspend fun valuationIds(profile: String): List<String>
    @Query("SELECT * FROM sync_movimiento WHERE (perfilId = :active OR perfilId = :local) AND deletedAt IS NULL ORDER BY fecha DESC")
    fun accountMovements(active: String?, local: String): Flow<List<SyncMovimientoEntity>>

    @Transaction suspend fun deleteProductPrices(ids: List<String>) {
        if (ids.isNotEmpty()) forceDeleteProductPrices(ids - productIds(LOCAL_PROFILE).toSet())
    }

    /** Al editar o vaciar la cartera local también se eliminan sus propios precios. */
    @Transaction suspend fun forceDeleteProductPrices(ids: List<String>) = ids.chunked(500).forEach { some ->
        deletePrecios(some)
        deleteCierres(some)
        some.forEach { deleteHistorico("p:$it") }
    }

    @Query("SELECT * FROM sync_ajustes WHERE perfilId = :profile")
    suspend fun goalsFor(profile: String): SyncAjustesEntity?

    @Query("SELECT * FROM sync_ajustes WHERE perfilId = :profile")
    fun observeAjustes(profile: String): Flow<SyncAjustesEntity?>
    @Upsert suspend fun upsertAjustes(value: SyncAjustesEntity)
    @Query("DELETE FROM sync_ajustes WHERE perfilId != :keep") suspend fun clearOtherGoals(keep: String)
    @Query("SELECT marca FROM sync_intento WHERE perfilId = :perfilId") suspend fun intento(perfilId: String): String?
    @Upsert suspend fun upsertIntento(value: SyncIntentoEntity)
    @Query("DELETE FROM sync_intento") suspend fun clearIntentos()
    @Query("DELETE FROM sync_intento WHERE perfilId = :profile") suspend fun deleteAttempt(profile: String)
    @Query("SELECT EXISTS(SELECT 1 FROM sync_cursor WHERE tabla = 'ajustes_cartera')")
    fun observeGoalsReceived(): Flow<Boolean>
    @Query("SELECT marca FROM sync_intento WHERE perfilId = :profile")
    fun observeAttempt(profile: String): Flow<String?>
    @Query("DELETE FROM sync_ajustes WHERE perfilId = :profile") suspend fun deleteAjustes(profile: String)
    @Query("DELETE FROM sync_ajustes") suspend fun clearAjustes()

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
    @Query("SELECT COUNT(*) FROM sync_producto WHERE perfilId != '" + LOCAL_PROFILE + "'") suspend fun productCount(): Int
    /** Primero las cuentas: los saldos y movimientos las referencian (clave foránea en Supabase). */
    @Query("SELECT * FROM sync_outbox ORDER BY CASE tabla WHEN 'cuentas_app' THEN 0 WHEN 'saldos_cuenta' THEN 1 WHEN 'productos' THEN 2 ELSE 3 END, id LIMIT 1")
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
    /** Apuntes, transferencias y órdenes de la cuenta, marcados o no, cuya fila no se ha enviado nunca. */
    @Query(
        "SELECT (SELECT COUNT(*) FROM txn WHERE accountId = :accountId AND NOT EXISTS " +
            "(SELECT 1 FROM sync_cursor WHERE tabla = '" + LedgerNames.MARK + LedgerNames.APUNTES + ":' || txn.id)) + " +
            "(SELECT COUNT(*) FROM transfer WHERE (fromAccountId = :accountId OR toAccountId = :accountId) AND NOT EXISTS " +
            "(SELECT 1 FROM sync_cursor WHERE tabla = '" + LedgerNames.MARK + LedgerNames.TRANSFERENCIAS + ":' || transfer.id)) + " +
            "(SELECT COUNT(*) FROM recurring_rule WHERE (accountId = :accountId OR destinationAccountId = :accountId) AND NOT EXISTS " +
            "(SELECT 1 FROM sync_cursor WHERE tabla = '" + LedgerNames.MARK + LedgerNames.ORDENES + ":' || recurring_rule.id))",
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
    @Transaction suspend fun replaceOutbox(table: String, rowId: String, json: String, at: Long) {
        deletePendingFor(table, rowId)
        upsertOutbox(SyncOutboxEntity(tabla = table, filaId = rowId, json = json, creadoAt = at))
    }
    @Query("SELECT id FROM sync_perfil") suspend fun perfilIds(): List<String>
    @Query("SELECT * FROM sync_outbox WHERE tabla = :table") suspend fun outboxFor(table: String): List<SyncOutboxEntity>
    @Query("UPDATE sync_outbox SET intentos = 0") suspend fun resetOutboxAttempts()
    /** UPDATE y no upsert: si la fila se sustituyó mientras se enviaba, no debe resucitar. */
    @Query("UPDATE sync_outbox SET intentos = intentos + 1, ultimoError = :error WHERE id = :id") suspend fun markOutboxFailed(id: Long, error: String?)
    /** Un envío es la fila entera, un borrado o un ajuste, y siempre sustituye al anterior: solo vale el último encolado de cada una. */
    @Query("DELETE FROM sync_outbox WHERE id NOT IN (SELECT MAX(id) FROM sync_outbox GROUP BY tabla, filaId)") suspend fun dropSupersededOutbox()
    @Query("DELETE FROM sync_account_fingerprint WHERE accountId = :id") suspend fun deleteFingerprint(id: String)
    @Query("DELETE FROM sync_perfil WHERE id IN (:ids)") suspend fun deletePerfiles(ids: List<String>)
    @Query("DELETE FROM sync_producto WHERE perfilId IN (:ids)") suspend fun deleteProductosOf(ids: List<String>)
    @Query("DELETE FROM sync_movimiento WHERE perfilId IN (:ids)") suspend fun deleteMovimientosOf(ids: List<String>)
    @Query("DELETE FROM sync_resumen WHERE perfilId IN (:ids)") suspend fun deleteResumenOf(ids: List<String>)
    @Query("DELETE FROM sync_producto WHERE perfilId != :keep")
    suspend fun clearOtherProducts(keep: String)

    @Query("DELETE FROM sync_movimiento WHERE perfilId != :keep")
    suspend fun clearOtherMovements(keep: String)

    @Query("DELETE FROM sync_valoracion WHERE perfilId != :keep")
    suspend fun clearOtherValuations(keep: String)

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
