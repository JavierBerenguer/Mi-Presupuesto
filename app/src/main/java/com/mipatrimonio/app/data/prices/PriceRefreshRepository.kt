package com.mipatrimonio.app.data.prices

import androidx.room.withTransaction
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.db.SyncCierreEntity
import com.mipatrimonio.app.data.db.SyncHistoricoEntity
import com.mipatrimonio.app.data.db.SyncSerieEntity
import com.mipatrimonio.app.data.db.SyncPrecioEntity
import com.mipatrimonio.app.data.sync.CloudCipher
import com.mipatrimonio.app.data.sync.LOCAL_PROFILE
import com.mipatrimonio.app.data.sync.SyncAuthClient
import com.mipatrimonio.app.data.sync.SyncHttpRequest
import com.mipatrimonio.app.domain.calc.motor.REFERENCIAS
import com.mipatrimonio.app.domain.calc.motor.claseDeTipo
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

data class PriceRefreshResult(val failedProducts: Int = 0, val catalogUnavailable: Boolean = false)

class PriceRefreshRepository(
    private val authProvider: suspend () -> SyncAuthClient?,
    private val db: AppDatabase,
    private val providers: PriceProviderRepository,
    private val reserves: ReservePrices,
    private val market: MarketHttp = RestrictedMarketHttp(),
    private val now: () -> Instant = Instant::now,
    /** Fuera del hilo de la pantalla: leer años de cierres lleva su tiempo. */
    private val work: CoroutineContext = Dispatchers.Default,
) {
    private val localTurn = Mutex()
    private val exposures = ExposureRefresh(db, providers, market)

    /** Sin cuenta, descarga el historial que falta tras anotar una operación más antigua que lo guardado. */
    suspend fun completeHistory() = localTurn.withLock {
        if (!providers.localOnly()) return@withLock
        val settings = providers.load()
        val today = now().atZone(ZoneOffset.UTC).toLocalDate()
        val missing = historyPlan(localProducts(), today).requests
            .filterValues { keys -> keys.isNotEmpty() && keys.all { settings.usable(it.source.provider) } }.keys
        if (missing.isEmpty()) return@withLock
        // Lo que un proveedor no tiene no se vuelve a pedir en cada arranque: basta una vez al día.
        val attempt = SyncHistoricoEntity(ATTEMPT_MARK, "$today ${missing.map { it.toString() }.sorted().hashCode()}")
        if (attempt in db.syncDao().historico()) return@withLock
        // Sin red no cuenta como intento: se repite al volver a abrir la app.
        if (withContext(work) { download(client = null) }.answered) db.syncDao().upsertHistorico(listOf(attempt))
    }

    /** Sin cuenta, de una en una: dos a la vez pedirían el mismo historial dos veces. */
    suspend fun refresh(): PriceRefreshResult = withContext(work) {
        if (providers.localOnly()) localTurn.withLock { download(client = null) }.result
        else authProvider()?.let { download(it) }?.result ?: PriceRefreshResult()
    }

    /** [answered]: todos los proveedores han contestado y lo recibido está guardado. */
    private class Download(val result: PriceRefreshResult, val answered: Boolean)

    private suspend fun download(client: SyncAuthClient?): Download {
        val dao = db.syncDao()
        val clearGeneration = db.priceClearGeneration()
        val products = try {
            if (client == null) localProducts() else loadProducts(client)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) { return Download(PriceRefreshResult(catalogUnavailable = true), answered = false) }
        val settings = providers.load()
        val refreshTime = now()
        val today = refreshTime.atZone(ZoneOffset.UTC).toLocalDate()
        val history = if (client == null) historyPlan(products, today) else null
        val currencies = (products.flatMap { product ->
            listOf(product.currency, product.backupCurrency.takeIf { product.backup != null } ?: "EUR")
        } + history?.currencies.orEmpty()).map(::normalizedCurrency).filter { it != "EUR" }.distinct()
        val keys = products.flatMap { it.series().all }.toSet() +
            currencies.map(::fxKey) + history?.references.orEmpty()
        val responses = downloadSeries(keys.filterTo(mutableSetOf()) { settings.usable(it.source.provider) },
            refreshTime, settings, history?.days.orEmpty())
        val downloaded = responses.mapValues { it.value.orEmpty() }
        val completion = ReserveCompletion(reserves, settings, today, providers::report) { kind, ids, since ->
            if (client == null) localReferences(kind, ids, since) else client.lastShared(kind, ids, since)
        }
        val rates = completion.rates(currencies.associateWith { downloaded[fxKey(it)].orEmpty() })
        val quotes = completion.quotes(products.map { mainQuotes(it, downloaded, rates) })
        val uploadFrom = today.minusDays(UPLOAD_DAYS)
        val timestamp = refreshTime.atOffset(ZoneOffset.UTC).toString()
        val fxRows = rates.flatMap { (currency, values) -> values.filterKeys { it >= uploadFrom }.map { (date, rate) ->
            JSONObject().put("moneda", currency).put("fecha", date.toString()).put("tipo", rate)
                .put("editado_en", timestamp).put("editado_por", "movil")
        } }
        val built = buildPriceRows(quotes, rates, uploadFrom, timestamp)
        val from = today.minusDays(DOWNLOAD_DAYS)
        val closes = quotes.flatMap { (product, series) ->
            series.mapNotNull { quote ->
                if (quote.date > today || (client != null && quote.date < from)) return@mapNotNull null
                val value = euroValue(quote, rates) ?: return@mapNotNull null
                SyncCierreEntity(product.id, quote.date.toString(), value.toPlainString())
            }
        }
        var saved = false
        db.withTransaction {
            val valid = if (client == null) providers.localOnly() && localProducts() == products
            else !providers.localOnly() && authProvider() === client && client.hasSession()
            if (valid && db.priceClearGeneration() == clearGeneration) {
                saved = true
                val existing = dao.allPrecios().associateBy(SyncPrecioEntity::productoId)
                val newer = built.localPrices.filter { row ->
                    existing[row.productoId]?.fecha?.let { row.fecha >= it } ?: true
                }
                if (newer.isNotEmpty()) dao.upsertPrecios(newer)
                if (closes.isNotEmpty()) dao.upsertCierres(closes)
                if (client == null) {
                    if (history != null) {
                        val series = history.references.associate { it.code to downloaded[it].orEmpty() } +
                            rates.mapKeys { fxKey(it.key).code }
                        dao.upsertSeries(series.flatMap { (code, values) ->
                            values.filterKeys { it <= today }.map { (date, value) ->
                                SyncSerieEntity(code, date.toString(), value.toPlainString())
                            }
                        })
                        val previous = dao.historico().associate { it.clave to it.desde }
                        dao.upsertHistorico(history.requests.filter { (mark, dependencies) ->
                            dependencies.all { !responses[it].isNullOrEmpty() } &&
                                (previous[mark.clave]?.let { it > mark.desde } ?: true)
                        }.keys.toList())
                    }
                    return@withTransaction
                }
                val downloadedIds = products.mapTo(mutableSetOf(), MarketProduct::id)
                (existing.keys + dao.cierreIds()).filterNot(downloadedIds::contains)
                    .chunked(500).forEach {
                        dao.deletePrecios(it)
                        dao.deleteCierres(it)
                    }
            }
        }
        if (client == null) exposures.refresh(today)
        val uploader = client?.takeUnless { providers.localOnly() }
        val failedRates = if (uploader == null) emptySet() else {
            upload(uploader, "tipos_cambio", "user_id,moneda,fecha", fxRows).mapTo(mutableSetOf()) { it.getString("moneda") }
        }
        val failedCurrencies = currencies.filter { currency ->
            currency in failedRates || rates[currency].orEmpty().none { it.key >= uploadFrom }
        }
        val failedProducts = built.failedProducts.toMutableSet()
        failedProducts += built.quoteCurrencies.filterValues { it.any(failedCurrencies::contains) }.keys
        if (uploader != null) {
            failedProducts += upload(uploader, "precios", "user_id,producto_id,fecha", built.priceRows)
                .map { it.getString("producto_id") }
        }
        return Download(PriceRefreshResult(failedProducts.size), saved && responses.values.none { it == null })
    }

    private data class BuiltPrices(
        val priceRows: List<JSONObject>,
        val localPrices: List<SyncPrecioEntity>,
        val failedProducts: Set<String>,
        val quoteCurrencies: Map<String, Set<String>>,
    )

    /** Cierres del proveedor principal; sin la serie de comparación no se da por bueno ninguno. */
    private fun mainQuotes(
        product: MarketProduct, downloaded: Map<SeriesKey, Map<LocalDate, BigDecimal>>,
        rates: Map<String, Map<LocalDate, BigDecimal>>,
    ): ProductQuotes {
        val series = product.series()
        val mainValues = downloaded[series.principal].orEmpty()
        val principal = combineSeries(series.principal.source, mainValues, series.alternatives.map { it to downloaded[it].orEmpty() })
        val backup = series.backup?.let { downloaded[it] }.orEmpty()
        val missingComparisonRate = series.backup != null && (
            principal.any { (date, value) -> euroValue(normalizedQuote(date, value.price, product.currency, value.source), rates) == null } ||
                backup.any { (date, value) -> euroValue(normalizedQuote(date, value, product.backupCurrency, PriceSource.YAHOO.id), rates) == null }
            )
        if ((series.backup != null && backup.isEmpty()) || missingComparisonRate) {
            return ProductQuotes(product, emptyList(), unverified = principal.isNotEmpty())
        }
        return ProductQuotes(product, acceptedQuotes(principal, backup, product, rates))
    }

    private fun buildPriceRows(
        productQuotes: List<ProductQuotes>, rates: Map<String, Map<LocalDate, BigDecimal>>,
        uploadFrom: LocalDate, timestamp: String,
    ): BuiltPrices {
        val failed = mutableSetOf<String>()
        val localPrices = mutableListOf<SyncPrecioEntity>()
        val quoteCurrencies = mutableMapOf<String, Set<String>>()
        val rows = productQuotes.flatMap { (product, quotes) ->
            quotes.asReversed().firstNotNullOfOrNull { quote ->
                if (quote.date < uploadFrom) return@firstNotNullOfOrNull null
                euroValue(quote, rates)?.let { value -> quote to value }
            }?.let { (quote, value) ->
                localPrices += SyncPrecioEntity(product.id, quote.date.toString(), value.toPlainString(), product.productClass, timestamp)
            }
            if (quotes.none { it.date >= uploadFrom }) failed += product.id
            quoteCurrencies[product.id] = quotes.map { it.currency }.filter { it != "EUR" }.toSet()
            quotes.filter { it.date >= uploadFrom }.map { quote -> JSONObject().put("producto_id", product.id).put("fecha", quote.date.toString())
                .put("precio", quote.price).put("moneda", quote.currency).put("fuente", quote.source)
                .put("descargado_en", timestamp).put("editado_en", timestamp).put("editado_por", "movil") }
        }
        return BuiltPrices(rows, localPrices, failed, quoteCurrencies)
    }

    private class HistoryPlan {
        val currencies = mutableSetOf<String>()
        val references = mutableSetOf<SeriesKey>()
        val requests = mutableMapOf<SyncHistoricoEntity, Set<SeriesKey>>()
        val days = mutableMapOf<SeriesKey, Long>()
    }

    private suspend fun historyPlan(products: List<MarketProduct>, today: LocalDate): HistoryPlan {
        val plan = HistoryPlan()
        val dao = db.syncDao()
        val marks = dao.historico().filter { it.clave != ATTEMPT_MARK }.associate { it.clave to LocalDate.parse(it.desde) }
        val stored = (dao.lastCloses() + dao.lastSeries()).associate { it.clave to LocalDate.parse(it.fecha) }
        val recent = today.minusDays(DOWNLOAD_DAYS)
        val operations = dao.movimientosOf(LOCAL_PROFILE).filter { it.deletedAt == null }
        val starts = mutableMapOf<String, LocalDate>()
        for (op in operations) {
            val date = LocalDate.ofEpochDay(op.fecha).minusDays(15)
            for (id in listOfNotNull(op.productoId, op.destinoId)) starts[id] = minOf(starts[id] ?: date, date)
        }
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
        for (account in db.accountDao().getAllForBackup()) {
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

    private suspend fun downloadSeries(
        keys: Set<SeriesKey>, refreshTime: Instant, settings: ProviderSettings,
        days: Map<SeriesKey, Long>,
    ): Map<SeriesKey, Map<LocalDate, BigDecimal>?> = coroutineScope {
        val permits = Semaphore(MAX_DOWNLOADS)
        val jobs = keys.associateWith { key ->
            async {
                permits.withPermit {
                    val provider = key.source.provider
                    try {
                        val span = days[key] ?: DOWNLOAD_DAYS
                        market.series(key.source, key.code, refreshTime,
                            if (key.source == PriceSource.COINGECKO) minOf(365L, span) else span, settings[provider].secret)
                            .also { providers.report(provider, null) }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: ProviderException) {
                        // Que falte un producto no es un fallo del proveedor.
                        if (error.failure != ProviderFailure.NO_DATA) providers.report(provider, error.failure)
                        if (error.failure == ProviderFailure.NO_DATA) emptyMap() else null
                    } catch (_: Exception) { null }
                }
            }
        }
        withTimeoutOrNull(DOWNLOAD_TIMEOUT_MS) { jobs.values.awaitAll() }
        jobs.values.filterNot { it.isCompleted }.forEach { it.cancel() }
        val result = mutableMapOf<SeriesKey, Map<LocalDate, BigDecimal>?>()
        for ((key, job) in jobs) result[key] = if (job.isCancelled) null else job.await()
        result
    }

    private suspend fun localReferences(
        kind: ReserveKind, ids: Set<String>, since: LocalDate,
    ): Map<String, MarketQuote> {
        if (kind != ReserveKind.STOCK) return emptyMap()
        return db.syncDao().allPrecios().mapNotNull { row ->
            if (row.productoId !in ids) return@mapNotNull null
            val date = runCatching { LocalDate.parse(row.fecha) }.getOrNull() ?: return@mapNotNull null
            if (date < since) return@mapNotNull null
            val price = positiveDecimal(row.precioEur) ?: return@mapNotNull null
            row.productoId to MarketQuote(date, price, "EUR", "local")
        }.toMap()
    }

    private suspend fun localProducts() = db.syncDao().productosForBackup(LOCAL_PROFILE)
        .filter { it.deletedAt == null }
        .mapNotNull { row ->
            marketProduct(
                row.id, row.tipo, row.fuente.orEmpty(), row.codigo.orEmpty(), row.moneda,
                row.extra?.let { JSONObject(it) },
            )
        }

    private fun marketProduct(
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

    private suspend fun loadProducts(client: SyncAuthClient): List<MarketProduct> {
        val result = mutableListOf<MarketProduct>()
        var offset = 0
        do {
            val response = client.authorized(SyncHttpRequest("GET", "/rest/v1/productos?select=id,tipo,fuente,codigo,moneda,extra&deleted_at=is.null&order=id.asc&limit=$PAGE_SIZE&offset=$offset"))
            if (response.status !in 200..299) error("No se pudieron leer los productos")
            val page = CloudCipher.parseJson(response.body) as JSONArray
            for (index in 0 until page.length()) {
                val row = page.getJSONObject(index)
                marketProduct(
                    row.getString("id"), row.textOrEmpty("tipo"), row.textOrEmpty("fuente"),
                    row.textOrEmpty("codigo"), row.textOrEmpty("moneda"), row.optJSONObject("extra"),
                )?.let(result::add)
            }
            offset += page.length()
        } while (page.length() == PAGE_SIZE)
        return result
    }

    private suspend fun upload(client: SyncAuthClient, table: String, conflict: String, rows: List<JSONObject>): List<JSONObject> {
        val failed = mutableListOf<JSONObject>()
        val pending = ArrayDeque(rows.chunked(BATCH_SIZE))
        var consecutiveRejections = 0
        while (pending.isNotEmpty()) {
            val batch = pending.removeFirst()
            when (post(client, table, conflict, batch)) {
                PostResult.ACCEPTED -> consecutiveRejections = 0
                PostResult.REJECTED -> if (batch.size == 1) {
                    failed += batch
                    consecutiveRejections++
                    if (consecutiveRejections == MAX_ROW_REJECTIONS) {
                        pending.forEach { failed += it }
                        return failed
                    }
                } else batch.asReversed().forEach { pending.addFirst(listOf(it)) }
                PostResult.UNAVAILABLE -> {
                    failed += batch
                    pending.forEach { failed += it }
                    return failed
                }
            }
        }
        return failed
    }

    private enum class PostResult { ACCEPTED, REJECTED, UNAVAILABLE }

    private suspend fun post(client: SyncAuthClient, table: String, conflict: String, rows: List<JSONObject>): PostResult = try {
        val response = client.authorized(SyncHttpRequest(
            "POST", "/rest/v1/$table?on_conflict=$conflict",
            body = if (table == "precios" && client.isEncrypted()) CloudCipher.json(JSONArray(rows)) else JSONArray(rows).toString(),
            headers = mapOf("Prefer" to "resolution=merge-duplicates,return=minimal"),
        ))
        when (response.status) {
            in 200..299 -> PostResult.ACCEPTED
            in 400..499 -> if (response.status in setOf(401, 403, 404, 408, 429)) PostResult.UNAVAILABLE else PostResult.REJECTED
            else -> PostResult.UNAVAILABLE
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) { PostResult.UNAVAILABLE }

    private fun JSONObject.textOrEmpty(key: String) = if (isNull(key)) "" else optString(key)

    private companion object {
        const val PAGE_SIZE = 200
        const val DOWNLOAD_DAYS = 30L
        const val UPLOAD_DAYS = 14L
        const val MAX_DOWNLOADS = 4
        const val DOWNLOAD_TIMEOUT_MS = 60_000L
        const val BATCH_SIZE = 100
        const val MAX_ROW_REJECTIONS = 5
    }
}

internal fun fxKey(currency: String) = SeriesKey(PriceSource.YAHOO, "${currency}EUR=X")

/** Marca del último intento de completar el historial: se intenta una vez al día. */
private const val ATTEMPT_MARK = "intento"
