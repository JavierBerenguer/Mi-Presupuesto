package com.mipatrimonio.app.data.sync

import androidx.room.withTransaction
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.db.BudgetCategoryEntity
import com.mipatrimonio.app.data.db.BudgetEntity
import com.mipatrimonio.app.data.db.CategoryEntity
import com.mipatrimonio.app.data.db.SyncCursorEntity
import com.mipatrimonio.app.data.db.TransactionEntity
import com.mipatrimonio.app.data.db.TransferEntity
import com.mipatrimonio.app.data.repository.SettingsRepository
import com.mipatrimonio.app.domain.model.BudgetPeriod
import com.mipatrimonio.app.domain.model.InvestmentKind
import com.mipatrimonio.app.domain.model.MoneyMath
import com.mipatrimonio.app.domain.model.TransactionSource
import com.mipatrimonio.app.domain.model.TransactionType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.math.BigDecimal
import java.net.URLEncoder
import java.time.DateTimeException
import java.time.LocalDate
import java.time.OffsetDateTime

/** Resultado de aplicar una fila remota. [HELD]: falta algo de lo que depende (p. ej. su categoría); se reintentará. */
internal enum class LedgerApply { APPLIED, IGNORED, HELD, SKIPPED }

/** Avance y problemas de las tablas del libro; `errors` suma filas rechazadas, ilegibles y pasos fallidos. */
data class LedgerProgress(
    val running: Boolean = false, val receiving: Boolean = false, val table: String? = null, val sent: Int = 0,
    val errors: Int = 0, val lastError: String? = null, val waiting: Int = 0,
)

class LedgerSyncException(message: String) : Exception(message)

/**
 * Sincronización de `categorias`, `presupuestos`, `presupuesto_categorias`, `apuntes` y `transferencias` (T-139).
 *
 * Envío: no hay hooks en cada escritura. Cada fila se compara con la marca de lo último enviado ([LedgerMarks]);
 * la diferencia es lo pendiente. Cubre cualquier camino que escriba y se reanuda sola tras un corte: la marca
 * solo se guarda tras el 2xx. Recepción: paginación por clave `(updated_at, id)`; gana el `editado_en` más reciente
 * ([LedgerConflict]), la misma regla que el disparador de Supabase.
 */
