package com.mipatrimonio.app.data.sync

import com.mipatrimonio.app.data.db.SyncCursorEntity
import com.mipatrimonio.app.data.db.SyncDao

/** Nombres de las tablas del libro y prefijo de las marcas de envío: el único sitio donde se escriben. */
object LedgerNames {
    const val MARK = "env:"
    const val CATEGORIAS = "categorias"
    const val PRESUPUESTOS = "presupuestos"
    const val REGLAS = "presupuesto_categorias"
    const val APUNTES = "apuntes"
    const val TRANSFERENCIAS = "transferencias"
}

/** Tablas del libro en el orden de recepción: categorías y presupuestos antes de lo que las referencia. */
internal enum class LedgerTable(val remote: String, val filtersByProfile: Boolean) {
    CATEGORIAS(LedgerNames.CATEGORIAS, true),
    PRESUPUESTOS(LedgerNames.PRESUPUESTOS, true),
    REGLAS(LedgerNames.REGLAS, false),
    APUNTES(LedgerNames.APUNTES, true),
    TRANSFERENCIAS(LedgerNames.TRANSFERENCIAS, true);

    val markPrefix: String get() = "${LedgerNames.MARK}$remote:"

    companion object {
        fun byRemote(name: String): LedgerTable? = entries.firstOrNull { it.remote == name }
    }
}

/**
 * Dueño de las marcas de envío: qué huella tenía cada fila cuando Supabase la aceptó (o la rechazó).
 * Viven en `sync_cursor` con clave `env:<tabla>:<id local>`: no hizo falta migración de Room.
 * Cerrar sesión, restaurar una copia o perder el perfil borran todos los cursores y, con ellos, las marcas:
 * la siguiente subida es completa (idempotente). Deuda: una tabla propia (`sync_envio`) en una migración futura.
 */
internal class LedgerMarks(private val dao: SyncDao) {
    suspend fun load(table: LedgerTable): Map<String, String> =
        dao.cursorsWithPrefix(table.markPrefix).associate { it.tabla.substring(table.markPrefix.length) to it.ultimoUpdatedAt }

    suspend fun saveSent(table: LedgerTable, rows: List<LedgerRow>) =
        dao.upsertCursors(rows.map { SyncCursorEntity(table.markPrefix + it.key, it.hash) })

    /** Rechazada por el servidor: no se reintenta hasta que la fila cambie. Guarda el motivo para mostrarlo. */
    suspend fun saveRejected(table: LedgerTable, rejected: List<Pair<LedgerRow, String>>) =
        dao.upsertCursors(rejected.map { (row, message) -> SyncCursorEntity(table.markPrefix + row.key, "$REJECTED${row.hash}:$message") })

    /** Motivo del rechazo si la marca corresponde a este contenido de la fila. */
    fun rejection(mark: String?, row: LedgerRow): String? =
        mark?.takeIf { it.startsWith("$REJECTED${row.hash}:") }?.removePrefix("$REJECTED${row.hash}:")

    private companion object { const val REJECTED = "x:" }
}
