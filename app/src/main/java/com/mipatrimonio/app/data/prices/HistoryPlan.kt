package com.mipatrimonio.app.data.prices

import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.db.SyncHistoricoEntity
import com.mipatrimonio.app.data.db.SyncProductoEntity
import com.mipatrimonio.app.data.sync.market
import com.mipatrimonio.app.domain.calc.motor.REFERENCIAS
import com.mipatrimonio.app.domain.calc.motor.claseDeTipo
import java.time.LocalDate
import org.json.JSONObject

internal const val DOWNLOAD_DAYS = 30L
private const val CLOSE_MARGIN_DAYS = 7L

internal class HistoryPlan {
    val currencies = mutableSetOf<String>()
    val references = mutableSetOf<SeriesKey>()
    val requests = mutableMapOf<SyncHistoricoEntity, Set<SeriesKey>>()
    val days = mutableMapOf<SeriesKey, Long>()
    val firstOperations = mutableMapOf<String, LocalDate>()
    /** Índices de la comparación y cambios de las cuentas: sin ellos faltarían cifras. */
    val required = mutableSetOf<SeriesKey>()
}

internal data class ProductHistory(val id: String, val since: LocalDate)

internal suspend fun AppDatabase.historyPlan(
    profile: String, products: List<MarketProduct>, today: LocalDate, extra: ProductHistory? = null,
): HistoryPlan {
    val plan = HistoryPlan()
    val dao = syncDao()
    val marks = dao.historico().associate { it.clave to LocalDate.parse(it.desde) }
    val stored = (dao.lastCloses() + dao.lastSeries()).associate { it.clave to LocalDate.parse(it.fecha) }
    val recent = today.minusDays(DOWNLOAD_DAYS)
    val operations = dao.movimientosOf(profile).filter { it.deletedAt == null }
    for (op in operations) {
        val date = LocalDate.ofEpochDay(op.fecha)
        for (id in listOfNotNull(op.productoId, op.destinoId)) {
            plan.firstOperations[id] = minOf(plan.firstOperations[id] ?: date, date)
        }
    }
    val starts = plan.firstOperations.mapValues { it.value.minusDays(15) }
    val year = today.minusDays(400)
    var earliest = minOf(year, starts.values.minOrNull() ?: year)
    fun request(key: String, date: LocalDate, dependencies: Set<SeriesKey>) {
        val covered = marks[key]?.let { it <= date } == true
        if (!covered) plan.requests[SyncHistoricoEntity(key, date.toString())] = dependencies
        // Tras un tiempo sin actualizar se pide desde lo último guardado, para no dejar un hueco.
        val from = if (covered) minOf(recent, stored[key] ?: date) else date
        for (series in dependencies) {
            plan.days[series] = maxOf(plan.days[series] ?: DOWNLOAD_DAYS, today.toEpochDay() - from.toEpochDay())
        }
    }
    val currencyStarts = mutableMapOf<String, LocalDate>()
    for (product in products) {
        val currencies = listOfNotNull(product.currency, product.backupCurrency.takeIf { product.backup != null })
            .map(::normalizedCurrency).filter { it != "EUR" }
        plan.currencies += currencies
        val keys = product.series()
        var start = minOf(year, starts[product.id] ?: year)
        if (extra != null && product.id == extra.id) {
            start = minOf(start, extra.since)
            for (currency in currencies) currencyStarts[fxKey(currency).code] = start
        }
        request("p:${product.id}", start,
            setOfNotNull(keys.principal, keys.backup) + currencies.map(::fxKey))
        for (alternative in keys.alternatives) {
            plan.days[keys.principal]?.let { plan.days[alternative] = it }
        }
    }
    for (account in accountDao().getAllForBackup()) {
        if (account.archived || account.deletedAt != null || account.currency == "EUR") continue
        plan.currencies += normalizedCurrency(account.currency)
        plan.required += fxKey(normalizedCurrency(account.currency))
        dao.firstBalanceDay(account.id, account.useInApp)?.let { earliest = minOf(earliest, LocalDate.ofEpochDay(it)) }
    }
    if (operations.isNotEmpty()) {
        REFERENCIAS.mapTo(plan.references) { SeriesKey(PriceSource.YAHOO, it) }
    }
    plan.required += plan.references
    for (key in plan.references + plan.currencies.map(::fxKey)) {
        request("s:${key.code}", minOf(earliest, currencyStarts[key.code] ?: earliest), setOf(key))
    }
    return plan
}

