package com.mipatrimonio.app.data.sync

import androidx.room.withTransaction
import com.mipatrimonio.app.R
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.db.SyncMovimientoEntity
import com.mipatrimonio.app.data.db.SyncProductoEntity
import com.mipatrimonio.app.data.db.SyncValoracionEntity
import com.mipatrimonio.app.data.prices.ProductCandidate
import com.mipatrimonio.app.data.repository.Settings
import com.mipatrimonio.app.data.repository.SettingsRepository
import com.mipatrimonio.app.domain.calc.motor.esMonetario
import com.mipatrimonio.app.domain.model.MoneyMath
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

const val LOCAL_PROFILE = "local"

// La web usa «importacion» y esta marca para reconstruir una operación que no tenía campo «origen».
internal const val ABSENT_ORIGIN = """{"__rumbo_ausentes":["origen"]}"""

/** MyInvestor necesita la importación completa para mantener juntos los lotes. */
internal fun SyncMovimientoEntity.canDeleteFromPortfolio() =
    (perfilId == LOCAL_PROFILE || tipo == "traspaso" || tipo == "ajuste") &&
        !(tipo == "traspaso" && (origen == "myinvestor" ||
            (origen == "importacion" && extra == null) || extra?.let { JSONObject(it).optString("origen") } == "myinvestor"))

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
    val slot: Int? = null,
    val expoComo: String? = null,
    val papel: String? = null,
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
        text("slot")?.toIntOrNull(), text("expoComo"), text("papel"),
    )
}

