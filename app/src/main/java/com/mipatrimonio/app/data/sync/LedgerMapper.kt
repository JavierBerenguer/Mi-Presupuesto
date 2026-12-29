package com.mipatrimonio.app.data.sync

import com.mipatrimonio.app.data.db.BudgetCategoryEntity
import com.mipatrimonio.app.data.db.BudgetEntity
import com.mipatrimonio.app.data.db.CategoryEntity
import com.mipatrimonio.app.data.db.LedgerNames
import com.mipatrimonio.app.data.db.RecurringRuleEntity
import com.mipatrimonio.app.data.db.TransactionEntity
import com.mipatrimonio.app.data.db.TransferEntity
import com.mipatrimonio.app.domain.model.MoneyMath
import org.json.JSONObject
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

/**
 * Traducción determinista de ids locales a los `uuid` de Supabase (una sola cuenta por base de datos). Fórmula exacta
 * (para la web, T-140): un id local que ya es un UUID canónico (8-4-4-4-12 hexadecimal) viaja tal cual, en minúsculas;
 * cualquier otro es `UUID.nameUUIDFromBytes("mipatrimonio:<tabla>:<id local>".getBytes(UTF-8))`, es decir MD5 versión 3
 * de Java **sin espacio de nombres** (no `uuid3` de Python, que antepone uno). `<tabla>` es `apuntes`,
 * `transferencias`, `categorias`, `presupuestos` u `ordenes_permanentes`.
 * Id de `presupuesto_categorias`: la misma función sobre
 * `"mipatrimonio:presupuesto_categorias:<uuid del presupuesto>:<uuid de la categoría>"`.
 * Las cuentas siguen con `SyncRepository.accountIdToRemoteId`.
 */
internal object LedgerIds {
    private val CANONICAL = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")

    fun remote(table: LedgerTable, localId: String): String =
        if (CANONICAL.matches(localId)) localId.lowercase() else nameUuid("mipatrimonio:${table.remote}:$localId")

    fun account(localId: String): String = SyncRepository.accountIdToRemoteId(localId)

    fun rule(remoteBudgetId: String, remoteCategoryId: String): String =
        nameUuid("mipatrimonio:${LedgerNames.REGLAS}:$remoteBudgetId:$remoteCategoryId")

    private fun nameUuid(text: String) = UUID.nameUUIDFromBytes(text.toByteArray(Charsets.UTF_8)).toString()
}

/**
 * Regla de conflictos, escrita una sola vez: gana la hora de edición más reciente; el empate lo conserva lo local.
 * La hora remota con microsegundos se redondea hacia arriba al ms al recibirla, así que un cambio local posterior sin
 * cambio de hora queda siempre por encima de lo guardado en el servidor, que es lo que su disparador exige.
 */
internal object LedgerConflict {
    fun remoteWins(remoteEditedAt: Long, localEditedAt: Long) = remoteEditedAt > localEditedAt
}

/** Datos del entorno para construir filas: perfil activo y divisa de cada cuenta local. */
internal class LedgerEnv(val profileId: String?, val currencies: Map<String, String>) {
    fun currency(accountId: String) = currencies[accountId] ?: "EUR"
    fun id(table: LedgerTable, localId: String) = LedgerIds.remote(table, localId)
}

/** Fila lista para enviar. [key] es el id local (la regla usa `presupuesto|categoría`). */
internal class LedgerRow(val key: String, val json: JSONObject) {
    /** Huella estable del contenido completo: un cambio en cualquier columna la altera. */
    val hash: String by lazy {
        val canonical = json.keys().asSequence().sorted().joinToString("\n") { "$it=${json.get(it)}" }
        MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}

internal object LedgerMapper {
    fun iso(millis: Long): String = OffsetDateTime.ofInstant(Instant.ofEpochMilli(millis), ZoneOffset.UTC).toString()

    private fun JSONObject.base(env: LedgerEnv, id: String, deletedAt: Long?, editedAt: Long) = put("id", id)
        .put("perfil_id", env.profileId ?: JSONObject.NULL)
        .put("deleted_at", deletedAt?.let(::iso) ?: JSONObject.NULL)
        .put("editado_en", iso(editedAt)).put("editado_por", "movil")

    fun transaction(e: TransactionEntity, env: LedgerEnv) = LedgerRow(
        e.id,
        JSONObject().base(env, env.id(LedgerTable.APUNTES, e.id), e.deletedAt, editedAt(e))
            .put("tipo", e.type).put("importe", MoneyMath.toDecimal(e.amountMinor, e.currency)).put("moneda", e.currency)
            .put("fecha", LocalDate.ofEpochDay(e.epochDay).toString()).put("cuenta_id", LedgerIds.account(e.accountId))
            .put("categoria_id", e.categoryId?.let { env.id(LedgerTable.CATEGORIAS, it) } ?: JSONObject.NULL)
            .put("descripcion", e.description).put("comercio", e.merchant).put("notas", e.notes).put("origen", e.source)
            .put("grupo_padre_id", e.groupParentId?.let { env.id(LedgerTable.APUNTES, it) } ?: JSONObject.NULL)
            .put("created_at", iso(e.createdAt)),
    )

    fun transfer(e: TransferEntity, env: LedgerEnv) = LedgerRow(
        e.id,
        JSONObject().base(env, env.id(LedgerTable.TRANSFERENCIAS, e.id), e.deletedAt, editedAt(e))
            .put("cuenta_origen_id", LedgerIds.account(e.fromAccountId)).put("cuenta_destino_id", LedgerIds.account(e.toAccountId))
            .put("importe_origen", MoneyMath.toDecimal(e.fromAmountMinor, env.currency(e.fromAccountId)))
            .put("importe_destino", MoneyMath.toDecimal(e.toAmountMinor, env.currency(e.toAccountId)))
            .put("fecha", LocalDate.ofEpochDay(e.epochDay).toString()).put("descripcion", e.description)
            .put("categoria_id", e.categoryId?.let { env.id(LedgerTable.CATEGORIAS, it) } ?: JSONObject.NULL)
            .put("created_at", iso(e.createdAt)),
    )

