package com.mipatrimonio.app.data.sync

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder
import java.time.Instant
import java.time.OffsetDateTime

/**
 * Supabase falso para las tablas del libro: lecturas paginadas por `updated_at` y envíos con `on_conflict=id`
 * que reproducen el disparador `resolver_conflicto` de la migración de T-134 (editado_en más antiguo se descarta;
 * igual con contenido distinto se sustituye por la hora del servidor).
 */
internal class FakeSupabase(private val serverNow: Instant = Instant.parse("2026-12-22T12:00:00Z")) {
    val tables = mutableMapOf<String, MutableMap<String, JSONObject>>()
    /** (tabla, nº de filas) de cada POST recibido. */
    val posts = mutableListOf<Pair<String, Int>>()
    /** Si es un entero, el POST con ese número de orden (desde 1) corta la conexión una sola vez. */
    var cutAtPost: Int? = null
    /** Ids que el servidor rechaza con 400. */
    val rejectedIds = mutableSetOf<String>()
    private var tick = 0L

    fun rows(table: String): Map<String, JSONObject> = tables.getOrPut(table) { linkedMapOf() }

    /** Fila que el otro cliente (la web) deja en el servidor; `editado_en` es el que ella eligió. */
    fun seed(table: String, json: JSONObject) {
        val copy = JSONObject(json.toString())
        copy.put("updated_at", nextUpdatedAt())
        tables.getOrPut(table) { linkedMapOf() }[copy.getString("id")] = copy
    }

    fun client(): SyncAuthClient = SyncAuthClient(SyncTransport { handle(it) }, MemoryStore, now = { 0L })

    private fun nextUpdatedAt() = Instant.parse("2026-12-22T00:00:00Z").plusSeconds(++tick).toString()

    private fun handle(request: SyncHttpRequest): SyncHttpResponse {
        if (request.pathAndQuery.startsWith("/auth/v1/token")) {
            return SyncHttpResponse(200, """{"access_token":"a","refresh_token":"r","expires_in":3600}""")
        }
        val (path, query) = request.pathAndQuery.split('?', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
        val table = path.removePrefix("/rest/v1/")
        val params = query.split('&').filter { it.isNotEmpty() }.associate {
            it.substringBefore('=') to URLDecoder.decode(it.substringAfter('=', ""), "UTF-8")
        }
        return if (request.method == "GET") get(table, params) else post(table, request.body.orEmpty())
    }

    private fun get(table: String, params: Map<String, String>): SyncHttpResponse {
        val from = params.getValue("updated_at").removePrefix("gte.")
        val limit = params.getValue("limit").toInt()
        val offset = params.getValue("offset").toInt()
        val page = rows(table).values.filter { it.getString("updated_at") >= from }
            .sortedWith(compareBy({ it.getString("updated_at") }, { it.getString("id") })).drop(offset).take(limit)
        return SyncHttpResponse(200, JSONArray(page).toString())
    }

    private fun post(table: String, body: String): SyncHttpResponse {
        posts += table to JSONArray(body).length()
        if (cutAtPost == posts.size) { cutAtPost = null; posts.removeAt(posts.lastIndex); throw SyncConnectionException("corte") }
        val incoming = JSONArray(body)
        val objects = (0 until incoming.length()).map { incoming.getJSONObject(it) }
        if (objects.any { it.getString("id") in rejectedIds }) return SyncHttpResponse(400, """{"message":"fila rechazada"}""")
        objects.forEach { upsert(table, it) }
        return SyncHttpResponse(201, "")
    }

    private fun upsert(table: String, row: JSONObject) {
        val store = tables.getOrPut(table) { linkedMapOf() }
        val old = store[row.getString("id")]
        val merged = JSONObject(old?.toString() ?: "{}")
        row.keys().forEach { merged.put(it, row.get(it)) }
        var edited = OffsetDateTime.parse(row.getString("editado_en")).toInstant()
        if (edited.isAfter(serverNow.plusSeconds(300))) edited = serverNow
        if (old != null) {
            val previous = OffsetDateTime.parse(old.getString("editado_en")).toInstant()
            val identical = row.keys().asSequence().all { it == "updated_at" || it == "editado_en" || old.opt(it)?.toString() == row.get(it).toString() }
            if (identical && edited == previous) return
            if (edited == previous) edited = serverNow else if (edited.isBefore(previous)) return
        }
        merged.put("editado_en", edited.toString())
        merged.put("updated_at", nextUpdatedAt())
        store[row.getString("id")] = merged
    }

    private object MemoryStore : SessionStore {
        override suspend fun readRefreshToken(): String = "r"
        override suspend fun writeRefreshToken(token: String) = Unit
        override suspend fun clear() = Unit
    }
}