class PortfolioEditor internal constructor(
    private val db: AppDatabase,
    private val settings: SettingsRepository,
    internal val today: () -> LocalDate,
    private val now: () -> String,
    private val clock: () -> Long = System::currentTimeMillis,
    private val receiveBeforeEdit: suspend () -> Unit = {},
    private val onEdited: suspend (Boolean) -> Unit = {},
) {
    private val dao = db.syncDao()
    val goals = PortfolioGoals(this, dao, now)
    val accountMoves = PortfolioAccountMoves(this, dao, now, db.accountDao(), today)
    val valuations: Flow<List<SyncValoracionEntity>> = settings.settings.flatMapLatest {
        it.investmentProfile?.let(dao::observeValoraciones) ?: flowOf(emptyList())
    }

    internal val operationData = settings.settings.flatMapLatest { config ->
        val profile = config.investmentProfile
        if (!config.canEditPortfolio || profile == null) flowOf(null)
        else combine(dao.observeProductos(profile), dao.observePrecios(), dao.observeCierres(),
            dao.observeMovimientos(profile)) { products, prices, closes, movements ->
            PortfolioMarket(products, prices, closes) to movements
        }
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

    // La subida ya tiene el bloqueo de modo y hace la sincronización al terminar.
    internal suspend fun deleteAllRows() = edit(Edit(profile())) {
        queueUploadedSettings(dao, now())
        clearLocalRows()
    }

    private suspend fun clearLocalRows() {
        val profiles = listOf(LOCAL_PROFILE)
        dao.deleteMovimientosOf(profiles)
        dao.deleteValoracionesOf(profiles)
        dao.deleteProductosOf(profiles)
        dao.deleteAttempt(LOCAL_PROFILE)
        dao.deleteAjustes(LOCAL_PROFILE)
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
        dao.forceDeleteProductPrices(dao.productosForBackup(LOCAL_PROFILE).map { it.id })
        clearLocalRows()
        db.recurringRuleDao().archiveInvestments(System.currentTimeMillis())
    }

    // Las operaciones no pasan por [edit]: también se anotan en la versión lite y desde los avisos, que pueden tener ya
    // la transacción de Room. Esperar aquí al bloqueo de modo invertiría el orden.
    internal suspend fun saveMovement(value: SyncMovimientoEntity, old: SyncMovimientoEntity?) = db.withTransaction {
        check(settings.settings.first().localOnly) { "Las inversiones locales requieren cerrar sesión." }
        product(LOCAL_PROFILE, value.productoId)
        val current = dao.movimiento(value.id)
        if (old == null && current != null) return@withTransaction
        require(old == null || current?.perfilId == LOCAL_PROFILE && current.deletedAt == null) {
            "Esta operación ya no existe"
        }
        val corrected = value.tipo == "compra" && old != null &&
            old.unidades.toBigDecimal().compareTo(value.unidades.toBigDecimal()) != 0
        val extra = value.extra
        if (corrected && extra != null) {
            val fields = CloudCipher.parseJson(extra) as JSONObject
            fields.removeEstimatedUnits()
            dao.upsertMovimiento(value.copy(extra = CloudCipher.json(fields)))
        } else {
            dao.upsertMovimiento(value)
        }
    }

    internal suspend fun <T> write(block: suspend () -> T): T = settings.investmentModeLock.withLock {
        check(settings.settings.first().localOnly) { "Las inversiones locales requieren cerrar sesión." }
        db.withTransaction { block() }
    }

    internal suspend fun isLocal() = settings.settings.first().localOnly

    internal suspend fun profile() = settings.settings.first().requireProfile()

    internal suspend fun liveMovements() =
        dao.movimientosOf(profile()).mapNotNullTo(mutableSetOf()) { row -> row.id.takeIf { row.deletedAt == null } }

    /** La próxima sincronización vuelve a pedir todas las operaciones a la nube. */
    internal suspend fun forgetReceivedMovements() = dao.deleteCursor("movimientos")

    private fun Settings.requireProfile() = requireNotNull(investmentProfile) {
        "Falta el perfil de la cuenta. Puedes cerrar sesión para usar la cartera local."
    }

    private suspend fun editableProfile(): String {
        val config = settings.settings.first()
        check(config.canEditPortfolio) { "La versión lite no permite este cambio." }
        return config.requireProfile()
    }

    /** Lee de una vez la cartera que se va a cambiar con [edit]. */
    internal suspend fun <T> read(block: suspend (profile: String) -> T): T = settings.investmentModeLock.withLock {
        val profile = editableProfile()
        db.withTransaction { block(profile) }
    }

    internal suspend fun <T> edit(block: suspend Edit.() -> T): T = settings.investmentModeLock.withLock {
        val change = Edit(editableProfile())
        edit(change, block).also {
            if (change.profile != LOCAL_PROFILE) onEdited(change.accountTouched)
        }
    }

    private suspend fun <T> edit(change: Edit, block: suspend Edit.() -> T): T = db.withTransaction {
        if (change.profile != LOCAL_PROFILE) {
            dao.markEdited(change.profile)
            dao.ensureBase(change.profile)
        }
        change.block()
    }

    private suspend fun product(profile: String, id: String): SyncProductoEntity {
        val row = dao.producto(id)
        check(row == null || row.perfilId == profile) { "Ha cambiado la cartera." }
        return requireNotNull(row?.takeIf { it.deletedAt == null }) { "Ese producto ya no existe." }
    }

    internal inner class Edit(val profile: String) {
        suspend fun queue(table: String, id: String, fields: JSONObject) {
            if (profile == LOCAL_PROFILE) return
            fields.put("perfil_id", profile)
            if (table != "ajustes_cartera") fields.put("id", id)
            dao.replaceOutbox(table, id, CloudCipher.queueJson(fields), clock())
        }

        var accountTouched = false
            private set

        suspend fun storeProduct(row: SyncProductoEntity) {
            if (profile == LOCAL_PROFILE) return dao.upsertProducto(row)
            val old = dao.producto(row.id)
            val extra = CloudCipher.parseJson(row.extra ?: "{}") as JSONObject
            // Un alta pendiente o una edición de la versión anterior siguen viajando completas.
            val changes = old?.let {
                val pending = dao.outboxFor("productos").firstOrNull { it.filaId == row.id }
                if (pending == null) JSONObject()
                else (CloudCipher.parseJson(pending.json) as JSONObject).optJSONObject(EXTRA_CHANGES)
            }
            changes?.recordChanges(CloudCipher.parseJson(old?.extra ?: "{}") as JSONObject, extra)
            dao.upsertProducto(row)
            queue("productos", row.id, JSONObject().put("nombre", row.nombre).put("tipo", row.tipo)
                .put("corto", row.corto ?: JSONObject.NULL).put("fuente", row.fuente ?: JSONObject.NULL)
                .put("codigo", row.codigo ?: JSONObject.NULL).put("moneda", row.moneda)
                .put("identificador", row.identificador ?: JSONObject.NULL)
                .put("extra", extra).put(EXTRA_CHANGES, changes))
        }

        suspend fun storeValuation(row: SyncValoracionEntity) {
            dao.upsertValoracion(row)
            queue("valoraciones", row.id, JSONObject().put("deleted_at", JSONObject.NULL).put("producto_id", row.productoId)
                .put("fecha", row.fecha).put("valor", row.valorMinor.amount()).put("aportado", row.aportadoMinor.amount()))
        }

        /**
         * La nube asigna la hora de alta. Al editar una fila ya enviada conserva también su extra.
         * [revive]: lo anotado es nuevo aunque ocupe una fila que ya existía, así que vale también si se borró en la web.
         */
        suspend fun addMovement(row: SyncMovimientoEntity, editing: Boolean = false, revive: Boolean = false) {
            if (profile == LOCAL_PROFILE) return dao.upsertMovimiento(row)
            val fields = row.uploadRow(profile)
            dao.replaceMovimiento(fields.toSyncMovement(row.updatedAt).copy(creadoAt = if (editing) row.creadoAt else null))
            if (editing && row.creadoAt != null) fields.remove("extra")
            // Este envío sustituye al pendiente: si aquel reactivaba la fila, este también.
            val reviving = revive || dao.latestMovementPayload(row.id)?.let(::JSONObject)
                ?.run { has("deleted_at") && isNull("deleted_at") } == true
            if (reviving) fields.put("deleted_at", JSONObject.NULL)
            queue("movimientos", row.id, fields)
            if (row.cuentaId != null) accountTouched = true
        }

        /**
         * Las unidades que le faltaban a una operación o que eran estimadas. Sin `extra` en el envío, la nube conserva el
         * suyo ([cloudExtra]); si traía las marcas de la estimación, viaja sin ellas.
         */
        suspend fun completeMovement(id: String, units: String, at: String, cloudExtra: JSONObject?) {
            val row = checkNotNull(dao.movimiento(id)).copy(unidades = units, updatedAt = at)
            if (profile == LOCAL_PROFILE) return dao.upsertMovimiento(row)
            dao.replaceMovimiento(row)
            val estimated = cloudExtra?.removeEstimatedUnits() == true
            queue("movimientos", id, row.uploadRow(profile).apply { if (estimated) put("extra", cloudExtra) else remove("extra") })
        }

        suspend fun retireMovement(row: SyncMovimientoEntity, at: String) {
            require(row.perfilId == profile && row.deletedAt == null) { "Esta operación ya no existe." }
            if (row.cuentaId != null) accountTouched = true
            val deleted = row.copy(deletedAt = at, updatedAt = at)
            if (profile == LOCAL_PROFILE) dao.upsertMovimiento(deleted) else dao.replaceMovimiento(deleted)
            queue("movimientos", row.id, JSONObject().put("deleted_at", at))
        }

        /** Una operación que sustituye el archivo que se importa. */
        suspend fun dropMovement(id: String, at: String) {
            if (profile == LOCAL_PROFILE) dao.deleteMovement(id) else retireMovement(checkNotNull(dao.movimiento(id)), at)
        }

        suspend fun retireValuation(id: String, at: String) {
            dao.deleteValoracion(id)
            queue("valoraciones", id, JSONObject().put("deleted_at", at))
        }
    }

    /** La nube devuelve las unidades con todos sus decimales («2.0000000000»): no es un cambio. */
    private fun SyncMovimientoEntity.sameAs(other: SyncMovimientoEntity): Boolean {
        fun SyncMovimientoEntity.plain() = copy(
            unidades = unidades.toBigDecimal().stripTrailingZeros().toPlainString(),
            unidadesDestino = unidadesDestino?.toBigDecimal()?.stripTrailingZeros()?.toPlainString(),
            updatedAt = "", creadoAt = null,
        )
        return plain() == other.plain()
    }

    internal suspend fun reviewPeriodic(
        request: PeriodicRequest, refresh: suspend (LocalDate) -> Unit = {},
    ): PeriodicPlan {
        if (profile() != LOCAL_PROFILE) receiveBeforeEdit()
        request.amountMinor()
        val since = request.periodicDates(today()).first().minusDays(15)
        read { profile ->
            val market = periodicMarket(profile, request.productId)
            if (market.products.single().market && market.closes.none { it.fecha <= since.toString() } &&
                market.prices.none { it.fecha <= since.toString() }) null
            else planFor(profile, request, market)
        }?.let { return it }
        // La descarga necesita su propia transacción y puede dejar cierres útiles aunque falle el envío.
        try {
            refresh(since)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Si sigue sin haber precios, el plan devuelve el aviso del producto.
        }
        return read { planFor(it, request, periodicMarket(it, request.productId)) }
    }

    private suspend fun periodicMarket(profile: String, id: String): PortfolioMarket {
        val product = dao.producto(id)?.takeIf { it.perfilId == profile && InvestmentMovementRules.canBuyPeriodically(it) }
            ?: throw PeriodicError(R.string.periodic_invalid_product)
        if (!product.market) return PortfolioMarket(listOf(product), emptyList(), emptyList())
        return PortfolioMarket(listOf(product), dao.allPrecios().filter { it.productoId == id },
            dao.observeCierres().first().filter { it.productoId == id })
    }

    private suspend fun planFor(profile: String, request: PeriodicRequest, market: PortfolioMarket) =
        periodicPlan(request, market.products.single(), dao.movimientosOf(profile), market, today())

    internal suspend fun createPeriodic(request: PeriodicRequest): PeriodicPlan {
        if (profile() != LOCAL_PROFILE) receiveBeforeEdit()
        // Sin compras nuevas no se marca la cartera como editada.
        val previous = read { planFor(it, request, periodicMarket(it, request.productId)) }
        if (previous.newCount == 0) return previous
        return edit {
            val plan = planFor(profile, request, periodicMarket(profile, request.productId))
            if (plan.newCount == 0) return@edit plan
            val account = request.accountId?.let { id ->
                val available = db.accountDao().getAllForBackup().any {
                    it.id == id && it.deletedAt == null && !it.archived && it.currency == "EUR"
                }
                if (!available) throw PeriodicError(R.string.periodic_missing_account)
                SyncRepository.accountIdToRemoteId(id)
            }
            val at = now()
            for (row in plan.newMovements(profile, at)) addMovement(row.copy(cuentaId = account))
            savePurchase(dao, at, plan.purchaseRule())
            plan
        }
    }

    private suspend fun saveOperation(
        original: SyncMovimientoEntity?, type: String, productId: String, date: LocalDate,
        fill: suspend Edit.(SyncMovimientoEntity, List<SyncMovimientoEntity>, String?) -> SyncMovimientoEntity,
    ): SyncMovimientoEntity {
        if ((original != null || type == "ajuste") && profile() != LOCAL_PROFILE) receiveBeforeEdit()
        return edit {
            val movements = dao.movimientosOf(profile)
            val old = when {
                original != null -> {
                    val current = requireNotNull(movements.firstOrNull { it.id == original.id && it.deletedAt == null }) {
                        "Esa operación ya no existe."
                    }
                    require(current.sameAs(original)) {
                        "Esta operación ha cambiado. Vuelve a abrirla."
                    }
                    require(current.tipo == type && current.canDeleteFromPortfolio()) { "Esa operación ya no existe." }
                    current
                }
                type == "ajuste" -> InvestmentMovementRules.lastAdjustment(productId, date, movements)
                else -> null
            }
            val row = SyncMovimientoEntity(
                id = old?.id ?: UUID.randomUUID().toString(), perfilId = profile, productoId = productId,
                fecha = date.toEpochDay(), tipo = type, unidades = "0", importeMinor = 0L,
                comisionMinor = null, cuentaId = null, origen = old?.origen ?: "importacion",
                nota = null, deletedAt = null, updatedAt = now(), creadoAt = old?.creadoAt,
                extra = old?.extra ?: ABSENT_ORIGIN,
            )
            val saved = fill(row, movements, old?.id)
            addMovement(saved, editing = old != null, revive = original == null && old != null)
            saved
        }
    }

    internal suspend fun saveTransfer(
        productId: String, destinationId: String, date: LocalDate, amountMinor: Long,
        units: BigDecimal?, destinationUnits: BigDecimal?, total: Boolean, note: String,
        original: SyncMovimientoEntity? = null,
    ): String = saveOperation(original, "traspaso", productId, date) { row, movements, editingId ->
        val values = InvestmentMovementRules.validateTransfer(
            product(profile, productId), product(profile, destinationId), date, amountMinor,
            units, destinationUnits, total, movements, today(), editingId,
        )
        row.copy(
            unidades = MoneyMath.toInput(values.units), importeMinor = amountMinor, nota = note.trim().ifEmpty { null },
            destinoId = destinationId, unidadesDestino = MoneyMath.toInput(values.destinationUnits),
            total = "true".takeIf { values.total },
        )
    }.id

    internal suspend fun saveAdjustment(
        productId: String, date: LocalDate, units: BigDecimal?, note: String, original: SyncMovimientoEntity? = null,
    ): String = saveOperation(original, "ajuste", productId, date) { row, movements, editingId ->
        val values = InvestmentMovementRules.validateAdjustment(
            product(profile, productId), date, units, note, movements, today(), editingId,
        )
        row.copy(unidades = MoneyMath.toInput(values.units), nota = values.note)
    }.id

    suspend fun saveProduct(id: String? = null, product: LocalProduct): String = edit {
        val old = id?.let { this@PortfolioEditor.product(profile, it) }
        val input = if (old == null && product.slot == null) {
            product.copy(slot = LocalInvestmentRules.leastUsedSlot(dao.productosForBackup(profile)))
        } else product
        val row = LocalInvestmentRules.product(input, old, now()).copy(perfilId = profile)
        if (old != null && (old.fuente != row.fuente || old.codigo != row.codigo || old.moneda != row.moneda)) {
            dao.forceDeleteProductPrices(listOf(old.id))
        }
        storeProduct(row)
        row.id
    }

    suspend fun deleteProduct(id: String) = edit {
        val at = now()
        dao.upsertProducto(product(profile, id).copy(deletedAt = at, updatedAt = at))
        queue("productos", id, JSONObject().put("deleted_at", at))
        removeFromComparison(dao, at, id)
        dao.movimientosOf(profile).filter { it.deletedAt == null && (it.productoId == id || it.destinoId == id) }
            .forEach { retireMovement(it, at) }
        dao.valoracionesForBackup(profile).filter { it.productoId == id }.forEach { retireValuation(it.id, at) }
        dao.forceDeleteProductPrices(listOf(id))
    }

    internal suspend fun deleteMovement(id: String) = edit {
        val row = requireNotNull(dao.movimiento(id)?.takeIf { it.canDeleteFromPortfolio() })
        product(profile, row.productoId)
        retireMovement(row, now())
    }

    internal suspend fun saveReturn(productId: String, month: String, percentage: String, total: String) = edit {
        val row = product(profile, productId)
        val period = row.returnMonth(month)
        val values = dao.valoracionesForBackup(profile).filter { it.productoId == productId }
        val result = MonthlyReturnRules(row, dao.movimientosOf(profile), values, today())
            .evaluate(period, percentage, total)
        result.error?.let { throw IllegalArgumentException(it) }
        val date = period.atEndOfMonth().toString()
        val id = values.firstOrNull { it.fecha == date }?.id ?: UUID.randomUUID().toString()
        val at = now()
        storeProduct(row.withReturn(period, requireNotNull(result.rate), at))
        storeValuation(SyncValoracionEntity(id, profile, productId, date, requireNotNull(result.total)))
        result.replaced.filterNot { it.id == id }.forEach { retireValuation(it.id, at) }
    }

    internal suspend fun deleteReturn(productId: String, month: String) = edit {
        val row = product(profile, productId)
        val period = row.returnMonth(month)
        val date = period.atEndOfMonth()
        val id = dao.valuationOn(profile, productId, date.toString())
        require(id != null || period in row.monthlyReturns()) { "Ese rendimiento ya no existe." }
        val at = now()
        storeProduct(row.withReturn(period, null, at))
        if (id != null) retireValuation(id, at)
    }

    private fun SyncProductoEntity.withReturn(month: YearMonth, rate: BigDecimal?, at: String): SyncProductoEntity {
        val fields = CloudCipher.parseJson(extra ?: "{}") as JSONObject
        val rates = fields.optJSONObject("rendimientos") ?: JSONObject()
        if (rate == null) rates.remove(month.toString()) else rates.put(month.toString(), rate)
        val saved = JSONObject()
        rates.keys().asSequence().sorted().forEach { key -> saved.put(key, rates.get(key)) }
        fields.put("rendimientos", saved)
        return copy(extra = CloudCipher.json(fields), updatedAt = at)
    }

    suspend fun saveValuation(
        id: String? = null, productId: String, date: LocalDate, valueMinor: Long, contributedMinor: Long? = null,
    ): String = edit {
        product(profile, productId)
        LocalInvestmentRules.valuation(date, valueMinor, contributedMinor, today())
        require(id == null || dao.valuation(id)?.let { it.perfilId == profile && it.productoId == productId } == true) {
            "Ese valor ya no existe."
        }
        val existing = dao.valuationOn(profile, productId, date.toString())
        val key = id ?: existing ?: UUID.randomUUID().toString()
        if (existing != null && existing != key) retireValuation(existing, now())
        storeValuation(SyncValoracionEntity(key, profile, productId, date.toString(), valueMinor, contributedMinor))
        key
    }

    /** El valor pasa a la fila que ya tiene la nube ese día. Va dentro de la transacción del envío, en cualquier modo. */
    internal suspend fun adoptValuationId(value: SyncValoracionEntity, remote: String, fields: JSONObject) {
        val edit = Edit(value.perfilId)
        edit.retireValuation(value.id, now())
        dao.upsertValoracion(value.copy(id = remote))
        edit.queue("valoraciones", remote, fields)
    }

    suspend fun deleteValuation(id: String) = edit {
        val row = requireNotNull(dao.valuation(id)?.takeIf { it.perfilId == profile }) { "Ese valor ya no existe." }
        product(profile, row.productoId)
        retireValuation(id, now())
    }
}