internal class LedgerSync(
    private val db: AppDatabase,
    private val settings: SettingsRepository,
    private val clock: () -> Long,
) {
    private val sync = db.syncDao()
    private val marks = LedgerMarks(sync)
    private val pushLock = Mutex()
    private val state = MutableStateFlow(LedgerProgress())
    val progress: StateFlow<LedgerProgress> = state
    private var unreadable = 0
    private var rejected = 0
    private var failures = 0
    private var lastProblem: String? = null

    private var waiting = 0

    /** Empieza una vuelta: olvida los problemas de la anterior, salvo las filas ilegibles, que son persistentes. */
    suspend fun beginRun() {
        val persisted = marks.allProblems()
        unreadable = persisted.size; rejected = 0; failures = 0; waiting = 0; lastProblem = persisted.lastOrNull()
        state.value = LedgerProgress(running = true, receiving = true, errors = unreadable, lastError = lastProblem)
    }

    fun endRun() { state.value = state.value.copy(running = false, receiving = false, table = null) }

    /** Un paso entero fallado (p. ej. tablas aún sin crear): se muestra y no impide el resto de la sincronización. */
    fun recordFailure(step: String, message: String) {
        failures++; lastProblem = "$step: $message"
        publishProblems()
    }

    private fun publishProblems() {
        state.value = state.value.copy(errors = unreadable + rejected + failures, lastError = lastProblem, waiting = waiting)
    }

    private suspend fun environment() = LedgerEnv(
        settings.settings.first().syncProfileId,
        db.accountDao().getAllForBackup().associate { it.id to it.currency },
    )

    // ───────────── Envío ─────────────

    /** Envía lo pendiente por lotes. Un corte de red o de sesión se propaga; los rechazos se cuentan en el progreso. */
    suspend fun push(client: SyncAuthClient, remoteError: (SyncHttpResponse) -> Exception) {
        pushLock.withLock {
            val env = environment()
            var sent = 0
            rejected = 0
            for (table in LedgerTable.entries) {
                state.value = state.value.copy(running = true, receiving = false, table = table.remote, sent = sent)
                val known = marks.load(table)
                val serverTimes = marks.loadServerTimes(table)
                val buffer = mutableListOf<Pair<LedgerRow, String>>()
                var consecutive = 0
                var accepted = false
                suspend fun flushRejected() { if (buffer.isNotEmpty()) { marks.saveRejected(table, buffer.toList()); buffer.clear() } }
                try {
                    forEachPage(table, env) { rows ->
                        val pending = rows.filter { row ->
                            val mark = known[row.key]
                            val rejection = marks.rejection(mark, row)
                            if (rejection != null) { rejected++; lastProblem = rejection }
                            mark != row.hash && rejection == null
                        }
                        pending.forEach { row -> row.exactEditedAt = serverTimes[row.key]?.takeIf { matchesLocalTime(it, row) } }
                        pending.chunked(BATCH).forEach { batch ->
                            postWithFallback(client, table, batch, remoteError).forEach { (row, error) ->
                                if (error == null) {
                                    marks.saveSent(table, listOf(row)); sent++; consecutive = 0; accepted = true
                                    // El servidor acepta filas de esta tabla: los rechazos eran de esas filas, no del servicio.
                                    flushRejected()
                                } else {
                                    consecutive++; buffer += row to error; rejected++; lastProblem = error
                                    if (consecutive >= MAX_CONSECUTIVE_ERRORS) throw TableAbort("Supabase rechaza las filas de ${table.remote}: $error")
                                }
                            }
                            state.value = state.value.copy(sent = sent); publishProblems()
                        }
                    }
                    // Si ninguna fila de la tabla entró, el rechazo es del servicio y no se marca nada (se reintentará).
                    if (accepted) flushRejected()
                } catch (abort: TableAbort) {
                    recordFailure(table.remote, abort.message.orEmpty()) // solo se corta esta tabla; siguen las demás
                }
            }
            state.value = state.value.copy(running = false, table = null, sent = sent)
            publishProblems()
        }
    }

    private class TableAbort(message: String) : Exception(message)

    /** La hora local (ms) coincide con la del servidor truncada a ms: la fila no cambió de hora desde que se recibió. */
    private fun matchesLocalTime(serverText: String, row: LedgerRow): Boolean = runCatching {
        OffsetDateTime.parse(serverText).toInstant().toEpochMilli() ==
            OffsetDateTime.parse(row.json.getString("editado_en")).toInstant().toEpochMilli()
    }.getOrDefault(false)

    /** Un lote; si el servidor lo rechaza (4xx) se reintenta fila a fila. `null` = aceptada, texto = motivo. */
    private suspend fun postWithFallback(
        client: SyncAuthClient, table: LedgerTable, batch: List<LedgerRow>, remoteError: (SyncHttpResponse) -> Exception,
    ): List<Pair<LedgerRow, String?>> {
        val response = client.authorized(
            SyncHttpRequest(
                "POST", "/rest/v1/${table.remote}?on_conflict=id", body = JSONArray(batch.map { it.wire() }).toString(),
                headers = mapOf("Prefer" to "resolution=merge-duplicates,return=minimal"),
            ),
        )
        return when {
            response.status in 200..299 -> batch.map { it to null }
            // Tabla sin crear o permisos: es del servicio, no de una fila. No se marca nada como rechazado.
            response.status == 404 || response.status == 403 ->
                throw LedgerSyncException("Supabase no admite ${table.remote} (${response.status}): ${response.body.take(200)}")
            response.status in 400..499 && batch.size > 1 -> batch.flatMap { postWithFallback(client, table, listOf(it), remoteError) }
            response.status in 400..499 ->
                listOf(batch.single() to "${table.remote} ${batch.single().json.getString("id")} (${response.status}): ${response.body.take(200)}")
            else -> throw remoteError(response)
        }
    }

    private suspend fun forEachPage(table: LedgerTable, env: LedgerEnv, block: suspend (List<LedgerRow>) -> Unit) {
        when (table) {
            LedgerTable.CATEGORIAS -> block(db.categoryDao().getAllIncludingDeleted().map { LedgerMapper.category(it, env) })
            LedgerTable.PRESUPUESTOS -> block(db.budgetDao().getAllIncludingDeleted().map { LedgerMapper.budget(it, env) })
            LedgerTable.REGLAS -> block(db.budgetDao().getAllRulesIncludingDeleted().map { LedgerMapper.rule(it, env) })
            LedgerTable.APUNTES -> pages({ sync.transactionsAfterIncludingDeleted(it, PAGE) }, { it.id }) { page ->
                block(page.map { LedgerMapper.transaction(it, env) })
            }
            LedgerTable.TRANSFERENCIAS -> pages({ sync.transfersAfterIncludingDeleted(it, PAGE) }, { it.id }) { page ->
                block(page.map { LedgerMapper.transfer(it, env) })
            }
        }
    }

    private suspend fun <T> pages(load: suspend (String) -> List<T>, id: (T) -> String, block: suspend (List<T>) -> Unit) {
        var after = ""
        while (true) {
            val page = load(after)
            if (page.isEmpty()) return
            block(page)
            after = id(page.last())
        }
    }

    // ───────────── Recepción ─────────────

    /**
     * Descarga una tabla por clave `(updated_at, id)`. Una fila en espera ([LedgerApply.HELD]) congela el cursor justo
     * antes de ella y se reintenta en la siguiente vuelta. Una fila ilegible se cuenta y se muestra, y el cursor la pasa.
     */
    suspend fun pull(table: LedgerTable, client: SyncAuthClient, remoteError: (SyncHttpResponse) -> Exception) {
        val ctx = LedgerPull(db, environment())
        state.value = state.value.copy(running = true, receiving = true, table = table.remote)
        val problems = marks.loadProblems(table).toMutableMap()
        val start = parseCursor(sync.cursor(table.remote)?.ultimoUpdatedAt)
        var last = start
        var safe = start
        var held = false
        do {
            val response = client.authorized(SyncHttpRequest("GET", pagePath(table, last)))
            if (response.status !in 200..299) throw remoteError(response)
            val rows = JSONArray(response.body)
            db.withTransaction {
                repeat(rows.length()) { index ->
                    val row = rows.getJSONObject(index)
                    val id = row.optString("id")
                    when (apply(table, row, ctx)) {
                        LedgerApply.HELD -> { held = true; waiting++ }
                        LedgerApply.SKIPPED -> if (problems[id] == null) {
                            val message = "${table.remote} $id: fila ilegible"
                            marks.saveProblem(table, id, message); problems[id] = message
                            unreadable++; lastProblem = message
                        }
                        else -> if (problems.remove(id) != null) { marks.clearProblem(table, id); unreadable-- }
                    }
                    publishProblems()
                    last = row.getString("updated_at") to row.getString("id")
                    if (!held) safe = last
                }
                if (safe != start) sync.upsertCursor(SyncCursorEntity(table.remote, "${safe.first}|${safe.second}"))
            }
        } while (rows.length() == PAGE_SIZE)
    }

    private fun parseCursor(value: String?): Pair<String, String> {
        val parts = value?.split('|', limit = 2)
        return if (parts != null && parts.size == 2) parts[0] to parts[1] else (value ?: EPOCH) to NIL_ID
    }

    private fun pagePath(table: LedgerTable, after: Pair<String, String>): String {
        val keyset = "(or(updated_at.gt.${after.first},and(updated_at.eq.${after.first},id.gt.${after.second})))"
        return "/rest/v1/${table.remote}?select=*&and=${URLEncoder.encode(keyset, "UTF-8")}&order=updated_at.asc,id.asc&limit=$PAGE_SIZE"
    }

    suspend fun apply(table: LedgerTable, row: JSONObject, ctx: LedgerPull): LedgerApply = try {
        when (table) {
            LedgerTable.CATEGORIAS -> applyCategory(row, ctx)
            LedgerTable.PRESUPUESTOS -> applyBudget(row, ctx)
            LedgerTable.REGLAS -> applyRule(row, ctx)
            LedgerTable.APUNTES -> applyTransaction(row, ctx)
            LedgerTable.TRANSFERENCIAS -> applyTransfer(row, ctx)
        }
    } catch (_: JSONException) { LedgerApply.SKIPPED }
    catch (_: IllegalArgumentException) { LedgerApply.SKIPPED }
    catch (_: ArithmeticException) { LedgerApply.SKIPPED }
    catch (_: DateTimeException) { LedgerApply.SKIPPED }

    private enum class Decision { IGNORE, DELETE, WRITE }

    /** La regla de conflictos para cualquier tabla: ¿gana la fila remota?, ¿y es un borrado? */
    private fun decide(row: JSONObject, localEditedAt: Long?, localDeleted: Boolean): Decision {
        if (localEditedAt != null && !LedgerConflict.remoteWins(editedAt(row), localEditedAt)) return Decision.IGNORE
        if (row.text("deleted_at") == null) return Decision.WRITE
        return if (localEditedAt == null || localDeleted) Decision.IGNORE else Decision.DELETE
    }

    private suspend fun applyTransaction(row: JSONObject, ctx: LedgerPull): LedgerApply {
        val local = ctx.transaction(row.getString("id"))
        val dao = db.transactionDao()
        when (decide(row, local?.let(LedgerMapper::editedAt), local?.deletedAt != null)) {
            Decision.IGNORE -> return LedgerApply.IGNORED
            Decision.DELETE -> {
                val remoteMs = editedAt(row)
                // `markDeleted` suelta a los hijos con MAX(su hora, la del borrado): un hijo editado después no baja de hora.
                dao.markDeleted(local!!.id, remoteMs)
                return confirm(LedgerTable.APUNTES, ctx, row) { LedgerMapper.transaction(dao.getByIdIncludingDeleted(local.id)!!, it) }
            }
            Decision.WRITE -> Unit
        }
        val account = ctx.account(row.getString("cuenta_id")) ?: return LedgerApply.HELD
        val category = row.text("categoria_id")?.let { ctx.category(it) ?: return LedgerApply.HELD }
        val currency = row.getString("moneda")
        enumValueOf<TransactionType>(row.getString("tipo"))
        enumValueOf<TransactionSource>(row.getString("origen"))
        val entity = TransactionEntity(
            id = local?.id ?: row.getString("id"), type = row.getString("tipo"),
            amountMinor = MoneyMath.toMinor(row.decimal("importe"), currency), currency = currency,
            epochDay = LocalDate.parse(row.getString("fecha")).toEpochDay(), accountId = account, categoryId = category,
            description = row.optString("descripcion", ""), merchant = row.optString("comercio", ""),
            notes = row.optString("notas", ""), source = row.getString("origen"),
            createdAt = local?.createdAt ?: createdAt(row), updatedAt = editedAt(row),
            groupParentId = row.text("grupo_padre_id")?.let { ctx.transactionId(it) ?: it }, deletedAt = null,
        )
        dao.upsert(entity)
        return confirm(LedgerTable.APUNTES, ctx, row) { LedgerMapper.transaction(entity, it) }
    }

    private suspend fun applyTransfer(row: JSONObject, ctx: LedgerPull): LedgerApply {
        val local = ctx.transfer(row.getString("id"))
        val dao = db.transferDao()
        when (decide(row, local?.let(LedgerMapper::editedAt), local?.deletedAt != null)) {
            Decision.IGNORE -> return LedgerApply.IGNORED
            Decision.DELETE -> {
                dao.markDeleted(local!!.id, editedAt(row))
                return confirm(LedgerTable.TRANSFERENCIAS, ctx, row) { LedgerMapper.transfer(dao.getByIdIncludingDeleted(local.id)!!, it) }
            }
            Decision.WRITE -> Unit
        }
        val from = ctx.account(row.getString("cuenta_origen_id")) ?: return LedgerApply.HELD
        val to = ctx.account(row.getString("cuenta_destino_id")) ?: return LedgerApply.HELD
        val category = row.text("categoria_id")?.let { ctx.category(it) ?: return LedgerApply.HELD }
        val entity = TransferEntity(
            id = local?.id ?: row.getString("id"), fromAccountId = from, toAccountId = to,
            fromAmountMinor = MoneyMath.toMinor(row.decimal("importe_origen"), ctx.env.currency(from)),
            toAmountMinor = MoneyMath.toMinor(row.decimal("importe_destino"), ctx.env.currency(to)),
            epochDay = LocalDate.parse(row.getString("fecha")).toEpochDay(), description = row.optString("descripcion", ""),
            createdAt = local?.createdAt ?: createdAt(row), updatedAt = editedAt(row), categoryId = category, deletedAt = null,
        )
        dao.upsert(entity)
        return confirm(LedgerTable.TRANSFERENCIAS, ctx, row) { LedgerMapper.transfer(entity, it) }
    }

    private suspend fun applyCategory(row: JSONObject, ctx: LedgerPull): LedgerApply {
        val local = ctx.categoryEntity(row.getString("id"))
        val dao = db.categoryDao()
        when (decide(row, local?.let(LedgerMapper::editedAt), local?.deletedAt != null)) {
            Decision.IGNORE -> return LedgerApply.IGNORED
            Decision.DELETE -> {
                dao.markDeleted(listOf(local!!.id), editedAt(row))
                return confirm(LedgerTable.CATEGORIAS, ctx, row) { LedgerMapper.category(sync.categoryIncludingDeleted(local.id)!!, it) }
            }
            Decision.WRITE -> Unit
        }
        val id = local?.id ?: row.getString("id")
        val kind = row.text("tipo_inversion")?.takeIf { runCatching { enumValueOf<InvestmentKind>(it) }.isSuccess }
            ?.takeIf { sync.otherCategoryWithKindIncludingDeleted(it, id) == null }
        val entity = CategoryEntity(
            id = id, name = row.getString("nombre"), kind = local?.kind ?: "GASTO",
            parentId = row.text("padre_id")?.let { ctx.category(it) ?: it }, colorArgb = row.getLong("color_argb"),
            archived = row.optBoolean("archivada", false), sortOrder = row.optInt("orden", 0),
            icon = row.text("icono"), investmentKind = kind, deletedAt = null, updatedAt = editedAt(row),
        )
        dao.upsert(entity)
        return confirm(LedgerTable.CATEGORIAS, ctx, row) { LedgerMapper.category(entity, it) }
    }

    private suspend fun applyBudget(row: JSONObject, ctx: LedgerPull): LedgerApply {
        val local = ctx.budgetEntity(row.getString("id"))
        val dao = db.budgetDao()
        when (decide(row, local?.let(LedgerMapper::editedAt), local?.deletedAt != null)) {
            Decision.IGNORE -> return LedgerApply.IGNORED
            Decision.DELETE -> {
                dao.markDeleted(local!!.id, editedAt(row))
                return confirm(LedgerTable.PRESUPUESTOS, ctx, row) { LedgerMapper.budget(sync.budgetIncludingDeleted(local.id)!!, it) }
            }
            Decision.WRITE -> Unit
        }
        val category = row.text("categoria_id")?.let { ctx.category(it) ?: return LedgerApply.HELD }
        enumValueOf<BudgetPeriod>(row.getString("periodo"))
        val currency = row.getString("moneda")
        val entity = BudgetEntity(
            id = local?.id ?: row.getString("id"), categoryId = category, period = row.getString("periodo"),
            limitMinor = MoneyMath.toMinor(row.decimal("limite"), currency), currency = currency,
            archived = row.optBoolean("archivado", false), createdAt = local?.createdAt ?: createdAt(row),
            name = row.optString("nombre", ""), startEpochDay = LocalDate.parse(row.getString("fecha_inicio")).toEpochDay(),
            endEpochDay = row.text("fecha_fin")?.let { LocalDate.parse(it).toEpochDay() },
            alertThresholdPct = row.optInt("umbral_alerta_porcentaje", 90), deletedAt = null, updatedAt = editedAt(row),
        )
        dao.upsert(entity)
        return confirm(LedgerTable.PRESUPUESTOS, ctx, row) { LedgerMapper.budget(entity, it) }
    }

    private suspend fun applyRule(row: JSONObject, ctx: LedgerPull): LedgerApply {
        val budgetId = ctx.budget(row.getString("presupuesto_id"))
        val categoryId = ctx.category(row.getString("categoria_id"))
        val deleted = row.text("deleted_at") != null
        if (budgetId == null || categoryId == null) return if (deleted) LedgerApply.IGNORED else LedgerApply.HELD
        val dao = db.budgetDao()
        val local = dao.getRulesForBudgetIncludingDeleted(budgetId).firstOrNull { it.categoryId == categoryId }
        when (decide(row, local?.let(LedgerMapper::editedAt), local?.deletedAt != null)) {
            Decision.IGNORE -> return LedgerApply.IGNORED
            Decision.DELETE -> dao.markRulesDeleted(budgetId, listOf(categoryId), editedAt(row))
            Decision.WRITE -> dao.upsertRules(
                listOf(BudgetCategoryEntity(budgetId, categoryId, row.optBoolean("incluye_subcategorias", false), null, editedAt(row))),
            )
        }
        return confirm(LedgerTable.REGLAS, ctx, row) { env ->
            LedgerMapper.rule(dao.getRulesForBudgetIncludingDeleted(budgetId).first { it.categoryId == categoryId }, env)
        }
    }

    /** Guarda la marca de lo recién aplicado: no es un cambio local y no debe reenviarse. */
    private suspend fun confirm(table: LedgerTable, ctx: LedgerPull, row: JSONObject, build: suspend (LedgerEnv) -> LedgerRow): LedgerApply {
        marks.saveReceived(table, build(ctx.env), row.getString("editado_en"))
        return LedgerApply.APPLIED
    }

    private fun editedAt(row: JSONObject): Long = OffsetDateTime.parse(row.getString("editado_en")).toInstant().toEpochMilli()
    private fun createdAt(row: JSONObject): Long =
        row.text("created_at")?.let { OffsetDateTime.parse(it).toInstant().toEpochMilli() } ?: clock()

    private companion object {
        const val BATCH = 200
        /** Filas locales por página al enviar. */
        const val PAGE = 500
        /** Filas remotas por página al recibir. */
        const val PAGE_SIZE = 1000
        const val MAX_CONSECUTIVE_ERRORS = 5
        const val EPOCH = "1970-01-01T00:00:00Z"
        const val NIL_ID = "00000000-0000-0000-0000-000000000000"
    }
}

