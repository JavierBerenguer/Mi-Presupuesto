package com.mipatrimonio.app.data.sync

import com.mipatrimonio.app.data.db.SyncCursorEntity
import com.mipatrimonio.app.data.db.SyncDao

/**
 * Dueño de las marcas del libro, guardadas en `sync_cursor` (no hizo falta migración de Room):
 * - envío: qué huella tenía cada fila cuando Supabase la aceptó, o la rechazó (`env:`);
 * - hora del servidor: texto exacto de `editado_en` recibido, con sus microsegundos (`srv:`);
 * - problemas: filas ilegibles recibidas (`prob:`), para que se vean tras reiniciar.
 * Cerrar sesión, restaurar una copia o perder el perfil borran todos los cursores y, con ellos, las marcas: la
 * siguiente subida es completa (idempotente). Deuda: una tabla propia (`sync_envio`) en una migración futura.
 */
internal class LedgerMarks(private val dao: SyncDao) {
    suspend fun load(table: LedgerTable): Map<String, String> = loadWith(table.markPrefix)
    suspend fun loadServerTimes(table: LedgerTable): Map<String, String> = loadWith(table.serverPrefix())
    suspend fun loadProblems(table: LedgerTable): Map<String, String> = loadWith(table.problemPrefix)

    private suspend fun loadWith(prefix: String) =
        dao.cursorsWithPrefix(prefix).associate { it.tabla.substring(prefix.length) to it.ultimoUpdatedAt }

    private fun LedgerTable.serverPrefix() = serverTimePrefix

    suspend fun saveSent(table: LedgerTable, rows: List<LedgerRow>) =
        dao.upsertCursors(rows.map { SyncCursorEntity(table.markPrefix + it.key, it.hash) })

    /** Lo recién recibido no es un cambio local: se guarda su huella y el `editado_en` exacto del servidor. */
    suspend fun saveReceived(table: LedgerTable, row: LedgerRow, serverEditedAt: String) =
        dao.upsertCursors(
            listOf(SyncCursorEntity(table.markPrefix + row.key, row.hash), SyncCursorEntity(table.serverTimePrefix + row.key, serverEditedAt)),
        )

    /** Rechazada por el servidor: no se reintenta hasta que la fila cambie. Guarda el motivo para mostrarlo. */
    suspend fun saveRejected(table: LedgerTable, rejected: List<Pair<LedgerRow, String>>) =
        dao.upsertCursors(rejected.map { (row, message) -> SyncCursorEntity(table.markPrefix + row.key, "$REJECTED${row.hash}:$message") })

    suspend fun saveProblem(table: LedgerTable, remoteId: String, message: String) =
        dao.upsertCursors(listOf(SyncCursorEntity(table.problemPrefix + remoteId, message)))

    suspend fun clearProblem(table: LedgerTable, remoteId: String) = dao.deleteCursor(table.problemPrefix + remoteId)

    /** Todos los problemas persistidos (de las cinco tablas), para contarlos al empezar una vuelta. */
    suspend fun allProblems(): List<String> = LedgerTable.entries.flatMap { loadProblems(it).values }

    /** Motivo del rechazo si la marca corresponde a este contenido de la fila. */
    fun rejection(mark: String?, row: LedgerRow): String? =
        mark?.takeIf { it.startsWith("$REJECTED${row.hash}:") }?.removePrefix("$REJECTED${row.hash}:")

    private companion object { const val REJECTED = "x:" }
}
