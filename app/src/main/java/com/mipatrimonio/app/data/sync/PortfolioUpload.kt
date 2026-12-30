package com.mipatrimonio.app.data.sync

import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.db.SyncAjustesEntity
import com.mipatrimonio.app.data.db.SyncDao
import com.mipatrimonio.app.data.db.SyncMovimientoEntity
import com.mipatrimonio.app.data.db.SyncValoracionEntity
import com.mipatrimonio.app.domain.model.MoneyMath
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

data class LocalPortfolioOffer(val count: Int, val canUpload: Boolean, val partial: Boolean = false, val collisions: Int = 0)
class PortfolioReferenceException : IllegalStateException()
class PortfolioAccountsPendingException : IllegalStateException()

internal suspend fun SyncAuthClient.offer(ids: Set<String>): LocalPortfolioOffer? {
    if (ids.isEmpty()) return null
    var offset = 0
    do {
        val path = "/rest/v1/productos?select=id&order=id.asc&limit=1000&offset=$offset"
        val response = authorized(SyncHttpRequest("GET", path))
        if (response.status !in 200..299) throw remoteError(response)
        val rows = JSONArray(response.body)
        repeat(rows.length()) {
            if (rows.getJSONObject(it).getString("id") in ids) return LocalPortfolioOffer(ids.size, true, partial = true)
        }
        offset += rows.length()
    } while (rows.length() == 1000)
    return LocalPortfolioOffer(ids.size, offset == 0)
}

internal suspend fun SyncAuthClient.createPrincipal() {
    val id = UUID.nameUUIDFromBytes("mipatrimonio:principal:${userId()}".toByteArray()).toString()
    postRows("perfiles", listOf(id)) { JSONObject().put("id", it).put("nombre", "Principal").put("orden", 0) }
}

/** Con [merge] cada fila lleva su `editado_en`: la nube se queda con la edición más reciente. Sin él, con lo que ya tenga. */
private suspend fun <T> SyncAuthClient.postRows(
    table: String, rows: List<T>, merge: Boolean = false, encode: (T) -> JSONObject,
) {
    val resolution = if (merge) "merge-duplicates" else "ignore-duplicates"
    val key = CloudCipher.identifiers(table).joinToString(",")
    rows.asSequence().chunked(200).forEach { batch ->
        val response = authorized(SyncHttpRequest(
            "POST", "/rest/v1/$table?on_conflict=$key", body = CloudCipher.json(JSONArray(batch.map(encode))),
            headers = mapOf("Prefer" to "resolution=$resolution,return=minimal"),
        ))
        if (response.status !in 200..299) throw remoteError(response)
    }
}

/** Los valores ya anotados en la nube: solo admite uno por producto y día, aunque tenga otro id. */
private suspend fun SyncAuthClient.valuationDays(): Set<Pair<String, String>> = buildSet {
    var offset = 0
    do {
        val path = "/rest/v1/valoraciones?select=id,producto_id,fecha&deleted_at=is.null&order=id.asc&limit=1000&offset=$offset"
        val response = authorized(SyncHttpRequest("GET", path))
        if (response.status !in 200..299) throw remoteError(response)
        val rows = JSONArray(response.body)
        repeat(rows.length()) { val row = rows.getJSONObject(it); add(row.getString("producto_id") to row.getString("fecha")) }
        offset += rows.length()
    } while (rows.length() == 1000)
}

