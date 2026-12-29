package com.mipatrimonio.app.data.db

/** Dentro de la transacción, una fila viva con cualquiera de los dos ids impide otra inserción. */
suspend fun TransactionDao.insertOrRevive(entity: TransactionEntity, remoteId: String? = null): Boolean =
    insertOrRevive(
        entity.id, remoteId, this::getByIdIncludingDeleted, TransactionEntity::deletedAt,
        { insertIfAbsent(entity) }, { upsert(entity.copy(id = it)) },
    )

suspend fun TransferDao.insertOrRevive(entity: TransferEntity, remoteId: String): Boolean =
    insertOrRevive(
        entity.id, remoteId, this::getByIdIncludingDeleted, TransferEntity::deletedAt,
        { insertIfAbsent(entity) }, { upsert(entity.copy(id = it)) },
    )

private suspend fun <T : Any> insertOrRevive(
    localId: String,
    remoteId: String?,
    find: suspend (String) -> T?,
    deletedAt: (T) -> Long?,
    insert: suspend () -> Long,
    revive: suspend (String) -> Unit,
): Boolean {
    if (remoteId != null) {
        val remote = find(remoteId)
        if (remote != null) {
            val local = find(localId)
            if (deletedAt(remote) == null || local != null && deletedAt(local) == null) return false
            revive(remoteId)
            return true
        }
    }
    if (insert() != -1L) return true
    if (find(localId)?.let(deletedAt) == null) return false
    revive(localId)
    return true
}
