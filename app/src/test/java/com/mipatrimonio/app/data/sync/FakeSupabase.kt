package com.mipatrimonio.app.data.sync

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder
import java.time.Instant
import java.time.OffsetDateTime
import java.util.Base64

/**
 * Supabase falso para las tablas del libro. Reproduce lo observable del real:
 * - una sola marca `updated_at` por petición (todas las filas de un lote empatan) y paginación por clave
 *   `and=(or(updated_at.gt.X,and(updated_at.eq.X,id.gt.Y)))` con `order`;
 * - el disparador `resolver_conflicto` (editado_en nulo o futuro → ahora; más antiguo → fila descartada; igual con
 *   contenido distinto → ahora) y `tocar_updated_at`, que sube `updated_at` aunque el reenvío sea idéntico;
 * - la clave natural única de `presupuesto_categorias` (409 si otro id repite presupuesto + categoría).
 */
internal class FakeSupabase(private val serverNow: Instant = Instant.parse("2026-12-22T12:00:00Z"), val userId: String = "user-1") {
    val tables = mutableMapOf<String, MutableMap<String, JSONObject>>()
    /** (tabla, nº de filas) de cada POST recibido. */
    val posts = mutableListOf<Pair<String, Int>>()
    /** Si es un entero, el POST con ese número de orden (desde 1) corta la conexión una sola vez. */
    var cutAtPost: Int? = null
    /** Ids que el servidor rechaza con 400. */
    val rejectedIds = mutableSetOf<String>()
    /** Tablas sin crear: los GET y/o los POST de las tablas del libro responden 404. */
    var getMissing = false
    var postMissing = false
    /** Si es true, los editado_en que guarda el servidor llevan microsegundos y `+00:00`, como PostgREST. */
    var postgresTimestamps = false
    /** Peticiones GET recibidas, tal cual. */
    val gets = mutableListOf<String>()
    /** Orden global de las peticiones a tablas (`GET tabla` / `POST tabla`). */
    val events = mutableListOf<String>()
    private val POSTGRES = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSSSSxxx")
    private val LEDGER = LedgerTable.entries.map { it.remote }.toSet()
    private var tick = 0L

    fun rows(table: String): Map<String, JSONObject> = tables.getOrPut(table) { linkedMapOf() }

    /** Fila que el otro cliente (la web) deja en el servidor; `editado_en` es el que ella eligió. */
    fun seed(table: String, json: JSONObject, sameTickAsPrevious: Boolean = false) {
        val copy = JSONObject(json.toString())
        copy.put("updated_at", if (sameTickAsPrevious) stamp(tick) else nextStamp())
        tables.getOrPut(table) { linkedMapOf() }[copy.getString("id")] = copy
    }

    fun client(): SyncAuthClient = SyncAuthClient(SyncTransport { handle(it) }, MemoryStore, now = { 0L })

    private fun stamp(n: Long) = Instant.parse("2026-12-22T00:00:00Z").plusSeconds(n).toString()
    private fun nextStamp() = stamp(++tick)

    private fun token(): String {
        val enc = Base64.getUrlEncoder().withoutPadding()
        return enc.encodeToString("""{"alg":"none"}""".toByteArray()) + "." +
            enc.encodeToString("""{"sub":"$userId"}""".toByteArray()) + ".x"
    }

