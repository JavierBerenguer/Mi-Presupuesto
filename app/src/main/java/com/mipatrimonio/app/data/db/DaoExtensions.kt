package com.mipatrimonio.app.data.db

/**
 * Inserta la fila, o la reactiva con los valores nuevos si existe marcada como borrada: los ids deterministas
 * (repeticiones recurrentes, importaciones) no pueden quedar bloqueados por una marca. Una fila viva se respeta.
 * Devuelve `true` si se insertó o se reactivó. Debe llamarse dentro de una transacción (lee y luego escribe).
 */
suspend fun TransactionDao.insertOrRevive(entity: TransactionEntity): Boolean = when {
    insertIfAbsent(entity) != -1L -> true
    getByIdIncludingDeleted(entity.id)?.deletedAt != null -> { upsert(entity); true }
    else -> false
}

suspend fun TransferDao.insertOrRevive(entity: TransferEntity): Boolean = when {
    insertIfAbsent(entity) != -1L -> true
    getByIdIncludingDeleted(entity.id)?.deletedAt != null -> { upsert(entity); true }
    else -> false
}
