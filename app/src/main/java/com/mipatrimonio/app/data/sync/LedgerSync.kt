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
import java.time.DateTimeException
import java.time.LocalDate
import java.time.OffsetDateTime

/** Resultado de aplicar una fila remota. [HELD]: falta algo de lo que depende (p. ej. su categoría); se reintentará. */
internal enum class LedgerApply { APPLIED, IGNORED, HELD, SKIPPED }

data class LedgerProgress(
    val running: Boolean = false, val table: String? = null, val sent: Int = 0,
    val errors: Int = 0, val lastError: String? = null,
)

class LedgerSyncException(message: String) : Exception(message)

internal data class LedgerPushResult(val sent: Int, val errors: Int, val lastError: String?)

/**
 * Sincronización de `categorias`, `presupuestos`, `presupuesto_categorias`, `apuntes` y `transferencias` (T-139).
 *
 * Envío: no hay hooks en cada escritura. Cada fila se compara con la huella de lo último enviado (`sync_cursor`,
 * claves `env:<tabla>:<id>`); la diferencia es lo pendiente. Así cubre cualquier camino que escriba (repositorios,
 * recurrentes, importación, restauración) y se reanuda sola tras un corte: la huella solo se guarda tras el 2xx.
 * Recepción: gana la fila con `editado_en` más reciente (la misma regla que el disparador de Supabase).
 */