    private fun handle(request: SyncHttpRequest): SyncHttpResponse {
        if (request.pathAndQuery.startsWith("/auth/v1/token")) {
            return SyncHttpResponse(200, """{"access_token":"${token()}","refresh_token":"r","expires_in":3600}""")
        }
        val (path, query) = request.pathAndQuery.split('?', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
        val table = path.removePrefix("/rest/v1/")
        val params = query.split('&').filter { it.isNotEmpty() }.associate {
            it.substringBefore('=') to URLDecoder.decode(it.substringAfter('=', ""), "UTF-8")
        }
        return if (request.method == "GET") get(table, params, request.pathAndQuery) else post(table, request.body.orEmpty())
    }

    private fun get(table: String, params: Map<String, String>, raw: String): SyncHttpResponse {
        events += "GET $table"
        if (getMissing && table in LEDGER) return SyncHttpResponse(404, """{"message":"relation does not exist"}""")
        params["id"]?.takeIf { it.startsWith("in.(") }?.let { list ->
            val ids = list.removePrefix("in.(").removeSuffix(")").split(',').toSet()
            return SyncResponseOf(rows(table).values.filter { it.getString("id") in ids })
        }
        if ("and" !in params) return SyncHttpResponse(200, "[]") // tablas que este falso no modela
        gets += raw
        val and = params.getValue("and")
        val key = Regex("""updated_at\.gt\.([^,]+),and\(updated_at\.eq\.[^,]+,id\.gt\.([^)]*)\)""").find(and)!!
        val (afterAt, afterId) = key.groupValues[1] to key.groupValues[2]
        val limit = params.getValue("limit").toInt()
        check(params.getValue("order") == "updated_at.asc,id.asc") { "orden inesperado" }
        val page = rows(table).values.filter {
            val at = it.getString("updated_at")
            at > afterAt || (at == afterAt && it.getString("id") > afterId)
        }.sortedWith(compareBy({ it.getString("updated_at") }, { it.getString("id") })).take(limit)
        return SyncHttpResponse(200, JSONArray(page).toString())
    }

    private fun SyncResponseOf(rows: List<JSONObject>) = SyncHttpResponse(200, JSONArray(rows).toString())

    private fun post(table: String, body: String): SyncHttpResponse {
        events += "POST $table"
        if (table !in LEDGER) return SyncHttpResponse(201, "") // el resto de tablas no se modela
        posts += table to JSONArray(body).length()
        if (postMissing) return SyncHttpResponse(404, """{"message":"relation does not exist"}""")
        if (cutAtPost == posts.size) { cutAtPost = null; posts.removeAt(posts.lastIndex); throw SyncConnectionException("corte") }
        val incoming = JSONArray(body)
        val objects = (0 until incoming.length()).map { incoming.getJSONObject(it) }
        if (objects.any { it.getString("id") in rejectedIds }) return SyncHttpResponse(400, """{"message":"fila rechazada"}""")
        if (table == "presupuesto_categorias" && objects.any { naturalKeyClash(it) }) {
            return SyncHttpResponse(409, """{"message":"duplicate key value violates unique constraint"}""")
        }
        val at = nextStamp()
        objects.forEach { upsert(table, it, at) }
        return SyncHttpResponse(201, "")
    }

    private fun naturalKeyClash(row: JSONObject) = rows("presupuesto_categorias").values.any {
        it.getString("id") != row.getString("id") && it.getString("presupuesto_id") == row.getString("presupuesto_id") &&
            it.getString("categoria_id") == row.getString("categoria_id")
    }

    private fun upsert(table: String, row: JSONObject, at: String) {
        val store = tables.getOrPut(table) { linkedMapOf() }
        val old = store[row.getString("id")]
        val merged = JSONObject(old?.toString() ?: "{}")
        row.keys().forEach { merged.put(it, row.get(it)) }
        var edited = if (!row.has("editado_en") || row.isNull("editado_en")) serverNow
        else OffsetDateTime.parse(row.getString("editado_en")).toInstant()
        if (edited.isAfter(serverNow.plusSeconds(300))) edited = serverNow
        if (old != null) {
            val previous = OffsetDateTime.parse(old.getString("editado_en")).toInstant()
            val identical = row.keys().asSequence().all { it == "updated_at" || it == "editado_en" || old.opt(it)?.toString() == row.get(it).toString() }
            if (edited == previous && !identical) edited = serverNow
            else if (edited.isBefore(previous)) return
        }
        merged.put("editado_en", if (postgresTimestamps) POSTGRES.format(edited.atOffset(java.time.ZoneOffset.UTC)) else edited.toString())
        merged.put("updated_at", at) // tocar_updated_at: también en un reenvío idéntico
        store[row.getString("id")] = merged
    }

    private object MemoryStore : SessionStore {
        override suspend fun readRefreshToken(): String = "r"
        override suspend fun writeRefreshToken(token: String) = Unit
        override suspend fun clear() = Unit
    }
}