internal fun HistoryPlan.pending(settings: ProviderSettings) =
    requests.filterValues { keys -> keys.all { settings.usable(it.source.provider) } }

private fun attemptKey(request: SyncHistoricoEntity, series: Set<SeriesKey>) =
    "${request.clave} ${series.map { "${it.source.id}:${it.code}" }.sorted()}"

/** Desde cuándo se ha pedido cada cosa. */
internal fun Map<SyncHistoricoEntity, Set<SeriesKey>>.attempts() =
    entries.associate { (request, series) -> attemptKey(request, series) to request.desde }

/**
 * Lo pedido que no llegó, para saber si ya se ha intentado hoy y si basta con lo guardado. La primera línea es el día, o
 * nada si algo no llegó a contestar y hay que insistir; en cada una de las demás, desde cuándo se pidió.
 */
internal fun Map<String, String>.attemptMark(day: LocalDate?): String =
    (listOf(day?.toString().orEmpty()) + entries.sortedBy { it.key }.map { "${it.value} ${it.key}" }).joinToString("\n")

internal fun readAttempts(mark: String?): Map<String, String> =
    mark?.lines().orEmpty().drop(1).associate { it.substringAfter(' ') to it.substringBefore(' ') }

/**
 * Lo que falta para que el cálculo propio no pierda cifras: cierres hasta la primera operación de cada producto, los
 * índices y los cambios de las cuentas. Si un proveedor rechaza las consultas vale lo que hayan dado los demás.
 * Con [onlyUnasked], solo lo que aún no se ha pedido: hay historiales que ningún proveedor da enteros.
 */
internal suspend fun AppDatabase.missingHistory(
    perfilId: String, today: LocalDate, firstCloses: Map<String, LocalDate>, series: Set<String>,
    onlyUnasked: Boolean = false,
): List<String> {
    val dao = syncDao()
    val catalog = dao.productosForBackup(perfilId).filter { it.deletedAt == null && it.market }
    val plan = historyPlan(perfilId, catalog.mapNotNull { it.asMarketProduct() }, today)
    val attempts = readAttempts(dao.intento(perfilId))
    val unasked = plan.requests.filter { (request, keys) ->
        attempts[attemptKey(request, keys)]?.let { it <= request.desde } != true
    }.keys.mapTo(mutableSetOf()) { it.clave }
    val products = catalog.map { it.id }.filter { id ->
        val first = plan.firstOperations[id] ?: return@filter false
        "p:$id" in unasked || !onlyUnasked && firstCloses[id]?.let { it <= first.plusDays(CLOSE_MARGIN_DAYS) } != true
    }
    return products + plan.required.map { it.code }.filter { "s:$it" in unasked || !onlyUnasked && it !in series }
}

internal suspend fun AppDatabase.marketProducts(profile: String) = syncDao().productosForBackup(profile)
    .filter { it.deletedAt == null }
    .mapNotNull { it.asMarketProduct() }

private fun SyncProductoEntity.asMarketProduct() =
    marketProduct(id, tipo, fuente.orEmpty(), codigo.orEmpty(), moneda, extra?.let(::JSONObject))

internal fun marketProduct(
    id: String, rawType: String, rawSource: String, code: String, currency: String, extra: JSONObject?,
): MarketProduct? {
    val source = PriceSource.entries.firstOrNull { it.id == rawSource.lowercase() } ?: return null
    if (code.isBlank()) return null
    val type = rawType.trim().lowercase()
    return MarketProduct(
        id = id, source = source, code = code, type = type,
        currency = source.fixedCurrency ?: currency.ifBlank { "EUR" },
        backup = extra?.textOrEmpty("respaldo")?.takeIf { it.isNotBlank() },
        backupCurrency = extra?.textOrEmpty("respaldoMoneda")?.ifBlank { "EUR" } ?: "EUR",
        productClass = if (extra?.has("clase") == true && !extra.isNull("clase"))
            extra.textOrEmpty("clase").trim().ifEmpty { "Otros" }
        else claseDeTipo(type),
    )
}

internal fun JSONObject.textOrEmpty(key: String) = if (isNull(key)) "" else optString(key)
