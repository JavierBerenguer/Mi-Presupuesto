package com.mipatrimonio.app.data.sync

import androidx.room.withTransaction
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.db.SyncDao
import com.mipatrimonio.app.data.db.SyncOutboxEntity
import org.json.JSONArray
import org.json.JSONObject

/** Lo que se ha editado aquí de un producto. Solo está en la cola: nunca sale del móvil. */
internal const val PRODUCT_CHANGES = "cambios"

private val nestedChanges = setOf("extra", "rendimientos")

internal fun JSONObject.recordChanges(old: JSONObject, new: JSONObject) {
    val keys = old.keys().asSequence().toSet() + new.keys().asSequence()
    for (key in keys) {
        if (key in nestedChanges) {
            val nested = optJSONObject(key) ?: JSONObject()
            nested.recordChanges(old.optJSONObject(key) ?: JSONObject(), new.optJSONObject(key) ?: JSONObject())
            if (nested.length() > 0) put(key, nested)
        } else if (old.opt(key)?.let { CloudCipher.json(it) } != new.opt(key)?.let { CloudCipher.json(it) }) {
            put(key, new.opt(key) ?: JSONObject.NULL)
        }
    }
}

private fun JSONObject.applyChanges(changes: JSONObject) {
    changes.keys().forEach { key ->
        when {
            changes.isNull(key) -> remove(key)
            key in nestedChanges -> put(key, (optJSONObject(key) ?: JSONObject()).apply { applyChanges(changes.getJSONObject(key)) })
            else -> put(key, changes.get(key))
        }
    }
}

internal suspend fun SyncDao.failOutbox(row: SyncOutboxEntity, response: SyncHttpResponse): OutboxResult {
    markOutboxFailed(row.id, "El servidor rechazó los datos (${response.status}): " + response.body.take(300))
    return if (response.status in 400..499) OutboxResult.BLOCKED else OutboxResult.RETRY
}

/** Los envíos entre carteras viajan sueltos, `{id: fila}` o `{id: null}` si se borra: los demás de la lista no se tocan. */
internal fun JSONObject.mergedInto(list: List<JSONObject>): JSONArray {
    val merged = JSONArray()
    list.forEach { if (!has(it.getString("id"))) merged.put(it) }
    keys().forEach { id -> if (!isNull(id)) merged.put(getJSONObject(id)) }
    return merged
}

