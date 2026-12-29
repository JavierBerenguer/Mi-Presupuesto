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
}

internal suspend fun AppDatabase.historyPlan(profile: String, products: List<MarketProduct>, today: LocalDate): HistoryPlan {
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
    for (product in products) {
        val currencies = listOfNotNull(product.currency, product.backupCurrency.takeIf { product.backup != null })
            .map(::normalizedCurrency).filter { it != "EUR" }
        plan.currencies += currencies
        val keys = product.series()
        request("p:${product.id}", minOf(year, starts[product.id] ?: year),
            setOfNotNull(keys.principal, keys.backup) + currencies.map(::fxKey))
        for (alternative in keys.alternatives) {
            plan.days[keys.principal]?.let { plan.days[alternative] = it }
        }
    }
    for (account in accountDao().getAllForBackup()) {
        if (account.archived || account.deletedAt != null || account.currency == "EUR") continue
        plan.currencies += normalizedCurrency(account.currency)
        dao.firstBalanceDay(account.id, account.useInApp)?.let { earliest = minOf(earliest, LocalDate.ofEpochDay(it)) }
    }
    if (operations.isNotEmpty()) {
        REFERENCIAS.mapTo(plan.references) { SeriesKey(PriceSource.YAHOO, it) }
    }
    for (key in plan.references + plan.currencies.map(::fxKey)) request("s:${key.code}", earliest, setOf(key))
    return plan
}

internal fun HistoryPlan.pending(settings: ProviderSettings) =
    requests.filterValues { keys -> keys.all { settings.usable(it.source.provider) } }

private fun Map.Entry<SyncHistoricoEntity, Set<SeriesKey>>.request() = "${key.clave} ${value.sortedBy { it.toString() }}"

/** El día del intento y, en cada línea, desde cuándo se pidió algo que no llegó. */
internal fun Map<SyncHistoricoEntity, Set<SeriesKey>>.attemptMark(today: LocalDate): String =
    (listOf(today.toString()) + entries.sortedBy { it.key.clave }.map { "${it.key.desde} ${it.request()}" }).joinToString("\n")

/**
 * Si con lo guardado ya se puede calcular la cartera. Cuando un proveedor rechaza las consultas vale lo que hayan dado
 * los demás, siempre que llegue hasta la primera operación: si no, faltarían años de evolución.
 */
internal suspend fun AppDatabase.historyReady(perfilId: String, today: LocalDate): Boolean {
    val dao = syncDao()
    val catalog = dao.productosForBackup(perfilId).filter { it.deletedAt == null && it.market }
    val market = catalog.map { it.asMarketProduct() ?: return false }
    val plan = historyPlan(perfilId, market, today)
    val products = plan.requests.filterKeys { it.clave.startsWith("p:") }
    if (products.isEmpty()) return true
    val attempts = dao.intento(perfilId)?.lines()?.drop(1)
        ?.associate { it.substringAfter(' ') to it.substringBefore(' ') } ?: return false
    val firstCloses = dao.firstCloses().associate { it.clave to LocalDate.parse(it.fecha) }
    return products.all { entry ->
        val id = entry.key.clave.removePrefix("p:")
        val close = firstCloses[id] ?: return@all false
        attempts[entry.request()]?.let { it <= entry.key.desde } == true &&
            plan.firstOperations[id]?.let { close <= it.plusDays(CLOSE_MARGIN_DAYS) } != false
    }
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
