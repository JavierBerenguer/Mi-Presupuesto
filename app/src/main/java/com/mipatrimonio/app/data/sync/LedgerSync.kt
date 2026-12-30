package com.mipatrimonio.app.data.sync

import androidx.room.withTransaction
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.db.BudgetCategoryEntity
import com.mipatrimonio.app.data.db.BudgetEntity
import com.mipatrimonio.app.data.db.CategoryEntity
import com.mipatrimonio.app.data.db.RecurringRuleEntity
import com.mipatrimonio.app.data.db.SyncCursorEntity
import com.mipatrimonio.app.data.db.TransactionEntity
import com.mipatrimonio.app.data.db.TransferEntity
import com.mipatrimonio.app.data.repository.RecurringRepository
import com.mipatrimonio.app.data.repository.SettingsRepository
import com.mipatrimonio.app.data.repository.lastGeneratedDay
import com.mipatrimonio.app.data.repository.retireGenerated
import com.mipatrimonio.app.data.repository.retireGeneratedAndPrepareRule
import com.mipatrimonio.app.domain.model.BudgetPeriod
import com.mipatrimonio.app.domain.model.InvestmentKind
import com.mipatrimonio.app.domain.model.MoneyMath
import com.mipatrimonio.app.domain.model.RecurringKind
import com.mipatrimonio.app.domain.model.RecurringPeriodUnit
import com.mipatrimonio.app.domain.model.ReminderOption
import com.mipatrimonio.app.domain.model.TransactionSource
import com.mipatrimonio.app.domain.model.TransactionType
import com.mipatrimonio.app.domain.model.isInvestment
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
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId

/** Resultado de aplicar una fila remota. [HELD]: falta algo de lo que depende (p. ej. su categoría); queda en espera. */
internal enum class LedgerApply { APPLIED, IGNORED, HELD, SKIPPED }

/** Fase de la vuelta: en reposo, recibiendo o enviando. */
enum class LedgerPhase { IDLE, RECEIVING, SENDING }

/** Avance y problemas de las tablas del libro; `errors` suma filas rechazadas, ilegibles y pasos fallidos. */
data class LedgerProgress(
    val phase: LedgerPhase = LedgerPhase.IDLE, val table: String? = null, val sent: Int = 0,
    val errors: Int = 0, val lastError: String? = null, val waiting: Int = 0,
)

class LedgerSyncException(message: String) : Exception(message)

