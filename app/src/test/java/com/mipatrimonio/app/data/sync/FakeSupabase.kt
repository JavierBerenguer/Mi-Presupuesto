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
 * - la clave natural única de `presupuesto_categorias` (409 si otro id repite presupuesto + categoría) y la de los
 *   valores vivos (409 si otro id repite producto + fecha).
 */
internal class FakeSupabase(private val serverNow: Instant = Instant.parse("2026-12-22T12:00:00Z"), val userId: String = "user-1") {
    val tables = mutableMapOf<String, MutableMap<String, JSONObject>>()
    var encryption: String? = null
    var authorized = true
    var device: JSONObject? = null
    var stateUnavailable = false
    var stateChecks = 0
    var disconnectAfterWrite = false
    var checkPortfolioKeys = false
    var deviceDigest: String? = null
    private var requestedId: String? = null
    var sessionExpired = false
    val writes = mutableListOf<SyncHttpRequest>()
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
        if (!copy.has("created_at")) copy.put("created_at", copy.getString("updated_at"))
        if (table in CloudCipher.columns && !copy.has("cifrado")) copy.put("cifrado", JSONObject.NULL)
        tables.getOrPut(table) { linkedMapOf() }[key(table, copy)] = copy
    }

    private fun key(table: String, row: JSONObject) = CloudCipher.identifiers(table).joinToString("/") { row.getString(it) }

    fun client(): SyncAuthClient = client(FakeVault())
    fun client(vault: DeviceVault, transport: SyncTransport = SyncTransport { handle(it) }): SyncAuthClient =
        SyncAuthClient(transport, MemoryStore, vault, now = { 0L })

    private fun stamp(n: Long) = Instant.parse("2026-12-22T00:00:00Z").plusSeconds(n).toString().replace("Z", "+00:00")
    private fun nextStamp() = stamp(++tick)
    fun advance(seconds: Long) { tick += seconds }

    private fun token(): String {
        val enc = Base64.getUrlEncoder().withoutPadding()
        return enc.encodeToString("""{"alg":"none"}""".toByteArray()) + "." +
            enc.encodeToString("""{"sub":"$userId"}""".toByteArray()) + ".x"
    }

    fun handle(request: SyncHttpRequest): SyncHttpResponse {
        if (request.pathAndQuery.startsWith("/auth/v1/token")) {
            if (sessionExpired) return SyncHttpResponse(401, "{}")
            return SyncHttpResponse(200, """{"access_token":"${token()}","refresh_token":"r","expires_in":3600}""")
        }
        val (path, query) = request.pathAndQuery.split('?', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
        val table = path.removePrefix("/rest/v1/")
        if (table == "rpc/dispositivo_pedir" && encryption != null && !authorized) {
            val payload = JSONObject(requireNotNull(request.body))
            deviceDigest = payload.getString("p_secreto_huella")
            requestedId = payload.getString("p_id")
            device = JSONObject().put("id", payload.getString("p_id")).put("estado", "pendiente")
                .put("caduca_en", Instant.EPOCH.plusSeconds(900).toString())
            return SyncHttpResponse(200, device.toString())
        }
        if (table == "rpc/dispositivo_reanudar" && encryption != null && !authorized) {
            val payload = JSONObject(requireNotNull(request.body))
            if (payload.getString("p_id") == requestedId && digestText(payload.getString("p_secreto")) == deviceDigest &&
                (device == null || device?.optString("estado") == "autorizado")) {
                device = JSONObject().put("id", payload.getString("p_id")).put("estado", "autorizado")
                authorized = true
                return SyncHttpResponse(204, "")
            }
        }
        if (table == "rpc/cifrado_estado") {
            stateChecks++
            if (stateUnavailable) throw SyncConnectionException("Sin conexión")
            return SyncHttpResponse(200, JSONObject().put("estado", encryption ?: JSONObject.NULL)
                .put("version", 1).put("autorizado", authorized || encryption == null)
                .put("papel", if (authorized && encryption != null) "movil" else JSONObject.NULL)
                .put("dispositivo", device ?: JSONObject.NULL).toString())
        }
        if (encryption != null && !authorized) {
            return SyncHttpResponse(403, """{"code":"PT403","message":"DISPOSITIVO_NO_AUTORIZADO"}""")
        }
        val params = query.split('&').filter { it.isNotEmpty() }.associate {
            it.substringBefore('=') to URLDecoder.decode(it.substringAfter('=', ""), "UTF-8")
        }
        if (request.method == "GET") return get(table, params, request.pathAndQuery)
        writes += request
        if (request.method == "PATCH") {
            events += "PATCH $table"
            val matches = matchingRows(table, params, strict = true)
            val patch = JSONObject(requireNotNull(request.body))
            if (table == "valoraciones" && matches.any { old ->
                    valuationClash(JSONObject(old.toString()).apply { patch.keys().forEach { put(it, patch.get(it)) } })
                }) return duplicateKey()
            val at = nextStamp()
            val changed = matches.map { old ->
                CloudCipher.identifiers(table).forEach { patch.put(it, old.get(it)) }
                upsert(table, patch, at)
                rows(table).getValue(key(table, old))
            }
            return if ("return=representation" in request.headers["Prefer"].orEmpty()) SyncResponseOf(changed)
            else SyncHttpResponse(204, "")
        }
        return post(table, request)
    }

    private fun matchingRows(table: String, params: Map<String, String>, strict: Boolean = false) = rows(table).values.filter { row ->
        params.all { (field, filter) -> when {
            filter == "is.null" -> row.isNull(field)
            filter.startsWith("eq.") -> row.optString(field) == filter.removePrefix("eq.")
            filter.startsWith("gte.") -> row.optString(field) >= filter.removePrefix("gte.")
            filter.startsWith("in.(") -> row.optString(field) in filter.removePrefix("in.(").removeSuffix(")").split(',')
            else -> { check(!strict) { "Filtro desconocido: $field=$filter" }; true }
        } }
    }

    private fun get(table: String, params: Map<String, String>, raw: String): SyncHttpResponse {
        events += "GET $table"
        if (getMissing && table in LEDGER) return SyncHttpResponse(404, """{"message":"relation does not exist"}""")
        params["id"]?.takeIf { it.startsWith("in.(") }?.let { list ->
            val ids = list.removePrefix("in.(").removeSuffix(")").split(',').toSet()
            return SyncResponseOf(rows(table).values.filter { it.getString("id") in ids })
        }
        if ("and" !in params) {
            val result = matchingRows(table, params)
            val order = params["order"].orEmpty()
            val sorted = result.sortedBy { it.optString(order.substringBefore('.')) }
            val page = (if (order.endsWith(".desc")) sorted.asReversed() else sorted)
                .drop(params["offset"]?.toInt() ?: 0).take(params["limit"]?.toInt() ?: 1000)
            val fields = params["select"]?.takeUnless { it == "*" }?.split(',') ?: return SyncResponseOf(page)
            return SyncResponseOf(page.map { row ->
                JSONObject().apply {
                    fields.forEach { field ->
                        val name = field.removeSuffix("::text")
                        if (row.has(name)) put(name, row.get(name))
                    }
                }
            })
        }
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

    private fun post(table: String, request: SyncHttpRequest): SyncHttpResponse {
        events += "POST $table"
        if (table !in LEDGER && table !in CloudCipher.columns) return SyncHttpResponse(201, "")
        val body = request.body.orEmpty()
        val incoming = if (body.trimStart().startsWith("{")) JSONArray().put(JSONObject(body)) else JSONArray(body)
        if (table in LEDGER) {
            posts += table to incoming.length()
            if (postMissing) return SyncHttpResponse(404, """{"message":"relation does not exist"}""")
            if (cutAtPost == posts.size) { cutAtPost = null; posts.removeAt(posts.lastIndex); throw SyncConnectionException("corte") }
        }
        val objects = (0 until incoming.length()).map { incoming.getJSONObject(it) }
        if (objects.map { it.keys().asSequence().toSet() }.distinct().size > 1) {
            return SyncHttpResponse(400, """{"message":"Todas las filas deben tener las mismas claves"}""")
        }
        if (checkPortfolioKeys) for (row in objects) {
            for ((field, parent) in mapOf("perfil_id" to "perfiles", "cuenta_id" to "cuentas_app",
                "producto_id" to "productos", "destino_id" to "productos")) {
                if (!row.isNull(field) && row.getString(field) !in rows(parent)) {
                    return SyncHttpResponse(409, """{"code":"23503","message":"$table.$field"}""")
                }
            }
        }
        val reserved = CloudCipher.columns[table].orEmpty()
        if (encryption == "activo" && objects.any { row -> reserved.any { !row.isNull(it) } }) {
            return SyncHttpResponse(409, """{"code":"PT409","message":"TEXTO_EN_CLARO"}""")
        }
        if (objects.any { key(table, it) in rejectedIds }) return SyncHttpResponse(400, """{"message":"fila rechazada"}""")
        if (table == "presupuesto_categorias" && objects.any { naturalKeyClash(it) }) {
            return SyncHttpResponse(409, """{"message":"duplicate key value violates unique constraint"}""")
        }
        if (table == "valoraciones" && objects.any(::valuationClash)) return duplicateKey()
        val at = nextStamp()
        val ignore = "resolution=ignore-duplicates" in request.headers["Prefer"].orEmpty()
        objects.forEach { if (!ignore || key(table, it) !in rows(table)) upsert(table, it, at) }
        if (disconnectAfterWrite) {
            disconnectAfterWrite = false
            throw SyncConnectionException("Respuesta perdida")
        }
        if ("return=representation" in request.headers["Prefer"].orEmpty()) {
            return SyncResponseOf(objects.mapNotNull { rows(table)[key(table, it)]?.takeIf { saved -> saved.optString("updated_at") == at } })
        }
        return SyncHttpResponse(201, "")
    }

    private fun duplicateKey() =
        SyncHttpResponse(409, """{"message":"duplicate key value violates unique constraint"}""")

    private fun valuationClash(row: JSONObject) = row.isNull("deleted_at") && rows("valoraciones").values.any {
        it.getString("id") != row.getString("id") && it.isNull("deleted_at") &&
            it.getString("producto_id") == row.getString("producto_id") && it.getString("fecha") == row.getString("fecha")
    }

    private fun naturalKeyClash(row: JSONObject) = rows("presupuesto_categorias").values.any {
        it.getString("id") != row.getString("id") && it.getString("presupuesto_id") == row.getString("presupuesto_id") &&
            it.getString("categoria_id") == row.getString("categoria_id")
    }

    private fun upsert(table: String, row: JSONObject, at: String) {
        val store = tables.getOrPut(table) { linkedMapOf() }
        val id = key(table, row)
        val old = store[id]
        val merged = JSONObject(old?.toString() ?: "{}")
        row.keys().forEach { merged.put(it, row.get(it)) }
        if (table in CloudCipher.columns) {
            val clear = row.has("cifrado") && row.isNull("cifrado") && encryption == "cifrando"
            val fields = if (clear) JSONObject() else JSONObject(old?.optJSONObject("cifrado")?.toString() ?: "{}")
            val incoming = row.optJSONObject("cifrado")
            for (name in CloudCipher.columns.getValue(table)) {
                if (incoming != null && incoming.has(name)) {
                    fields.put(name, incoming.get(name))
                    merged.put(name, JSONObject.NULL)
                } else if (!row.isNull(name)) fields.remove(name)
            }
            merged.put("cifrado", fields.takeIf { it.length() > 0 } ?: JSONObject.NULL)
        }
        var edited = if (!row.has("editado_en") || row.isNull("editado_en")) serverNow
        else OffsetDateTime.parse(row.getString("editado_en")).toInstant()
        if (edited.isAfter(serverNow.plusSeconds(300))) edited = serverNow
        if (old != null && !old.isNull("editado_en")) {
            val previous = OffsetDateTime.parse(old.getString("editado_en")).toInstant()
            val identical = row.keys().asSequence().all { it == "updated_at" || it == "editado_en" || old.opt(it)?.toString() == merged.get(it).toString() }
            if (edited == previous && !identical) edited = serverNow
            else if (edited.isBefore(previous)) return
        }
        merged.put("editado_en", if (postgresTimestamps) POSTGRES.format(edited.atOffset(java.time.ZoneOffset.UTC)) else edited.toString())
        if (!merged.has("created_at")) merged.put("created_at", at)
        merged.put("updated_at", at) // tocar_updated_at: también en un reenvío idéntico
        store[id] = merged
    }

    private object MemoryStore : SessionStore {
        override suspend fun readRefreshToken(): String = "r"
        override suspend fun writeRefreshToken(token: String) = Unit
        override suspend fun clear() = Unit
    }
}

internal class FakeVault : DeviceVault {
    override val record: TextStore = MemoryTextStore()
    override val retry: TextStore = MemoryTextStore()
    private val owners = mutableSetOf<String>()
    override fun mark(owner: String) { owners.add(owner) }
    override fun unmark(owner: String) { owners.remove(owner) }
    override fun seen(owner: String) = owner in owners
    override fun generate() = ByteArray(32) { it.toByte() }
    override fun unwrap(envelope: String) = envelope
    override fun clear() {
        record.clear()
        retry.clear()
    }
}
