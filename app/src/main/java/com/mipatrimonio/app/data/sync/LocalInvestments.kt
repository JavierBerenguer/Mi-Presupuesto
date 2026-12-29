package com.mipatrimonio.app.data.sync

import androidx.room.withTransaction
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.db.SyncMovimientoEntity
import com.mipatrimonio.app.data.db.SyncProductoEntity
import com.mipatrimonio.app.data.db.SyncValoracionEntity
import com.mipatrimonio.app.data.prices.ProductCandidate
import com.mipatrimonio.app.data.repository.SettingsRepository
import com.mipatrimonio.app.domain.calc.motor.esMonetario
import com.mipatrimonio.app.domain.model.MoneyMath
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

const val LOCAL_PROFILE = "local"

/**
 * Sin cuenta, un traspaso o un ajuste de la plantilla solo se corrige borrándolo. Los de MyInvestor se corrigen
 * volviendo a importar: borrar solo el traspaso dejaría en el fondo de origen unidades que ya salieron.
 */
internal fun SyncMovimientoEntity.isLocalDeletable() =
    perfilId == LOCAL_PROFILE && !(tipo == "traspaso" && origen == "myinvestor")

class LocalInvestmentsException : IllegalArgumentException(
    "Este móvil tiene inversiones guardadas solo aquí y todavía no se pueden pasar a la cuenta. " +
        "Haz una copia de seguridad y elimínalas antes de conectar.",
)

data class LocalProduct(
    val nombre: String,
    val tipo: String,
    val corto: String = "",
    val fuente: String = "manual",
    val codigo: String = "",
    val moneda: String = "EUR",
    val identificador: String? = null,
    val clase: String? = null,
    val entidad: String? = null,
    /** Comisión anual en %, tal como se escribe. */
    val comision: String = "",
    val riesgo: Int? = null,
    val gestora: String? = null,
    val vivo: String? = null,
    val respaldo: String? = null,
    val respaldoMoneda: String? = null,
    /** Composición puesta a mano; vacía, la del proveedor si la hay. */
    val paises: List<ExposureRow> = emptyList(),
    val sectores: List<ExposureRow> = emptyList(),
    val largoPlazo: Boolean = true,
    /** Null: lo que suele ser liquidez, ver [cuentaComoLiquidez]. */
    val liquidez: Boolean? = null,
) {
    val cuentaComoLiquidez: Boolean get() = liquidez ?: esMonetario(nombre, clase)
}

/** El porcentaje, tal como se escribe. */
data class ExposureRow(val nombre: String, val porcentaje: String)

fun ProductCandidate.toLocalProduct() = LocalProduct(
    nombre = name, tipo = type, fuente = source, codigo = code, moneda = currency,
    identificador = identifier.ifBlank { null }, vivo = liveCode,
)

fun SyncProductoEntity.toLocalProduct(): LocalProduct {
    val fields = extra?.let { JSONObject(it) } ?: JSONObject()
    fun text(key: String) = if (fields.isNull(key)) null else fields.optString(key).trim().ifEmpty { null }
    fun exposure(key: String): List<ExposureRow> {
        val rows = fields.optJSONObject("expoManual")?.optJSONArray(key) ?: return emptyList()
        return List(rows.length()) { ExposureRow(rows.getJSONArray(it).getString(0), rows.getJSONArray(it).getString(1)) }
    }
    return LocalProduct(
        nombre, tipo, corto.orEmpty(), fuente ?: "manual", codigo.orEmpty(), moneda, identificador,
        clase ?: text("clase"), entidad ?: text("entidad"), text("ter")?.let { MoneyMath.toInput(it.toBigDecimal().movePointRight(2)) }.orEmpty(),
        text("riesgo")?.toInt(), text("gestora"), text("vivo"), text("respaldo"), text("respaldoMoneda"),
        exposure("paises"), exposure("sectores"),
        fields.optBoolean("largoPlazo", true), fields.opt("liquidez") as? Boolean,
    )
}

