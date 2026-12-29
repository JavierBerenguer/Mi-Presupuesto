package com.mipatrimonio.app.data.sync

import com.mipatrimonio.app.data.db.SyncCursorEntity
import com.mipatrimonio.app.data.db.SyncDao

/**
 * Dueño de las marcas del libro, guardadas en `sync_cursor` (no hizo falta migración de Room):
 * - envío: qué huella tenía cada fila cuando Supabase la aceptó, o la rechazó (`env:`);
 * - filas en espera: recibidas pero sin lo que necesitan (`wait:`), que se vuelven a pedir por id en cada recepción;
 * - problemas: filas ilegibles recibidas (`prob:`), para que se vean tras reiniciar.
 * Cerrar sesión, restaurar una copia o perder el perfil borran todos los cursores y, con ellos, las marcas: la
 * siguiente subida es completa (idempotente). Deuda: una tabla propia (`sync_envio`) en una migración futura.
 */
internal class LedgerMarks(private val dao: SyncDao) {
    suspend fun load(table: LedgerTable): Map<String, String> = loadWith(table.markPrefix)
    suspend fun loadWaiting(table: LedgerTable): Map<String, String> = loadWith(table.waitPrefix)
    suspend fun loadProblems(table: LedgerTable): Map<String, String> = loadWith(table.problemPrefix)

    private suspend fun loadWith(prefix: String) =
        dao.cursorsWithPrefix(prefix).associate { it.tabla.substring(prefix.length) to it.ultimoUpdatedAt }

    suspend fun saveSent(table: LedgerTable, rows: List<LedgerRow>) =
        dao.upsertCursors(rows.map { SyncCursorEntity(table.markPrefix + it.key, it.hash) })

    /** Rechazada por el servidor: no se reintenta hasta que la fila cambie. Guarda el motivo para mostrarlo. */
    suspend fun saveRejected(table: LedgerTable, rejected: List<Pair<LedgerRow, String>>) =
        dao.upsertCursors(rejected.map { (row, message) -> SyncCursorEntity(table.markPrefix + row.key, "$REJECTED${row.hash}:$message") })

    suspend fun saveProblem(table: LedgerTable, remoteId: String, message: String) =
        dao.upsertCursors(listOf(SyncCursorEntity(table.problemPrefix + remoteId, message)))

    suspend fun clearProblem(table: LedgerTable, remoteId: String) = dao.deleteCursor(table.problemPrefix + remoteId)

    suspend fun saveWaiting(table: LedgerTable, remoteId: String) =
        dao.upsertCursors(listOf(SyncCursorEntity(table.waitPrefix + remoteId, "espera")))

    suspend fun clearWaiting(table: LedgerTable, remoteId: String) = dao.deleteCursor(table.waitPrefix + remoteId)

    /** Filas en espera de las tablas del libro. */
    suspend fun countWaiting(): Int = LedgerTable.entries.sumOf { loadWaiting(it).size }

    /** Todos los problemas persistidos (de las tablas del libro), para contarlos al empezar una vuelta. */
    suspend fun allProblems(): List<String> = LedgerTable.entries.flatMap { loadProblems(it).values }

    /** Motivo del rechazo si la marca corresponde a este contenido de la fila. */
    fun rejection(mark: String?, row: LedgerRow): String? =
        mark?.takeIf { it.startsWith("$REJECTED${row.hash}:") }?.removePrefix("$REJECTED${row.hash}:")

    private companion object { const val REJECTED = "x:" }
}