/**
 * Sincronización de `categorias`, `presupuestos`, `presupuesto_categorias`, `apuntes`, `transferencias` y `ordenes_permanentes`.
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
        unreadable = persisted.size; rejected = 0; failures = 0; waiting = marks.countWaiting(); lastProblem = persisted.lastOrNull()
        state.value = LedgerProgress(LedgerPhase.RECEIVING, errors = unreadable, lastError = lastProblem, waiting = waiting)
    }

    fun endRun() { state.value = state.value.copy(phase = LedgerPhase.IDLE, table = null) }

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
                state.value = state.value.copy(phase = LedgerPhase.SENDING, table = table.remote, sent = sent)
                val known = marks.load(table)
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
                        pending.chunked(BATCH).forEach { batch ->
                            val results = postWithFallback(client, table, batch, remoteError)
                            // Lo aceptado se guarda antes de mirar los rechazos: un corte por rechazos no lo reenvía.
                            val ok = results.filter { it.second == null }.map { it.first }
                            if (ok.isNotEmpty()) { marks.saveSent(table, ok); sent += ok.size; accepted = true }
                            results.forEach { (row, error) ->
                                if (error == null) {
                                    consecutive = 0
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
                } catch (_: OrdersUnavailable) {
                    // Sin la migración remota, las órdenes pendientes conservan sus marcas.
                    continue
                } catch (abort: TableAbort) {
                    if (accepted) flushRejected()
                    recordFailure(table.remote, abort.message.orEmpty()) // solo se corta esta tabla; siguen las demás
                }
            }
            state.value = state.value.copy(table = null, sent = sent)
            publishProblems()
        }
    }

    private class OrdersUnavailable : Exception()

    private suspend fun SyncAuthClient.requestTable(table: LedgerTable, request: SyncHttpRequest): SyncHttpResponse {
        val response = authorized(request)
        if (table == LedgerTable.ORDENES && response.status == 404) throw OrdersUnavailable()
        return response
    }

    private class TableAbort(message: String) : Exception(message)

    /** Un lote; si el servidor lo rechaza (4xx) se reintenta fila a fila. `null` = aceptada, texto = motivo. */
    private suspend fun postWithFallback(
        client: SyncAuthClient, table: LedgerTable, batch: List<LedgerRow>, remoteError: (SyncHttpResponse) -> Exception,
    ): List<Pair<LedgerRow, String?>> {
        val response = client.requestTable(
            table,
            SyncHttpRequest(
                "POST", "/rest/v1/${table.remote}?on_conflict=id", body = JSONArray(batch.map { it.json }).let {
                    if (client.isEncrypted()) CloudCipher.json(it) else it.toString()
                },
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
            LedgerTable.ORDENES -> block(db.recurringRuleDao().getAllForBackup().map { LedgerMapper.order(it, env) })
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
     * Descarga una tabla por clave `(updated_at, id)`. Una fila en espera ([LedgerApply.HELD]) no frena el cursor: queda
     * como marca `wait:` y al principio de cada recepción se vuelve a pedir por id. Una fila ilegible se cuenta y se
     * muestra, y el cursor la pasa.
     */
    suspend fun pull(table: LedgerTable, client: SyncAuthClient, remoteError: (SyncHttpResponse) -> Exception) {
        val ctx = LedgerPull(db, environment())
        state.value = state.value.copy(phase = LedgerPhase.RECEIVING, table = table.remote)
        val problems = marks.loadProblems(table).toMutableMap()
        val waitingIds = marks.loadWaiting(table).keys.toMutableSet()
        try {
            retryWaiting(table, ctx, client, remoteError, problems, waitingIds)
            val start = parseCursor(sync.cursor(table.remote)?.ultimoUpdatedAt)
            val encrypted = client.isEncrypted()
            var last = start
            do {
                val response = client.requestTable(table, SyncHttpRequest("GET", pagePath(table, last)))
                if (response.status !in 200..299) throw remoteError(response)
                val rows = CloudCipher.parseJson(response.body) as JSONArray
                db.withTransaction {
                    repeat(rows.length()) { index ->
                        val row = rows.getJSONObject(index)
                        receiveRow(table, row, ctx, problems, waitingIds)
                        last = row.getString("updated_at") to row.getString("id")
                    }
                    if (!encrypted && last != start) sync.upsertCursor(SyncCursorEntity(table.remote, "${last.first}|${last.second}"))
                }
            } while (rows.length() == PAGE_SIZE)
            if (encrypted && last != start) sync.upsertCursor(SyncCursorEntity(table.remote, "${last.first}|${last.second}"))
        } catch (_: OrdersUnavailable) {
            return
        } finally {
            waiting = marks.countWaiting(); publishProblems()
        }
    }

    /** Vuelve a pedir por id las filas en espera: si ya se pueden aplicar se aplican; si el servidor ya no las tiene, se olvidan. */
    private suspend fun retryWaiting(
        table: LedgerTable, ctx: LedgerPull, client: SyncAuthClient, remoteError: (SyncHttpResponse) -> Exception,
        problems: MutableMap<String, String>, waitingIds: MutableSet<String>,
    ) {
        for (chunk in waitingIds.toList().chunked(WAIT_CHUNK)) {
            val response = client.requestTable(table, SyncHttpRequest("GET", "/rest/v1/${table.remote}?select=*&id=in.(${chunk.joinToString(",")})"))
            if (response.status !in 200..299) throw remoteError(response)
            val rows = CloudCipher.parseJson(response.body) as JSONArray
            db.withTransaction {
                val found = mutableSetOf<String>()
                repeat(rows.length()) { index ->
                    val row = rows.getJSONObject(index)
                    found += row.optString("id")
                    receiveRow(table, row, ctx, problems, waitingIds)
                }
                chunk.filter { it !in found }.forEach { if (waitingIds.remove(it)) marks.clearWaiting(table, it) }
            }
        }
    }

    private suspend fun receiveRow(
        table: LedgerTable, row: JSONObject, ctx: LedgerPull, problems: MutableMap<String, String>, waitingIds: MutableSet<String>,
    ) {
        val id = row.optString("id")
        suspend fun stopWaiting() { if (waitingIds.remove(id)) marks.clearWaiting(table, id) }
        when (apply(table, row, ctx)) {
            LedgerApply.HELD -> if (waitingIds.add(id)) marks.saveWaiting(table, id)
            LedgerApply.SKIPPED -> {
                stopWaiting()
                if (problems[id] == null) {
                    val message = "${table.remote} $id: fila ilegible"
                    marks.saveProblem(table, id, message); problems[id] = message
                    unreadable++; lastProblem = message
                }
            }
            else -> { stopWaiting(); if (problems.remove(id) != null) { marks.clearProblem(table, id); unreadable-- } }
        }
        publishProblems()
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
            LedgerTable.ORDENES -> applyOrder(row, ctx)
        }
    } catch (_: JSONException) { LedgerApply.SKIPPED }
    catch (_: IllegalArgumentException) { LedgerApply.SKIPPED }
    catch (_: ArithmeticException) { LedgerApply.SKIPPED }
    catch (_: DateTimeException) { LedgerApply.SKIPPED }

    private enum class Decision { IGNORE, DELETE, WRITE }

    /** La regla de conflictos para cualquier tabla: ¿gana la fila remota?, ¿y es un borrado? */
    private fun decide(row: JSONObject, localEditedAt: Long?, localDeleted: Boolean, keepUnknownDeleted: Boolean = false): Decision {
        if (localEditedAt != null && !LedgerConflict.remoteWins(editedAt(row), localEditedAt)) return Decision.IGNORE
        if (row.text("deleted_at") == null) return Decision.WRITE
        if (localEditedAt == null) return if (keepUnknownDeleted) Decision.WRITE else Decision.IGNORE
        return if (localDeleted) Decision.IGNORE else Decision.DELETE
    }

    /**
     * Tras restaurar una copia antigua, las órdenes vuelven a generar lo que la nube ya tiene. Eso no es una edición y gana
     * la nube, salvo que la orden se haya cambiado aquí después: entonces lo de la nube es lo que sobra.
     */
    private suspend fun regeneratedByOrder(table: LedgerTable, row: JSONObject, id: String, epochDay: Long, ctx: LedgerPull): Boolean {
        if (sync.cursor(table.markPrefix + id) != null) return false
        val order = ctx.orderOf(table, id, LocalDate.ofEpochDay(epochDay)) ?: return false
        return order.updatedAt <= editedAt(row)
    }

    private suspend fun applyTransaction(row: JSONObject, ctx: LedgerPull): LedgerApply {
        val local = ctx.transaction(row.getString("id"))
        val dao = db.transactionDao()
        val regenerated = local != null && local.deletedAt == null && local.createdAt == local.updatedAt &&
            regeneratedByOrder(LedgerTable.APUNTES, row, local.id, local.epochDay, ctx)
        when (decide(row, local?.let { if (regenerated) Long.MIN_VALUE else LedgerMapper.editedAt(it) }, local?.deletedAt != null)) {
            Decision.IGNORE -> return LedgerApply.IGNORED
            Decision.DELETE -> {
                val remoteMs = editedAt(row)
                // `markDeleted` suelta a los hijos con MAX(su hora, la del borrado): un hijo editado después no baja de hora.
                dao.markDeleted(local!!.id, remoteMs)
                return confirm(LedgerTable.APUNTES, ctx) { LedgerMapper.transaction(dao.getByIdIncludingDeleted(local.id)!!, it) }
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
        return confirm(LedgerTable.APUNTES, ctx) { LedgerMapper.transaction(entity, it) }
    }

    private suspend fun applyTransfer(row: JSONObject, ctx: LedgerPull): LedgerApply {
        val local = ctx.transfer(row.getString("id"))
        val dao = db.transferDao()
        val regenerated = local != null && local.deletedAt == null && local.createdAt == local.updatedAt &&
            regeneratedByOrder(LedgerTable.TRANSFERENCIAS, row, local.id, local.epochDay, ctx)
        when (decide(row, local?.let { if (regenerated) Long.MIN_VALUE else LedgerMapper.editedAt(it) }, local?.deletedAt != null)) {
            Decision.IGNORE -> return LedgerApply.IGNORED
            Decision.DELETE -> {
                dao.markDeleted(local!!.id, editedAt(row))
                return confirm(LedgerTable.TRANSFERENCIAS, ctx) { LedgerMapper.transfer(dao.getByIdIncludingDeleted(local.id)!!, it) }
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
        return confirm(LedgerTable.TRANSFERENCIAS, ctx) { LedgerMapper.transfer(entity, it) }
    }

    private suspend fun applyOrder(row: JSONObject, ctx: LedgerPull): LedgerApply {
        val local = ctx.order(row.getString("id"))
        val decision = decide(row, local?.let(LedgerMapper::editedAt), local?.deletedAt != null, keepUnknownDeleted = true)
        if (decision == Decision.IGNORE) return LedgerApply.IGNORED
        val kind = enumValueOf<RecurringKind>(row.getString("tipo"))
        val period = enumValueOf<RecurringPeriodUnit>(row.getString("periodo_unidad"))
        val reminder = enumValueOf<ReminderOption>(row.text("recordatorio") ?: "NO")
        val deleted = row.text("deleted_at") != null
        // El móvil no guarda cuentas borradas que no conocía: una orden borrada se queda con las que ya tenía.
        val missingAccount = if (deleted) LedgerApply.IGNORED else LedgerApply.HELD
        val account = ctx.account(row.getString("cuenta_id")) ?: local?.accountId?.takeIf { deleted } ?: return missingAccount
        val destination = row.text("cuenta_destino_id")?.let {
            ctx.account(it) ?: if (deleted && local != null) local.destinationAccountId else return missingAccount
        }
        val category = row.text("categoria_id")?.let { ctx.category(it) ?: return LedgerApply.HELD }
        val currency = row.getString("moneda")
        val remote = RecurringRuleEntity(
            id = local?.id ?: row.getString("id"), kind = kind.name,
            amountMinor = MoneyMath.toMinor(row.decimal("importe"), currency), currency = currency,
            accountId = account, destinationAccountId = destination, categoryId = category,
            productId = row.text("producto_id"), description = row.text("descripcion").orEmpty(),
            merchant = row.text("comercio").orEmpty(),
            units = row.text("unidades")?.toBigDecimal()?.stripTrailingZeros()?.toPlainString(),
            commissionMinor = row.text("comision")?.let { MoneyMath.toMinor(it.toBigDecimal(), currency) },
            withholdingMinor = row.text("retencion")?.let { MoneyMath.toMinor(it.toBigDecimal(), currency) },
            startEpochDay = LocalDate.parse(row.getString("fecha_inicio")).toEpochDay(),
            endEpochDay = row.text("fecha_fin")?.let { LocalDate.parse(it).toEpochDay() },
            periodQuantity = row.getInt("periodo_cantidad"), periodUnit = period.name,
            reminder = reminder.name, reminderCustomDays = row.text("recordatorio_dias")?.toInt(),
            archived = row.getBoolean("archivada"),
            lastGeneratedEpochDay = row.text("generada_hasta")?.let { LocalDate.parse(it).toEpochDay() },
            createdAt = local?.createdAt ?: createdAt(row), updatedAt = editedAt(row),
            deletedAt = row.text("deleted_at")?.let(::millis),
        )
        val web = row.text("editado_por") == "web"
        val keepGenerated = local != null && local.copy(
            updatedAt = remote.updatedAt, lastGeneratedEpochDay = remote.lastGeneratedEpochDay,
            categoryId = if (web) remote.categoryId else local.categoryId,
        ) == remote
        val now = clock()
        val zone = ZoneId.systemDefault()
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val date = OffsetDateTime.parse(row.getString("editado_en")).atZoneSameInstant(zone).toLocalDate()
        val from = minOf(date, today)
        val generatedSinceEdit = remote.lastGeneratedEpochDay?.let { it >= from.toEpochDay() } == true
        if (web && keepGenerated && local != null && local.categoryId != category && !kind.isInvestment()) {
            moveGeneratedCategory(local, remote, today, now)
        }
        val merged = when {
            keepGenerated || kind.isInvestment() -> remote.copy(
                lastGeneratedEpochDay = listOfNotNull(local?.lastGeneratedEpochDay, remote.lastGeneratedEpochDay).maxOrNull(),
            )
            remote.deletedAt != null || web && (local != null || generatedSinceEdit) ->
                db.retireGeneratedAndPrepareRule(local ?: remote, remote, from, today, now)
            local != null -> {
                // Lo cambió otro móvil, que ya retiró lo suyo: aquí sobra lo generado con la versión anterior.
                val until = lastGeneratedDay(today, local.lastGeneratedEpochDay, remote.lastGeneratedEpochDay)
                val first = db.retireGenerated(local.id, from, until, now, unsentOnly = true)
                remote.copy(lastGeneratedEpochDay = remote.lastGeneratedEpochDay?.let { minOf(it, first?.minus(1) ?: it) })
            }
            else -> remote
        }
        db.recurringRuleDao().upsert(merged)
        // El reenvío con autor móvil evita que otra instalación repita la edición web.
        if (web) return LedgerApply.APPLIED
        return confirm(LedgerTable.ORDENES, ctx) { LedgerMapper.order(remote, it) }
    }

    private suspend fun moveGeneratedCategory(
        previous: RecurringRuleEntity, edited: RecurringRuleEntity, today: LocalDate, now: Long,
    ) {
        val transfer = previous.kind == RecurringKind.TRANSFERENCIA.name
        val table = if (transfer) LedgerTable.TRANSFERENCIAS else LedgerTable.APUNTES
        val start = today.toEpochDay()
        val end = lastGeneratedDay(today, previous.lastGeneratedEpochDay, edited.lastGeneratedEpochDay)
        for (day in start..end) {
            val generated = RecurringRepository.generatedId(previous.id, LocalDate.ofEpochDay(day))
            for (id in listOf(generated, LedgerIds.remote(table, generated))) {
                if (transfer) {
                    val row = db.transferDao().getById(id) ?: continue
                    if (row.epochDay < start || row.categoryId != previous.categoryId) continue
                    db.transferDao().upsert(row.copy(categoryId = edited.categoryId, updatedAt = maxOf(now, row.updatedAt + 1)))
                } else {
                    val row = db.transactionDao().getById(id) ?: continue
                    if (row.epochDay < start || row.categoryId != previous.categoryId) continue
                    db.transactionDao().upsert(row.copy(categoryId = edited.categoryId, updatedAt = maxOf(now, row.updatedAt + 1)))
                }
            }
        }
    }

    private suspend fun applyCategory(row: JSONObject, ctx: LedgerPull): LedgerApply {
        val local = ctx.categoryEntity(row.getString("id"))
        val dao = db.categoryDao()
        // Una categoría borrada que este móvil no tenía se guarda marcada: lo que depende de ella la encuentra.
        when (decide(row, local?.let(LedgerMapper::editedAt), local?.deletedAt != null, keepUnknownDeleted = true)) {
            Decision.IGNORE -> return LedgerApply.IGNORED
            Decision.DELETE -> {
                val ids = listOf(local!!.id)
                dao.markDeleted(ids, editedAt(row))
                db.notificationDao().clearCategoryFromStructures(ids)
                db.notificationDao().clearCategoryFromRules(ids)
                return confirm(LedgerTable.CATEGORIAS, ctx) { LedgerMapper.category(sync.categoryIncludingDeleted(local.id)!!, it) }
            }
            Decision.WRITE -> Unit
        }
        val id = local?.id ?: row.getString("id")
        val deletedAt = row.text("deleted_at")?.let(::millis)
        val kind = row.text("tipo_inversion")?.takeIf { deletedAt == null && runCatching { enumValueOf<InvestmentKind>(it) }.isSuccess }
            ?.takeIf { sync.otherCategoryWithKindIncludingDeleted(it, id) == null }
        val entity = CategoryEntity(
            id = id, name = row.getString("nombre"), kind = local?.kind ?: "GASTO",
            parentId = row.text("padre_id")?.let { ctx.category(it) ?: it }, colorArgb = row.getLong("color_argb"),
            archived = row.optBoolean("archivada", false), sortOrder = row.optInt("orden", 0),
            icon = row.text("icono"), investmentKind = kind, deletedAt = deletedAt, updatedAt = editedAt(row),
        )
        dao.upsert(entity)
        return confirm(LedgerTable.CATEGORIAS, ctx) { LedgerMapper.category(entity, it) }
    }

    private suspend fun applyBudget(row: JSONObject, ctx: LedgerPull): LedgerApply {
        val local = ctx.budgetEntity(row.getString("id"))
        val dao = db.budgetDao()
        when (decide(row, local?.let(LedgerMapper::editedAt), local?.deletedAt != null, keepUnknownDeleted = true)) {
            Decision.IGNORE -> return LedgerApply.IGNORED
            Decision.DELETE -> {
                dao.markDeleted(local!!.id, editedAt(row))
                return confirm(LedgerTable.PRESUPUESTOS, ctx) { LedgerMapper.budget(sync.budgetIncludingDeleted(local.id)!!, it) }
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
            alertThresholdPct = row.optInt("umbral_alerta_porcentaje", 90), deletedAt = row.text("deleted_at")?.let(::millis), updatedAt = editedAt(row),
        )
        dao.upsert(entity)
        return confirm(LedgerTable.PRESUPUESTOS, ctx) { LedgerMapper.budget(entity, it) }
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
        return confirm(LedgerTable.REGLAS, ctx) { env ->
            LedgerMapper.rule(dao.getRulesForBudgetIncludingDeleted(budgetId).first { it.categoryId == categoryId }, env)
        }
    }

    /** Guarda la marca de lo recién aplicado: no es un cambio local y no debe reenviarse. */
    private suspend fun confirm(table: LedgerTable, ctx: LedgerPull, build: suspend (LedgerEnv) -> LedgerRow): LedgerApply {
        marks.saveSent(table, listOf(build(ctx.env)))
        return LedgerApply.APPLIED
    }

    private fun editedAt(row: JSONObject): Long = millis(row.getString("editado_en"))

    /** Milisegundos de una hora remota; con microsegundos se redondea hacia arriba (nunca por debajo de lo guardado). */
    private fun millis(text: String): Long {
        val instant = OffsetDateTime.parse(text).toInstant()
        return instant.toEpochMilli() + if (instant.nano % 1_000_000 != 0) 1 else 0
    }
    private fun createdAt(row: JSONObject): Long =
        row.text("created_at")?.let { OffsetDateTime.parse(it).toInstant().toEpochMilli() } ?: clock()

    private companion object {
        const val BATCH = 200
        /** Filas locales por página al enviar. */
        const val PAGE = 500
        /** Filas remotas por página al recibir. */
        const val PAGE_SIZE = 1000
        const val MAX_CONSECUTIVE_ERRORS = 5
        /** Ids por petición al volver a pedir filas en espera. */
        const val WAIT_CHUNK = 100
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

    /** La orden que generó la fila de ese día. Se lee cada vez: puede editarse durante la descarga. */
    suspend fun orderOf(table: LedgerTable, id: String, date: LocalDate): RecurringRuleEntity? =
        db.recurringRuleDao().getAllForBackup().firstOrNull {
            val generated = RecurringRepository.generatedId(it.id, date)
            id == generated || id == env.id(table, generated)
        }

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

    suspend fun order(remote: String): RecurringRuleEntity? {
        val dao = db.recurringRuleDao()
        val id = resolve(LedgerTable.ORDENES, remote, { dao.getAllForBackup().map { it.id } }) {
            dao.getByIdIncludingDeleted(it) != null
        }
        return id?.let { dao.getByIdIncludingDeleted(it) }
    }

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