private fun JSONObject.text(name: String): String? = if (!has(name) || isNull(name)) null else getString(name)
private fun JSONObject.decimal(name: String): BigDecimal = BigDecimal(get(name).toString())

/** Resolución de ids remotos a locales durante una descarga; las listas de ids se leen una sola vez. */
internal class LedgerPull(private val db: AppDatabase, val env: LedgerEnv) {
    private val sync = db.syncDao()
    private var accountIds: List<String>? = null
    private val translated = mutableMapOf<LedgerTable, Map<String, String>>()

    suspend fun account(remote: String): String? =
        SyncRepository.remoteIdToAccountId(remote, accountIds ?: db.accountDao().getAllForBackup().map { it.id }.also { accountIds = it })

    suspend fun transaction(remote: String): TransactionEntity? =
        transactionId(remote)?.let { db.transactionDao().getByIdIncludingDeleted(it) }
    suspend fun transactionId(remote: String): String? = resolve(LedgerTable.APUNTES, remote, sync::transactionIdsIncludingDeleted) {
        db.transactionDao().getByIdIncludingDeleted(it) != null
    }

    suspend fun transfer(remote: String): TransferEntity? =
        resolve(LedgerTable.TRANSFERENCIAS, remote, sync::transferIdsIncludingDeleted) { db.transferDao().getByIdIncludingDeleted(it) != null }
            ?.let { db.transferDao().getByIdIncludingDeleted(it) }

    suspend fun category(remote: String): String? = resolve(LedgerTable.CATEGORIAS, remote, sync::categoryIdsIncludingDeleted) {
        sync.categoryIncludingDeleted(it) != null
    }
    suspend fun categoryEntity(remote: String): CategoryEntity? = category(remote)?.let { sync.categoryIncludingDeleted(it) }

    suspend fun budget(remote: String): String? = resolve(LedgerTable.PRESUPUESTOS, remote, sync::budgetIdsIncludingDeleted) {
        sync.budgetIncludingDeleted(it) != null
    }
    suspend fun budgetEntity(remote: String): BudgetEntity? = budget(remote)?.let { sync.budgetIncludingDeleted(it) }

    /** El id remoto es el local si existe con ese mismo id; si no, el de un local traducido (no UUID o en mayúsculas). */
    private suspend fun resolve(table: LedgerTable, remote: String, ids: suspend () -> List<String>, exists: suspend (String) -> Boolean): String? {
        if (exists(remote)) return remote
        val map = translated.getOrPut(table) { ids().filter { env.id(table, it) != it }.associateBy { env.id(table, it) } }
        return map[remote]
    }
}