internal class PortfolioUpload(
    private val movements: List<SyncMovimientoEntity>,
    private val valuations: List<SyncValoracionEntity>,
) {
    private val linked = movements.mapNotNull { it.cuentaId }.toSet()

    suspend fun validate(db: AppDatabase, products: Set<String>) {
        val accounts = db.accountDao().getAllForBackup().filter { it.deletedAt == null }
            .mapTo(mutableSetOf()) { SyncRepository.accountIdToRemoteId(it.id) }
        val invalidMovement = movements.any {
            it.productoId !in products || (it.tipo == "traspaso" && it.destinoId == null) ||
                (it.destinoId != null && it.destinoId !in products)
        }
        if (invalidMovement || !accounts.containsAll(linked) || valuations.any { it.productoId !in products }) {
            throw PortfolioReferenceException()
        }
    }

    suspend fun send(db: AppDatabase, client: SyncAuthClient, profile: String, now: Instant) {
        val dao = db.syncDao()
        if (dao.outboxFor("cuentas_app").any { it.filaId in linked } ||
            dao.outboxFor("saldos_cuenta").any { JSONObject(it.json).optString("cuenta_id") in linked }
        ) throw PortfolioAccountsPendingException()

        val published = client.valuationDays()
        client.postRows("productos", dao.productosForBackup(LOCAL_PROFILE), merge = true) {
            JSONObject().put("id", it.id).put("perfil_id", profile).put("nombre", it.nombre)
                .put("corto", it.corto ?: JSONObject.NULL).put("tipo", it.tipo).put("fuente", it.fuente ?: JSONObject.NULL)
                .put("codigo", it.codigo ?: JSONObject.NULL).put("moneda", it.moneda)
                .put("identificador", it.identificador ?: JSONObject.NULL).put("extra", CloudCipher.parseJson(it.extra ?: "{}"))
                .put("editado_en", it.updatedAt)
        }
        // El mismo día desempata `created_at`: un microsegundo entre filas conserva el orden que tenían en el móvil.
        client.postRows("movimientos", movements.sortedWith(movementOrder).withIndex().toList(), merge = true) { (index, row) ->
            row.uploadRow(profile).put("created_at", now.plusNanos((index + 1) * 1000L).toString()).put("editado_en", row.updatedAt)
        }
        client.postRows("valoraciones", valuations.filter { (it.productoId to it.fecha) !in published }) {
            JSONObject().put("id", it.id).put("perfil_id", profile).put("producto_id", it.productoId)
                .put("fecha", it.fecha).put("valor", MoneyMath.toDecimal(it.valorMinor ?: 0L, "EUR"))
                .put("aportado", it.aportadoMinor.amount())
        }
        if (dao.goalsFor(profile) == null) {
            val preferences = dao.dataFor(LOCAL_PROFILE).apply {
                remove(MOVES)
                remove("objetivo")
                val rules = remove("periodicas") as? JSONArray
                if (rules != null) {
                    val rentals = JSONArray()
                    repeat(rules.length()) { index ->
                        val rule = rules.getJSONObject(index)
                        if (rule.optString("tipo") == "alquiler") rentals.put(rule)
                    }
                    if (rentals.length() > 0) put("periodicas", rentals)
                }
            }
            if (preferences.length() > 0) client.postRows("ajustes_cartera", listOf(preferences)) {
                JSONObject().put("perfil_id", profile).put("datos", it)
            }
        }
    }
}

/** La subida ya tiene el bloqueo de modo y la transacción que vacía la cartera local. */
internal suspend fun PortfolioEditor.Edit.queueUploadedSettings(dao: SyncDao, now: String) {
    val local = dao.dataFor(LOCAL_PROFILE)
    val rows = local.moveRows()
    check(profile != LOCAL_PROFILE)
    val target = local.remove("objetivo") as? JSONObject
    val rules = local.optJSONArray("periodicas")?.mergedPurchases(null)
    val data = dao.dataFor(profile, fallback = local)
    val uploadTarget = target != null && !GoalRules.hasOwnTarget(data)
    if (rows.isEmpty() && !uploadTarget && (rules == null || rules.length() == 0)) return
    if (uploadTarget) {
        val delta = JSONObject().put("objetivo", target)
        queue("ajustes_cartera", "$profile:objetivo", JSONObject().put("datos", delta).put("soloSiFalta", true))
        data.put("objetivo", target)
    }
    if (rules != null && rules.length() > 0) {
        repeat(rules.length()) { queuePurchase(rules.getJSONObject(it)) }
        data.put("periodicas", rules.mergedPurchases(data.optJSONArray("periodicas")))
    }
    if (rows.isNotEmpty()) {
        val changes = JSONObject()
        for (row in rows) {
            val id = row.getString("id")
            changes.put(id, row)
            queueMove(id, JSONObject().put(id, row))
        }
        data.put(MOVES, changes.mergedInto(data.moveRows()))
    }
    if (data.length() > 0) dao.upsertAjustes(SyncAjustesEntity(profile, CloudCipher.queueJson(data), now))
}

internal fun Long?.amount() = this?.let { MoneyMath.toDecimal(it, "EUR") } ?: JSONObject.NULL
private fun String.units() = toBigDecimal().setScale(10, RoundingMode.HALF_EVEN).stripTrailingZeros()

internal fun SyncMovimientoEntity.uploadRow(profile: String): JSONObject {
    val metadata = CloudCipher.parseJson(extra ?: "{}") as JSONObject
    val origin = when (origen) {
        "escritorio", "movil", "notificacion", "importacion" -> origen
        else -> { metadata.put("origen", origen); "importacion" }
    }
    return JSONObject().put("id", id).put("perfil_id", profile).put("producto_id", productoId)
        .put("fecha", LocalDate.ofEpochDay(fecha).toString()).put("tipo", tipo).put("unidades", unidades.units())
        .put("importe", importeMinor.amount()).put("comision", comisionMinor.amount()).put("retencion", retencionMinor.amount())
        .put("cuenta_id", cuentaId ?: JSONObject.NULL).put("nota", nota ?: JSONObject.NULL)
        .put("destino_id", destinoId ?: JSONObject.NULL).put("unidades_destino", unidadesDestino?.units() ?: JSONObject.NULL)
        .put("total", total?.toBoolean() ?: JSONObject.NULL).put("origen", origin).put("extra", metadata)
}
