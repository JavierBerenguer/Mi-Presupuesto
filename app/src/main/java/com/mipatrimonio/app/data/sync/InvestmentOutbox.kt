package com.mipatrimonio.app.data.sync

import androidx.room.withTransaction
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.db.SyncDao
import com.mipatrimonio.app.data.db.SyncOutboxEntity
import org.json.JSONArray
import org.json.JSONObject

private val productExtraFields = setOf(
    "clase", "entidad", "gestora", "vivo", "respaldo", "respaldoMoneda", "papel", "expoComo",
    "slot", "ter", "largoPlazo", "liquidez", "riesgo", "expoManual", "rendimientos",
)

private fun JSONObject.mergeProductExtra(remote: JSONObject): JSONObject {
    val local = getJSONObject("extra")
    val merged = remote.optJSONObject("extra") ?: JSONObject()
    if (nullableString("fuente") != remote.nullableString("fuente") ||
        nullableString("codigo") != remote.nullableString("codigo") ||
        local.nullableString("expoComo") != merged.nullableString("expoComo")
    ) merged.remove("exposicion")
    if (nullableString("moneda") != remote.nullableString("moneda")) merged.remove("__rumbo_ausentes")
    if (getString("tipo") == "private_equity") merged.remove("tipoDetalle")
    for (field in productExtraFields) merged.put(field, local.opt(field))
    return merged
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
        val purchase = row.tabla == "movimientos"
        if (purchase) {
            if (fields.optString("tipo") != "compra" || fields.has("extra") ||
                fields.optString("origen") !in setOf("movil", "notificacion") ||
                dao.movimiento(row.filaId)?.creadoAt == null
            ) return null
        } else if (fields.optJSONObject("extra") == null) return null

        val profile = fields.getString("perfil_id")
        val path = "/rest/v1/${row.tabla}"
        val filter = "id=eq.${encodePathSegment(row.filaId)}&perfil_id=eq.${encodePathSegment(profile)}"
        repeat(3) {
            val read = client.authorized(SyncHttpRequest("GET", "$path?select=*&$filter&limit=1"))
            if (read.status !in 200..299) return dao.failOutbox(row, read)
            val remote = (CloudCipher.parseJson(read.body) as JSONArray).optJSONObject(0) ?: return null
            val extra = if (purchase) {
                val metadata = remote.optJSONObject("extra") ?: return null
                if (ESTIMATED_UNITS.none(metadata::has) ||
                    fields.getString("unidades").toBigDecimal().compareTo(remote.getString("unidades").toBigDecimal()) == 0
                ) return null
                ESTIMATED_UNITS.forEach { metadata.remove(it) }
                metadata
            } else fields.mergeProductExtra(remote)
            val body = (CloudCipher.parseJson(row.json) as JSONObject).put("extra", extra)
            val version = encodePathSegment(remote.getString("updated_at"))
            val request = SyncHttpRequest("PATCH", "$path?$filter&updated_at=eq.$version",
                body = CloudCipher.json(body), headers = mapOf("Prefer" to "return=representation"))
            val response = client.authorizedRequest(request, row.id)
            if (response.status !in 200..299) return dao.failOutbox(row, response)
            val saved = (CloudCipher.parseJson(response.body) as JSONArray).optJSONObject(0) ?: return@repeat
            if (purchase) dao.movementSent(row.id, row.filaId, now())
            else db.withTransaction {
                dao.deleteOutbox(row.id)
                dao.markEdited(profile)
                if (dao.pendingCount(row.tabla, row.filaId) == 0) {
                    dao.producto(row.filaId)?.let { product ->
                        dao.upsertProducto(product.copy(extra = CloudCipher.json(saved.getJSONObject("extra")),
                            updatedAt = saved.getString("updated_at")))
                    }
                }
            }
            return OutboxResult.SENT
        }
        return OutboxResult.RETRY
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
            finishGoal(row, profile, saved, sent = true)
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