internal class LedgerSync(
    private val db: AppDatabase,
    private val settings: SettingsRepository,
    private val clock: () -> Long,
) {
    private val sync = db.syncDao()
    private val pushLock = Mutex()
    private val state = MutableStateFlow(LedgerProgress())
    val progress: StateFlow<LedgerProgress> = state

    suspend fun newPull() = LedgerPull(db, environment())

    private suspend fun environment() = LedgerEnv(
        settings.settings.first().syncProfileId,
        db.accountDao().getAllForBackup().associate { it.id to it.currency },
    )

    // ───────────── Envío ─────────────

    suspend fun push(client: SyncAuthClient, remoteError: (SyncHttpResponse) -> Exception): LedgerPushResult = pushLock.withLock {
        val env = environment()
        var sent = 0
        var errors = 0
        var lastError: String? = null
        var consecutive = 0
        try {
            for (table in TABLES) {
                state.value = LedgerProgress(true, table, sent, errors, lastError)
                val prefix = markPrefix(table)
                val marks = sync.cursorsWithPrefix(prefix).associate { it.tabla.substring(prefix.length) to it.ultimoUpdatedAt }
                forEachPage(table, env) { rows ->
                    rows.filter { marks[it.key] != it.hash }.chunked(BATCH).forEach { batch ->
                        val response = post(client, table, batch)
                        when {
                            response.status in 200..299 -> { markSent(table, batch); sent += batch.size; consecutive = 0 }
                            response.status in 400..499 -> batch.forEach { row ->
                                val single = if (batch.size == 1) response else post(client, table, listOf(row))
                                when {
                                    single.status in 200..299 -> { markSent(table, listOf(row)); sent++; consecutive = 0 }
                                    single.status in 400..499 -> {
                                        errors++; consecutive++
                                        lastError = "$table (${single.status}): " + single.body.take(200)
                                        if (consecutive >= MAX_CONSECUTIVE_ERRORS) throw LedgerSyncException(
                                            "Supabase rechaza las filas de $table (${single.status}): " + single.body.take(200),
                                        )
                                    }
                                    else -> throw remoteError(single)
                                }
                            }
                            else -> throw remoteError(response)
                        }
                        state.value = LedgerProgress(true, table, sent, errors, lastError)
                    }
                }
            }
        } finally {
            state.value = LedgerProgress(false, null, sent, errors, lastError)
        }
        LedgerPushResult(sent, errors, lastError)
    }

    private suspend fun post(client: SyncAuthClient, table: String, rows: List<LedgerRow>) = client.authorized(
        SyncHttpRequest(
            "POST", "/rest/v1/$table?on_conflict=id", body = JSONArray(rows.map { it.json }).toString(),
            headers = mapOf("Prefer" to "resolution=merge-duplicates,return=minimal"),
        ),
    )

    private suspend fun markSent(table: String, rows: List<LedgerRow>) =
        sync.upsertCursors(rows.map { SyncCursorEntity(markPrefix(table) + it.key, it.hash) })

    private suspend fun forEachPage(table: String, env: LedgerEnv, block: suspend (List<LedgerRow>) -> Unit) {
        when (table) {
            "categorias" -> block(db.categoryDao().getAllIncludingDeleted().map { LedgerMapper.category(it, env) })
            "presupuestos" -> block(db.budgetDao().getAllIncludingDeleted().map { LedgerMapper.budget(it, env) })
            "presupuesto_categorias" -> block(db.budgetDao().getAllRulesIncludingDeleted().map { LedgerMapper.rule(it, env) })
            "apuntes" -> pages({ after -> sync.transactionsAfterIncludingDeleted(after, PAGE) }, { it.id }) { page ->
                block(page.map { LedgerMapper.transaction(it, env) })
            }
            "transferencias" -> pages({ after -> sync.transfersAfterIncludingDeleted(after, PAGE) }, { it.id }) { page ->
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

    suspend fun apply(table: String, row: JSONObject, ctx: LedgerPull): LedgerApply = try {
        when (table) {
            "categorias" -> applyCategory(row, ctx)
            "presupuestos" -> applyBudget(row, ctx)
            "presupuesto_categorias" -> applyRule(row, ctx)
            "apuntes" -> applyTransaction(row, ctx)
            "transferencias" -> applyTransfer(row, ctx)
            else -> LedgerApply.SKIPPED
        }
    } catch (_: JSONException) { LedgerApply.SKIPPED }
    catch (_: IllegalArgumentException) { LedgerApply.SKIPPED }
    catch (_: ArithmeticException) { LedgerApply.SKIPPED }
    catch (_: DateTimeException) { LedgerApply.SKIPPED }

    private suspend fun applyTransaction(row: JSONObject, ctx: LedgerPull): LedgerApply {
        val remoteMs = editedAt(row)
        val local = ctx.transaction(row.getString("id"))
        if (local != null && remoteMs <= local.updatedAt) return LedgerApply.IGNORED
        val dao = db.transactionDao()
        if (row.text("deleted_at") != null) {
            if (local == null || local.deletedAt != null) return LedgerApply.IGNORED
            dao.markDeleted(local.id, remoteMs)
            return confirm("apuntes", ctx) { LedgerMapper.transaction(dao.getByIdIncludingDeleted(local.id)!!, it) }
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
            createdAt = local?.createdAt ?: createdAt(row), updatedAt = remoteMs,
            groupParentId = row.text("grupo_padre_id")?.let { ctx.transactionId(it) ?: it }, deletedAt = null,
        )
        dao.upsert(entity)
        return confirm("apuntes", ctx) { LedgerMapper.transaction(entity, it) }
    }

    private suspend fun applyTransfer(row: JSONObject, ctx: LedgerPull): LedgerApply {
        val remoteMs = editedAt(row)
        val local = ctx.transfer(row.getString("id"))
        if (local != null && remoteMs <= local.updatedAt) return LedgerApply.IGNORED
        val dao = db.transferDao()
        if (row.text("deleted_at") != null) {
            if (local == null || local.deletedAt != null) return LedgerApply.IGNORED
            dao.markDeleted(local.id, remoteMs)
            return confirm("transferencias", ctx) { LedgerMapper.transfer(dao.getByIdIncludingDeleted(local.id)!!, it) }
        }
        val from = ctx.account(row.getString("cuenta_origen_id")) ?: return LedgerApply.HELD
        val to = ctx.account(row.getString("cuenta_destino_id")) ?: return LedgerApply.HELD
        val category = row.text("categoria_id")?.let { ctx.category(it) ?: return LedgerApply.HELD }
        val entity = TransferEntity(
            id = local?.id ?: row.getString("id"), fromAccountId = from, toAccountId = to,
            fromAmountMinor = MoneyMath.toMinor(row.decimal("importe_origen"), ctx.env.currency(from)),
            toAmountMinor = MoneyMath.toMinor(row.decimal("importe_destino"), ctx.env.currency(to)),
            epochDay = LocalDate.parse(row.getString("fecha")).toEpochDay(), description = row.optString("descripcion", ""),
            createdAt = local?.createdAt ?: createdAt(row), updatedAt = remoteMs, categoryId = category, deletedAt = null,
        )
        dao.upsert(entity)
        return confirm("transferencias", ctx) { LedgerMapper.transfer(entity, it) }
    }

    private suspend fun applyCategory(row: JSONObject, ctx: LedgerPull): LedgerApply {
        val remoteMs = editedAt(row)
        val local = ctx.categoryEntity(row.getString("id"))
        if (local != null && remoteMs <= local.updatedAt) return LedgerApply.IGNORED
        val dao = db.categoryDao()
        if (row.text("deleted_at") != null) {
            if (local == null || local.deletedAt != null) return LedgerApply.IGNORED
            dao.markDeleted(listOf(local.id), remoteMs)
            return confirm("categorias", ctx) { LedgerMapper.category(sync.categoryIncludingDeleted(local.id)!!, it) }
        }
        val id = local?.id ?: row.getString("id")
        val kind = row.text("tipo_inversion")?.also { enumValueOf<InvestmentKind>(it) }
            ?.takeIf { sync.otherCategoryWithKindIncludingDeleted(it, id) == null }
        val entity = CategoryEntity(
            id = id, name = row.getString("nombre"), kind = local?.kind ?: "GASTO",
            parentId = row.text("padre_id")?.let { ctx.category(it) ?: it }, colorArgb = row.getLong("color_argb"),
            archived = row.optBoolean("archivada", false), sortOrder = row.optInt("orden", 0),
            icon = row.text("icono"), investmentKind = kind, deletedAt = null, updatedAt = remoteMs,
        )
        dao.upsert(entity)
        return confirm("categorias", ctx) { LedgerMapper.category(entity, it) }
    }

    private suspend fun applyBudget(row: JSONObject, ctx: LedgerPull): LedgerApply {
        val remoteMs = editedAt(row)
        val local = ctx.budgetEntity(row.getString("id"))
        if (local != null && remoteMs <= local.updatedAt) return LedgerApply.IGNORED
        val dao = db.budgetDao()
        if (row.text("deleted_at") != null) {
            if (local == null || local.deletedAt != null) return LedgerApply.IGNORED
            dao.markDeleted(local.id, remoteMs)
            return confirm("presupuestos", ctx) { LedgerMapper.budget(sync.budgetIncludingDeleted(local.id)!!, it) }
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
            alertThresholdPct = row.optInt("umbral_alerta_porcentaje", 90), deletedAt = null, updatedAt = remoteMs,
        )
        dao.upsert(entity)
        return confirm("presupuestos", ctx) { LedgerMapper.budget(entity, it) }
    }

    private suspend fun applyRule(row: JSONObject, ctx: LedgerPull): LedgerApply {
        val remoteMs = editedAt(row)
        val budgetId = ctx.budget(row.getString("presupuesto_id"))
        val categoryId = ctx.category(row.getString("categoria_id"))
        val deleted = row.text("deleted_at") != null
        if (budgetId == null || categoryId == null) return if (deleted) LedgerApply.IGNORED else LedgerApply.HELD
        val dao = db.budgetDao()
        val local = dao.getRulesForBudgetIncludingDeleted(budgetId).firstOrNull { it.categoryId == categoryId }
        if (local != null && remoteMs <= local.updatedAt) return LedgerApply.IGNORED
        if (deleted) {
            if (local == null || local.deletedAt != null) return LedgerApply.IGNORED
            dao.markRulesDeleted(budgetId, listOf(categoryId), remoteMs)
        } else {
            dao.upsertRules(listOf(BudgetCategoryEntity(budgetId, categoryId, row.optBoolean("incluye_subcategorias", false), null, remoteMs)))
        }
        return confirm("presupuesto_categorias", ctx) { env ->
            LedgerMapper.rule(dao.getRulesForBudgetIncludingDeleted(budgetId).first { it.categoryId == categoryId }, env)
        }
    }

    /** Guarda la huella de lo recién aplicado: no es un cambio local y no debe reenviarse. */
    private suspend fun confirm(table: String, ctx: LedgerPull, build: suspend (LedgerEnv) -> LedgerRow): LedgerApply {
        markSent(table, listOf(build(ctx.env)))
        return LedgerApply.APPLIED
    }

    private fun editedAt(row: JSONObject): Long = OffsetDateTime.parse(row.getString("editado_en")).toInstant().toEpochMilli()
    private fun createdAt(row: JSONObject): Long =
        row.text("created_at")?.let { OffsetDateTime.parse(it).toInstant().toEpochMilli() } ?: clock()

    companion object {
        /** Orden de recepción: categorías y presupuestos antes de lo que las referencia. */
        val TABLES = listOf("categorias", "presupuestos", "presupuesto_categorias", "apuntes", "transferencias")
        private const val BATCH = 200
        private const val PAGE = 500
        private const val MAX_CONSECUTIVE_ERRORS = 5
        fun markPrefix(table: String) = "env:$table:"
    }
}

private fun JSONObject.text(name: String): String? = if (!has(name) || isNull(name)) null else getString(name)
private fun JSONObject.decimal(name: String): BigDecimal = BigDecimal(get(name).toString())

/** Resolución de ids remotos a locales durante una descarga; las listas de ids se leen una sola vez. */
internal class LedgerPull(private val db: AppDatabase, val env: LedgerEnv) {
    private val sync = db.syncDao()
    private var accountIds: List<String>? = null
    private val translated = mutableMapOf<String, Map<String, String>>()

    suspend fun account(remote: String): String? =
        SyncRepository.remoteIdToAccountId(remote, accountIds ?: db.accountDao().getAllForBackup().map { it.id }.also { accountIds = it })

    suspend fun transaction(remote: String): TransactionEntity? =
        transactionId(remote)?.let { db.transactionDao().getByIdIncludingDeleted(it) }
    suspend fun transactionId(remote: String): String? = resolve("apuntes", remote, sync::transactionIdsIncludingDeleted) {
        db.transactionDao().getByIdIncludingDeleted(it) != null
    }

    suspend fun transfer(remote: String): TransferEntity? =
        resolve("transferencias", remote, sync::transferIdsIncludingDeleted) { db.transferDao().getByIdIncludingDeleted(it) != null }
            ?.let { db.transferDao().getByIdIncludingDeleted(it) }

    suspend fun category(remote: String): String? = resolve("categorias", remote, sync::categoryIdsIncludingDeleted) {
        sync.categoryIncludingDeleted(it) != null
    }
    suspend fun categoryEntity(remote: String): CategoryEntity? = category(remote)?.let { sync.categoryIncludingDeleted(it) }

    suspend fun budget(remote: String): String? = resolve("presupuestos", remote, sync::budgetIdsIncludingDeleted) {
        sync.budgetIncludingDeleted(it) != null
    }
    suspend fun budgetEntity(remote: String): BudgetEntity? = budget(remote)?.let { sync.budgetIncludingDeleted(it) }

    /** El id remoto es el local si existe con ese mismo id; si no, el de un local traducido (no UUID o en mayúsculas). */
    private suspend fun resolve(table: String, remote: String, ids: suspend () -> List<String>, exists: suspend (String) -> Boolean): String? {
        if (exists(remote)) return remote
        val map = translated.getOrPut(table) { ids().filter { LedgerIds.remote(table, it) != it }.associateBy { LedgerIds.remote(table, it) } }
        return map[remote]
    }
}