    fun order(e: RecurringRuleEntity, env: LedgerEnv) = LedgerRow(
        e.id,
        JSONObject().base(env, env.id(LedgerTable.ORDENES, e.id), e.deletedAt, editedAt(e))
            .put("tipo", e.kind).put("importe", MoneyMath.toDecimal(e.amountMinor, e.currency)).put("moneda", e.currency)
            .put("cuenta_id", LedgerIds.account(e.accountId))
            .put("cuenta_destino_id", e.destinationAccountId?.let(LedgerIds::account) ?: JSONObject.NULL)
            .put("categoria_id", e.categoryId?.let { env.id(LedgerTable.CATEGORIAS, it) } ?: JSONObject.NULL)
            .put("producto_id", e.productId ?: JSONObject.NULL)
            .put("descripcion", e.description).put("comercio", e.merchant)
            .put("unidades", e.units?.toBigDecimal() ?: JSONObject.NULL)
            .put("comision", e.commissionMinor?.let { MoneyMath.toDecimal(it, e.currency) } ?: JSONObject.NULL)
            .put("retencion", e.withholdingMinor?.let { MoneyMath.toDecimal(it, e.currency) } ?: JSONObject.NULL)
            .put("fecha_inicio", LocalDate.ofEpochDay(e.startEpochDay).toString())
            .put("fecha_fin", e.endEpochDay?.let { LocalDate.ofEpochDay(it).toString() } ?: JSONObject.NULL)
            .put("periodo_cantidad", e.periodQuantity).put("periodo_unidad", e.periodUnit)
            .put("recordatorio", e.reminder).put("recordatorio_dias", e.reminderCustomDays ?: JSONObject.NULL)
            .put("archivada", e.archived)
            .put("generada_hasta", e.lastGeneratedEpochDay?.let { LocalDate.ofEpochDay(it).toString() } ?: JSONObject.NULL)
            .put("created_at", iso(e.createdAt)),
    )

    fun category(e: CategoryEntity, env: LedgerEnv) = LedgerRow(
        e.id,
        JSONObject().base(env, env.id(LedgerTable.CATEGORIAS, e.id), e.deletedAt, editedAt(e))
            .put("nombre", e.name).put("padre_id", e.parentId?.let { env.id(LedgerTable.CATEGORIAS, it) } ?: JSONObject.NULL)
            .put("color_argb", e.colorArgb).put("archivada", e.archived).put("orden", e.sortOrder)
            .put("icono", e.icon ?: JSONObject.NULL).put("tipo_inversion", e.investmentKind ?: JSONObject.NULL),
    )

    fun budget(e: BudgetEntity, env: LedgerEnv) = LedgerRow(
        e.id,
        JSONObject().base(env, env.id(LedgerTable.PRESUPUESTOS, e.id), e.deletedAt, editedAt(e))
            .put("categoria_id", e.categoryId?.let { env.id(LedgerTable.CATEGORIAS, it) } ?: JSONObject.NULL)
            .put("periodo", e.period).put("limite", MoneyMath.toDecimal(e.limitMinor, e.currency)).put("moneda", e.currency)
            .put("archivado", e.archived).put("nombre", e.name)
            .put("fecha_inicio", LocalDate.ofEpochDay(e.startEpochDay).toString())
            .put("fecha_fin", e.endEpochDay?.let { LocalDate.ofEpochDay(it).toString() } ?: JSONObject.NULL)
            .put("umbral_alerta_porcentaje", e.alertThresholdPct).put("created_at", iso(e.createdAt)),
    )

    fun rule(e: BudgetCategoryEntity, env: LedgerEnv): LedgerRow {
        val budget = env.id(LedgerTable.PRESUPUESTOS, e.budgetId)
        val category = env.id(LedgerTable.CATEGORIAS, e.categoryId)
        return LedgerRow(
            ruleKey(e.budgetId, e.categoryId),
            JSONObject().put("id", LedgerIds.rule(budget, category))
                .put("deleted_at", e.deletedAt?.let(::iso) ?: JSONObject.NULL)
                .put("editado_en", iso(editedAt(e))).put("editado_por", "movil")
                .put("presupuesto_id", budget).put("categoria_id", category)
                .put("incluye_subcategorias", e.includeSubcategories),
        )
    }

    fun ruleKey(budgetId: String, categoryId: String) = "$budgetId|$categoryId"

    /**
     * Hora efectiva de edición de cada fila local, la misma para enviar y para decidir conflictos. Las anteriores a
     * T-138 (hora 0) usan la de creación si existe; las sembradas (hora 0, sin creación) valen el origen de los tiempos.
     */
    fun editedAt(e: RecurringRuleEntity) = effective(e.updatedAt, e.createdAt)
    fun editedAt(e: TransactionEntity) = effective(e.updatedAt, e.createdAt)
    fun editedAt(e: TransferEntity) = effective(e.updatedAt, e.createdAt)
    fun editedAt(e: CategoryEntity) = effective(e.updatedAt, 0)
    fun editedAt(e: BudgetEntity) = effective(e.updatedAt, e.createdAt)
    fun editedAt(e: BudgetCategoryEntity) = effective(e.updatedAt, 0)
    private fun effective(updatedAt: Long, createdAt: Long) = if (updatedAt > 0) updatedAt else maxOf(createdAt, 0L)
}