class LocalInvestments internal constructor(
    private val db: AppDatabase,
    private val settings: SettingsRepository,
    private val today: () -> LocalDate,
    private val now: () -> String,
) {
    private val dao = db.syncDao()
    val goals = LocalGoals(this, dao, now)
    val valuations: Flow<List<SyncValoracionEntity>> = settings.settings.flatMapLatest {
        if (it.localOnly) dao.observeValoraciones(LOCAL_PROFILE) else flowOf(emptyList())
    }

    internal fun engineInput(productTypes: Map<String, String>, perfilId: String = LOCAL_PROFILE): Flow<EngineInput> {
        val market = combine(dao.observeProductos(perfilId), dao.observePrecios(), dao.observeCierres()) { products, prices, closes ->
            PortfolioMarket(products, prices, closes, productTypes)
        }
        return combine(market, dao.observeMovimientos(perfilId), dao.observeValoraciones(perfilId),
            dao.observeSeries(), dao.observeAjustes(perfilId)) { quotes, rows, points, series, adjustments ->
            EngineInput(quotes, rows, points, series, adjustments?.datosJson)
        }
    }

    internal suspend fun deleteAllRows() = db.withTransaction {
        val profiles = listOf(LOCAL_PROFILE)
        dao.deleteMovimientosOf(profiles)
        dao.deleteValoracionesOf(profiles)
        dao.deleteProductosOf(profiles)
    }

    /** Lo que cambia fuera de las inversiones al vaciarlas. */
    data class ClearEffect(val linkedOperations: Int, val recurringOrders: Int)

    suspend fun clearEffect(): ClearEffect = write { effect() }

    private suspend fun effect() = ClearEffect(
        dao.movimientosOf(LOCAL_PROFILE).count { it.deletedAt == null && it.cuentaId != null },
        db.recurringRuleDao().getActive().count { it.productId != null },
    )

    suspend fun clear(expected: ClearEffect) = write {
        require(effect() == expected) { "Los datos han cambiado. Revisa el aviso." }
        dao.deleteProductPrices(dao.productosForBackup(LOCAL_PROFILE).map { it.id })
        dao.deleteAttempt(LOCAL_PROFILE)
        dao.deleteAjustes(LOCAL_PROFILE)
        deleteAllRows()
        db.recurringRuleDao().archiveInvestments(System.currentTimeMillis())
    }

    // Los avisos pueden tener ya la transacción de Room. Esperar aquí al bloqueo de modo invertiría el orden.
    internal suspend fun saveMovement(value: SyncMovimientoEntity, old: SyncMovimientoEntity?) = db.withTransaction {
        check(settings.settings.first().localOnly) { "Las inversiones locales requieren cerrar sesión." }
        product(value.productoId)
        val current = dao.movimiento(value.id)
        if (old == null && current != null) return@withTransaction
        require(old == null || current?.perfilId == LOCAL_PROFILE && current.deletedAt == null) {
            "Esta operación ya no existe"
        }
        dao.upsertMovimiento(value)
    }

    internal suspend fun <T> write(block: suspend () -> T): T = settings.investmentModeLock.withLock {
        check(settings.settings.first().localOnly) { "Las inversiones locales requieren cerrar sesión." }
        db.withTransaction { block() }
    }

    private suspend fun product(id: String) = requireNotNull(
        dao.producto(id)?.takeIf { it.perfilId == LOCAL_PROFILE && it.deletedAt == null },
    ) { "Ese producto ya no existe." }

    suspend fun saveProduct(id: String? = null, product: LocalProduct): String = write {
        val old = id?.let { this.product(it) }
        val row = LocalInvestmentRules.product(product, old, now())
        if (old != null && (old.fuente != row.fuente || old.codigo != row.codigo || old.moneda != row.moneda)) {
            dao.deleteProductPrices(listOf(old.id))
        }
        dao.upsertProducto(row)
        row.id
    }

    suspend fun deleteProduct(id: String) = write {
        val at = now()
        dao.upsertProducto(product(id).copy(deletedAt = at, updatedAt = at))
        dao.markProductMovementsDeleted(LOCAL_PROFILE, id, at)
        dao.deleteProductValuations(LOCAL_PROFILE, id)
        dao.deleteProductPrices(listOf(id))
    }

    suspend fun saveValuation(
        id: String? = null, productId: String, date: LocalDate, valueMinor: Long, contributedMinor: Long? = null,
    ): String = write {
        product(productId)
        LocalInvestmentRules.valuation(date, valueMinor, contributedMinor, today())
        require(id == null || dao.hasValuation(LOCAL_PROFILE, id)) { "Ese valor ya no existe." }
        val existing = dao.valuationOn(LOCAL_PROFILE, productId, date.toString())
        val key = id ?: existing ?: UUID.randomUUID().toString()
        if (existing != null && existing != key) dao.deleteValoracion(existing)
        dao.upsertValoracion(SyncValoracionEntity(key, LOCAL_PROFILE, productId, date.toString(), valueMinor, contributedMinor))
        key
    }

    suspend fun deleteValuation(id: String) = write {
        require(dao.hasValuation(LOCAL_PROFILE, id)) { "Ese valor ya no existe." }
        dao.deleteValoracion(id)
    }
}