/** Los envíos de la cartera que no son una fila entera: borrados, ajustes y valores que chocan con los de la web. */
internal class InvestmentOutbox(
    private val db: AppDatabase, private val investments: PortfolioEditor, private val now: () -> String,
) {
    private val dao = db.syncDao()

    /** La petición que borra la fila, o null si el envío no es un borrado. */
    fun retirement(row: SyncOutboxEntity): SyncHttpRequest? {
        val fields = JSONObject(row.json)
        // Una compra o venta borrada viaja como fila entera, por eso lleva `tipo`.
        if (fields.isNull("deleted_at") || fields.has("tipo")) return null
        return retirement(row.tabla, row.filaId, fields.getString("deleted_at"))
    }

    private fun retirement(table: String, id: String, at: String, filter: String = "") = SyncHttpRequest(
        "PATCH", "/rest/v1/$table?id=eq.${encodePathSegment(id)}$filter", body = JSONObject().put("deleted_at", at).toString(),
    )

    suspend fun hasPendingEdit(table: String, row: JSONObject): Boolean = when (table) {
        "productos", "valoraciones" -> dao.pendingCount(table, row.getString("id")) > 0
        "ajustes_cartera" -> hasPendingGoals(row.getString("perfil_id"))
        else -> false
    }

    private suspend fun hasPendingGoals(profile: String) = dao.outboxFor("ajustes_cartera").any {
        JSONObject(it.json).getString("perfil_id") == profile
    }

    /** Devuelve null si basta con el envío normal de la fila. */
    suspend fun sendMerged(row: SyncOutboxEntity, client: SyncAuthClient): OutboxResult? {
        if (row.tabla != "productos" && row.tabla != "movimientos") return null
        val fields = CloudCipher.parseJson(row.json) as JSONObject
        if (!fields.isNull("deleted_at")) return null
        return if (row.tabla == "productos") sendProduct(row, client, fields)
        else sendCorrectedPurchase(row, client, fields)
    }

    private fun rowFilter(row: SyncOutboxEntity, profile: String) =
        "id=eq.${encodePathSegment(row.filaId)}&perfil_id=eq.${encodePathSegment(profile)}"

    private suspend fun sendProduct(row: SyncOutboxEntity, client: SyncAuthClient, fields: JSONObject): OutboxResult? {
        // Los envíos anteriores al registro de cambios conservan el envío normal de la fila completa.
        val changes = fields.remove(PRODUCT_CHANGES) as? JSONObject ?: return null
        val profile = fields.getString("perfil_id")
        val columns = fields.keys().asSequence().toSet() - setOf("id", "perfil_id", "extra")
        return sendWithVersion(row, client, rowFilter(row, profile), merge = { remote ->
            if (remote == null) fields else fields.apply {
                for (column in columns) if (!changes.has(column)) put(column, remote.opt(column) ?: JSONObject.NULL)
                val extra = remote.optJSONObject("extra") ?: JSONObject()
                changes.optJSONObject("extra")?.let(extra::applyChanges)
                put("extra", extra)
            }
        }) { saved ->
            db.withTransaction {
                dao.deleteOutbox(row.id)
                dao.markEdited(profile)
                if (saved != null && dao.pendingCount(row.tabla, row.filaId) == 0) {
                    dao.receiveProduct(saved.toProduct())
                }
            }
        }
    }

    private suspend fun sendCorrectedPurchase(
        row: SyncOutboxEntity, client: SyncAuthClient, fields: JSONObject,
    ): OutboxResult? {
        if (fields.optString("tipo") != "compra" || fields.has("extra") ||
            fields.optString("origen") !in setOf("movil", "notificacion") ||
            dao.movimiento(row.filaId)?.creadoAt == null
        ) return null
        return sendWithVersion(row, client, rowFilter(row, fields.getString("perfil_id")), merge = { remote ->
            val metadata = remote?.optJSONObject("extra") ?: return null
            if (fields.getString("unidades").toBigDecimal().compareTo(remote.getString("unidades").toBigDecimal()) == 0 ||
                !metadata.removeEstimatedUnits()
            ) return null
            fields.put("extra", metadata)
        }) { dao.movementSent(row.id, row.filaId, now()) }
    }

    suspend fun sendGoal(row: SyncOutboxEntity, client: SyncAuthClient): OutboxResult {
        val change = CloudCipher.parseJson(row.json) as JSONObject
        val profile = change.getString("perfil_id")
        val delta = change.getJSONObject("datos")
        val key = delta.keys().asSequence().single()
        val filter = "perfil_id=eq.${encodePathSegment(profile)}&deleted_at=is.null"
        return sendWithVersion(row, client, filter, merge = { current ->
            val data = current?.optJSONObject("datos") ?: JSONObject()
            val unneeded = when (key) {
                REMOVE_PRODUCT -> !data.removeProductWeights(delta.getString(key))
                "objetivo" -> change.optBoolean("soloSiFalta") && GoalRules.hasOwnTarget(data)
                else -> false
            }
            if (unneeded) {
                finishGoal(row, profile, current, sent = false)
                return OutboxResult.SENT
            }
            when {
                key == REMOVE_PRODUCT -> Unit // Ya se ha quitado al comprobar si hacía falta.
                delta.isNull(key) -> data.remove(key)
                key == MOVES -> data.put(key, delta.getJSONObject(key).mergedInto(data.moveRows()))
                key == "periodicas" -> data.put(key, delta.getJSONArray(key).mergedPurchases(data.optJSONArray(key)))
                else -> data.put(key, delta.get(key))
            }
            val body = JSONObject().put("datos", data)
            if (current == null) body.put("titular", JSONObject.NULL).put("moneda", "EUR")
            if (current == null || client.isEncrypted()) body.put("perfil_id", profile)
            body
        }) { saved -> finishGoal(row, profile, saved, sent = true) }
    }

    private suspend inline fun sendWithVersion(
        row: SyncOutboxEntity, client: SyncAuthClient, filter: String,
        merge: (JSONObject?) -> JSONObject, finish: (JSONObject?) -> Unit,
    ): OutboxResult {
        val path = "/rest/v1/${row.tabla}"
        var conflict: SyncHttpResponse? = null
        repeat(3) {
            val read = client.authorized(SyncHttpRequest("GET", "$path?select=*&$filter&limit=1"))
            if (read.status !in 200..299) return dao.failOutbox(row, read)
            val current = (CloudCipher.parseJson(read.body) as JSONArray).optJSONObject(0)
            if (current == null) conflict?.let { return dao.failOutbox(row, it) }
            val body = merge(current)
            val request = if (current == null) {
                SyncHttpRequest("POST", path, body = CloudCipher.json(body))
            } else {
                val version = encodePathSegment(current.getString("updated_at"))
                SyncHttpRequest("PATCH", "$path?$filter&updated_at=eq.$version", body = CloudCipher.json(body),
                    headers = mapOf("Prefer" to "return=representation"))
            }
            val result = client.authorizedRequest(request, row.id)
            if (current == null && result.status == 409) {
                conflict = result
                return@repeat
            }
            if (result.status !in 200..299) return dao.failOutbox(row, result)
            val saved = if (current == null) null else {
                (CloudCipher.parseJson(result.body) as JSONArray).optJSONObject(0) ?: return@repeat
            }
            finish(saved)
            return OutboxResult.SENT
        }
        return OutboxResult.RETRY
    }

    private suspend fun finishGoal(row: SyncOutboxEntity, profile: String, saved: JSONObject?, sent: Boolean) = db.withTransaction {
        if (dao.outboxFor(row.tabla).none { it.id == row.id }) return@withTransaction
        dao.deleteOutbox(row.id)
        if (sent) dao.markEdited(profile)
        if (saved != null && !hasPendingGoals(profile)) dao.receiveGoals(saved)
    }

    /**
     * Resuelve el choque con otro valor del mismo día: se adopta su id también en Room o, si está pendiente de moverse,
     * se retira. Null: el día ya está libre y hay que repetir el envío.
     */
    suspend fun resolveValuation(
        row: SyncOutboxEntity, client: SyncAuthClient, conflict: SyncHttpResponse,
    ): OutboxResult? {
        val fields = CloudCipher.parseJson(row.json) as JSONObject
        val value = fields.toValuation()
        val path = "/rest/v1/valoraciones?select=*&perfil_id=eq.${encodePathSegment(value.perfilId)}" +
            "&producto_id=eq.${encodePathSegment(value.productoId)}&fecha=eq.${value.fecha}&deleted_at=is.null"
        val response = client.authorized(SyncHttpRequest("GET", path))
        if (response.status !in 200..299) return dao.failOutbox(row, response)
        val remote = JSONArray(response.body).optJSONObject(0)?.getString("id")
        if (remote == null || remote == row.filaId) return dao.failOutbox(row, conflict)
        if (dao.pendingCount(row.tabla, remote) > 0) {
            // La fila que ocupa el día se moverá o se borrará con su propio envío; retirarla ya deja sitio a esta.
            // Con la fecha en el filtro, si otro envío ya la ha movido no se toca.
            val retired = client.authorizedRequest(retirement(row.tabla, remote, now(), "&fecha=eq.${value.fecha}"), row.id)
            return if (retired.status in 200..299) null else dao.failOutbox(row, retired)
        }
        return db.withTransaction {
            if (dao.outboxFor(row.tabla).none { it.id == row.id }) return@withTransaction OutboxResult.SENT
            if (dao.pendingCount(row.tabla, remote) > 0) return@withTransaction OutboxResult.RETRY
            if (dao.valuation(remote)?.perfilId == LOCAL_PROFILE) return@withTransaction dao.failOutbox(row, conflict)
            investments.adoptValuationId(value, remote, fields)
            OutboxResult.SENT
        }
    }
}
