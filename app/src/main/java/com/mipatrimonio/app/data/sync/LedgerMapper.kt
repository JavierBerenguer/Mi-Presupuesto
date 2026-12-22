package com.mipatrimonio.app.data.sync

import com.mipatrimonio.app.data.db.BudgetCategoryEntity
import com.mipatrimonio.app.data.db.BudgetEntity
import com.mipatrimonio.app.data.db.CategoryEntity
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

/** Traducción determinista de ids locales a los `uuid` de Supabase. */
internal object LedgerIds {
    private val CANONICAL = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")

    /** Un UUID canónico viaja tal cual (en minúsculas); otro id se traduce con `mipatrimonio:<tabla>:<id>`. */
    fun remote(table: String, localId: String): String =
        if (CANONICAL.matches(localId)) localId.lowercase() else nameUuid("mipatrimonio:$table:$localId")

    fun account(localId: String): String = SyncRepository.accountIdToRemoteId(localId)

    /** Id de `presupuesto_categorias`: derivado del presupuesto y la categoría (ya traducidos). */
    fun rule(remoteBudgetId: String, remoteCategoryId: String): String =
        nameUuid("mipatrimonio:presupuesto_categorias:$remoteBudgetId:$remoteCategoryId")

    private fun nameUuid(text: String) = UUID.nameUUIDFromBytes(text.toByteArray(Charsets.UTF_8)).toString()
}

/** Datos del entorno necesarios para construir las filas: perfil activo y divisa de cada cuenta local. */
internal class LedgerEnv(val profileId: String?, val currencies: Map<String, String>) {
    fun currency(accountId: String) = currencies[accountId] ?: "EUR"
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
        JSONObject().base(env, LedgerIds.remote("apuntes", e.id), e.deletedAt, editedAt(e.updatedAt, e.createdAt))
            .put("tipo", e.type).put("importe", MoneyMath.toDecimal(e.amountMinor, e.currency)).put("moneda", e.currency)
            .put("fecha", LocalDate.ofEpochDay(e.epochDay).toString()).put("cuenta_id", LedgerIds.account(e.accountId))
            .put("categoria_id", e.categoryId?.let { LedgerIds.remote("categorias", it) } ?: JSONObject.NULL)
            .put("descripcion", e.description).put("comercio", e.merchant).put("notas", e.notes).put("origen", e.source)
            .put("grupo_padre_id", e.groupParentId?.let { LedgerIds.remote("apuntes", it) } ?: JSONObject.NULL)
            .put("created_at", iso(e.createdAt)),
    )

    fun transfer(e: TransferEntity, env: LedgerEnv) = LedgerRow(
        e.id,
        JSONObject().base(env, LedgerIds.remote("transferencias", e.id), e.deletedAt, editedAt(e.updatedAt, e.createdAt))
            .put("cuenta_origen_id", LedgerIds.account(e.fromAccountId)).put("cuenta_destino_id", LedgerIds.account(e.toAccountId))
            .put("importe_origen", MoneyMath.toDecimal(e.fromAmountMinor, env.currency(e.fromAccountId)))
            .put("importe_destino", MoneyMath.toDecimal(e.toAmountMinor, env.currency(e.toAccountId)))
            .put("fecha", LocalDate.ofEpochDay(e.epochDay).toString()).put("descripcion", e.description)
            .put("categoria_id", e.categoryId?.let { LedgerIds.remote("categorias", it) } ?: JSONObject.NULL)
            .put("created_at", iso(e.createdAt)),
    )

    fun category(e: CategoryEntity, env: LedgerEnv) = LedgerRow(
        e.id,
        JSONObject().base(env, LedgerIds.remote("categorias", e.id), e.deletedAt, editedAt(e.updatedAt, 0))
            .put("nombre", e.name).put("padre_id", e.parentId?.let { LedgerIds.remote("categorias", it) } ?: JSONObject.NULL)
            .put("color_argb", e.colorArgb).put("archivada", e.archived).put("orden", e.sortOrder)
            .put("icono", e.icon ?: JSONObject.NULL).put("tipo_inversion", e.investmentKind ?: JSONObject.NULL),
    )

    fun budget(e: BudgetEntity, env: LedgerEnv) = LedgerRow(
        e.id,
        JSONObject().base(env, LedgerIds.remote("presupuestos", e.id), e.deletedAt, editedAt(e.updatedAt, e.createdAt))
            .put("categoria_id", e.categoryId?.let { LedgerIds.remote("categorias", it) } ?: JSONObject.NULL)
            .put("periodo", e.period).put("limite", MoneyMath.toDecimal(e.limitMinor, e.currency)).put("moneda", e.currency)
            .put("archivado", e.archived).put("nombre", e.name)
            .put("fecha_inicio", LocalDate.ofEpochDay(e.startEpochDay).toString())
            .put("fecha_fin", e.endEpochDay?.let { LocalDate.ofEpochDay(it).toString() } ?: JSONObject.NULL)
            .put("umbral_alerta_porcentaje", e.alertThresholdPct).put("created_at", iso(e.createdAt)),
    )

    fun rule(e: BudgetCategoryEntity, env: LedgerEnv): LedgerRow {
        val budget = LedgerIds.remote("presupuestos", e.budgetId)
        val category = LedgerIds.remote("categorias", e.categoryId)
        return LedgerRow(
            ruleKey(e.budgetId, e.categoryId),
            JSONObject().put("id", LedgerIds.rule(budget, category))
                .put("deleted_at", e.deletedAt?.let(::iso) ?: JSONObject.NULL)
                .put("editado_en", iso(editedAt(e.updatedAt, 0))).put("editado_por", "movil")
                .put("presupuesto_id", budget).put("categoria_id", category)
                .put("incluye_subcategorias", e.includeSubcategories),
        )
    }

    fun ruleKey(budgetId: String, categoryId: String) = "$budgetId|$categoryId"

    /** Hora real de la edición; las filas anteriores a T-138 (hora 0) usan la de creación si existe, o el origen de los tiempos. */
    private fun editedAt(updatedAt: Long, createdAt: Long) = if (updatedAt > 0) updatedAt else maxOf(createdAt, 0L)
}
