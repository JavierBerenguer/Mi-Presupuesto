package com.mipatrimonio.app.data.sync

import androidx.room.withTransaction
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.db.SyncDao
import com.mipatrimonio.app.data.db.SyncOutboxEntity
import org.json.JSONArray
import org.json.JSONObject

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

internal fun JSONObject.removeProductWeights(removal: JSONObject): Boolean {
    val id = removal.getString("id")
    var changed = false
    optJSONArray("comparador")?.let { rows ->
        for (index in rows.length() - 1 downTo 0) {
            val row = rows.optJSONObject(index) ?: continue
            val weights = row.optJSONObject("pesos") ?: continue
            if (weights.remove(id) == null) continue
            changed = true
            if (weights.length() == 0 && !row.optBoolean("real")) rows.remove(index)
        }
    }
    val allocation = optJSONObject("objetivoReparto") ?: return changed
    if (allocation.optJSONObject("cuenta")?.remove(id) != null) changed = true
    if (allocation.optString("por") == "producto") {
        val weights = allocation.optJSONObject("pesos") ?: return changed
        if (weights.remove(id) != null) changed = true
        if (removal.has("nombre") && weights.remove(removal.getString("nombre")) != null) changed = true
    }
    return changed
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

    suspend fun sendGoal(row: SyncOutboxEntity, client: SyncAuthClient): OutboxResult {
        val change = CloudCipher.parseJson(row.json) as JSONObject
        val profile = change.getString("perfil_id")
        val delta = change.getJSONObject("datos")
        val key = delta.keys().asSequence().single()
        val path = "/rest/v1/ajustes_cartera"
        val filter = "perfil_id=eq.${encodePathSegment(profile)}&deleted_at=is.null"
        var conflict: SyncHttpResponse? = null
        repeat(3) {
            val read = client.authorized(SyncHttpRequest("GET", "$path?select=*&$filter&limit=1"))
            if (read.status !in 200..299) return dao.failOutbox(row, read)
            val current = (CloudCipher.parseJson(read.body) as JSONArray).optJSONObject(0)
            if (current == null) conflict?.let { return dao.failOutbox(row, it) }
            val data = current?.optJSONObject("datos") ?: JSONObject()
            if (key == "quitarProducto") {
                if (!data.removeProductWeights(delta.getJSONObject(key))) {
                    finishGoal(row, profile, current)
                    return OutboxResult.SENT
                }
            } else if (delta.isNull(key)) data.remove(key)
            else if (key == MOVES) data.put(key, delta.getJSONObject(key).mergedInto(data.moveRows()))
            else if (key == "periodicas") data.put(key, delta.getJSONArray(key).mergedPurchases(data.optJSONArray(key)))
            else if (key == "objetivo" && change.optBoolean("soloSiFalta") && GoalRules.hasOwnTarget(data)) {
                db.withTransaction {
                    if (dao.outboxFor(row.tabla).none { it.id == row.id }) return@withTransaction
                    dao.deleteOutbox(row.id)
                    if (!hasPendingGoals(profile)) dao.receiveGoals(requireNotNull(current))
                }
                return OutboxResult.SENT
            } else data.put(key, delta.get(key))
            val body = JSONObject().put("datos", data)
            val request = if (current == null) {
                body.put("perfil_id", profile).put("titular", JSONObject.NULL).put("moneda", "EUR")
                SyncHttpRequest("POST", path, body = CloudCipher.json(body))
            } else {
                // El cliente usa el perfil como identificador autenticado al cifrar datos.
                if (client.isEncrypted()) body.put("perfil_id", profile)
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
            finishGoal(row, profile, saved)
            return OutboxResult.SENT
        }
        return OutboxResult.RETRY
    }

    private suspend fun finishGoal(row: SyncOutboxEntity, profile: String, saved: JSONObject?) = db.withTransaction {
        if (dao.outboxFor(row.tabla).none { it.id == row.id }) return@withTransaction
        dao.deleteOutbox(row.id)
        dao.markEdited(profile)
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
