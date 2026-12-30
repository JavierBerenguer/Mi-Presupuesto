package com.mipatrimonio.app.data.prices

import androidx.room.withTransaction
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.db.SyncCierreEntity
import com.mipatrimonio.app.data.db.SyncIntentoEntity
import com.mipatrimonio.app.data.db.SyncSerieEntity
import com.mipatrimonio.app.data.db.SyncPrecioEntity
import com.mipatrimonio.app.data.sync.CloudCipher
import com.mipatrimonio.app.data.sync.LOCAL_PROFILE
import com.mipatrimonio.app.data.sync.SyncAuthClient
import com.mipatrimonio.app.data.sync.SyncHttpRequest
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

class PriceRefreshRepository private constructor(
    private val authProvider: suspend () -> SyncAuthClient?,
    private val db: AppDatabase,
    private val providers: PriceProviderRepository,
    private val reserves: ReservePrices,
    private val market: MarketHttp,
    private val now: () -> Instant,
    /** Fuera del hilo de la pantalla: leer años de cierres lleva su tiempo. */
    private val work: CoroutineContext,
    private val cloudProfile: suspend () -> String?,
    private val turn: Mutex,
    private val extra: ProductHistory?,
) {
    constructor(
        authProvider: suspend () -> SyncAuthClient?, db: AppDatabase, providers: PriceProviderRepository,
        reserves: ReservePrices, market: MarketHttp = RestrictedMarketHttp(), now: () -> Instant = Instant::now,
        work: CoroutineContext = Dispatchers.Default, cloudProfile: suspend () -> String? = { null },
    ) : this(authProvider, db, providers, reserves, market, now, work, cloudProfile, Mutex(), null)

    internal fun withHistory(productId: String, since: LocalDate) = PriceRefreshRepository(
        authProvider, db, providers, reserves, market, now, work, cloudProfile, turn, ProductHistory(productId, since),
    )

    private val exposures = ExposureRefresh(db, providers, market)

    suspend fun completeHistory() = withContext(work) {
        turn.withLock {
            val local = providers.localOnly()
            val profile = if (local) LOCAL_PROFILE else cloudProfile() ?: return@withLock
            val today = now().atZone(ZoneOffset.UTC).toLocalDate()
            val plan = db.historyPlan(profile, db.marketProducts(profile), today)
            if (plan.requests.isEmpty()) return@withLock
            val settings = providers.load()
            val missing = plan.pending(settings)
            if (missing.isEmpty() || db.syncDao().intento(profile) == missing.attempts().attemptMark(today)) return@withLock
            val client = if (local) null else authProvider() ?: return@withLock
            download(client, profile, settings, automatic = true)
            Unit
        }
    }

    suspend fun refresh(): PriceRefreshResult = withContext(work) {
        turn.withLock {
            val local = providers.localOnly()
            if (extra != null) {
                val mark = db.syncDao().historico().find { it.clave == "p:${extra.id}" }
                if (mark != null) {
                    if (mark.desde <= extra.since.toString()) return@withLock PriceRefreshResult()
                    val product = db.syncDao().producto(extra.id)
                    if (product?.fuente.equals(PriceSource.COINGECKO.id, ignoreCase = true) &&
                        mark.desde <= now().atZone(ZoneOffset.UTC).toLocalDate().minusDays(COINGECKO_DAYS).toString()
                    ) return@withLock PriceRefreshResult()
                }
            }
            val client = if (local) null else authProvider() ?: return@withLock PriceRefreshResult()
            download(client, if (local) LOCAL_PROFILE else cloudProfile(), providers.load(), automatic = false)
        }
    }

    private suspend fun download(
        client: SyncAuthClient?, profile: String?, settings: ProviderSettings, automatic: Boolean,
    ): PriceRefreshResult {
        val dao = db.syncDao()
        val clearGeneration = db.priceClearGeneration()
        val products = try {
            if (client == null) db.marketProducts(LOCAL_PROFILE) else loadProducts(client)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) { return PriceRefreshResult(catalogUnavailable = true) }
        val refreshTime = now()
        val today = refreshTime.atZone(ZoneOffset.UTC).toLocalDate()
        val history = profile?.let {
            val active = if (client == null) products else {
                val ids = dao.productosForBackup(it).filter { row -> row.deletedAt == null }.map { row -> row.id }.toSet()
                products.filter { product -> product.id in ids }
            }
            db.historyPlan(it, active, today, extra)
        }
        if (extra != null && profile != null && history != null) {
            val requested = history.pending(settings).filterKeys { it.clave == "p:${extra.id}" }.attempts()
            val previous = dao.intento(profile)
            if (previous?.lineSequence()?.firstOrNull() == today.toString()) {
                val answered = readAttempts(previous)
                if (requested.all { (key, since) -> answered[key]?.let { it <= since } == true }) {
                    return PriceRefreshResult()
                }
            }
        }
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
                if (quote.date > today || (history == null && quote.date < from)) return@mapNotNull null
                val value = euroValue(quote, rates) ?: return@mapNotNull null
                SyncCierreEntity(product.id, quote.date.toString(), value.toPlainString())
            }
        }
        var saved = false
        var changed = emptySet<String>()
        db.withTransaction {
            val valid = if (client == null) providers.localOnly() && db.marketProducts(LOCAL_PROFILE) == products
            else !providers.localOnly() && cloudProfile() == profile && authProvider() === client && client.hasSession()
            if (valid && db.priceClearGeneration() == clearGeneration) {
                saved = true
                // Si el código ha cambiado durante la descarga, lo recibido es de otro valor.
                val current = profile?.let { db.marketProducts(it) }.orEmpty().associateBy(MarketProduct::id)
                changed = products.filter { old -> current[old.id]?.sameQuotes(old) == false }.mapTo(mutableSetOf()) { it.id }
                val existing = dao.allPrecios().associateBy(SyncPrecioEntity::productoId)
                val newer = built.localPrices.filter { it.productoId !in changed }.filter { row ->
                    existing[row.productoId]?.fecha?.let { row.fecha >= it } ?: true
                }
                if (newer.isNotEmpty()) dao.upsertPrecios(newer)
                closes.filter { it.productoId !in changed }.takeIf { it.isNotEmpty() }?.let { dao.upsertCierres(it) }
                if (history != null && profile != null) {
                    val series = history.references.associate { it.code to downloaded[it].orEmpty() } +
                        rates.mapKeys { fxKey(it.key).code }
                    dao.upsertSeries(series.flatMap { (code, values) ->
                        values.filterKeys { it <= today }.map { (date, value) ->
                            SyncSerieEntity(code, date.toString(), value.toPlainString())
                        }
                    })
                    val previous = dao.historico().associate { it.clave to it.desde }
                    val completed = history.requests.filter { (mark, dependencies) ->
                        mark.clave.removePrefix("p:") !in changed && dependencies.all { !responses[it].isNullOrEmpty() } &&
                            (previous[mark.clave]?.let { it > mark.desde } ?: true)
                    }.keys
                    dao.upsertHistorico(completed.toList())
                    if (automatic || client != null || extra != null) {
                        val missing = history.pending(settings) - completed
                        val answered = missing.filter { (mark, keys) ->
                            mark.clave.removePrefix("p:") !in changed && keys.none { responses[it] == null }
                        }.attempts()
                        val before = readAttempts(dao.intento(profile)).filterKeys(missing.attempts()::containsKey)
                        // Si se corta la conexión, se reintentará al volver a abrir la app.
                        val day = today.takeIf { changed.isEmpty() && responses.values.none { it == null } }
                        if (missing.isNotEmpty()) dao.upsertIntento(SyncIntentoEntity(profile, (before + answered).attemptMark(day)))
                    }
                }
                if (client == null) return@withTransaction
                val downloadedIds = products.mapTo(mutableSetOf(), MarketProduct::id)
                dao.deleteProductPrices((existing.keys + dao.cierreIds()).filterNot(downloadedIds::contains))
            }
        }
        if (client == null) exposures.refresh(today)
        val uploader = client?.takeIf { saved && !providers.localOnly() }
        val failedRates = if (uploader == null) emptySet() else {
            upload(uploader, "tipos_cambio", "user_id,moneda,fecha", fxRows).mapTo(mutableSetOf()) { it.getString("moneda") }
        }
        val failedCurrencies = currencies.filter { currency ->
            currency in failedRates || rates[currency].orEmpty().none { it.key >= uploadFrom }
        }
        val failedProducts = built.failedProducts.toMutableSet()
        failedProducts += built.quoteCurrencies.filterValues { it.any(failedCurrencies::contains) }.keys
        if (uploader != null) {
            failedProducts += upload(uploader, "precios", "user_id,producto_id,fecha",
                built.priceRows.filter { it.getString("producto_id") !in changed })
                .map { it.getString("producto_id") }
        }
        return PriceRefreshResult(failedProducts.size)
    }

    private data class BuiltPrices(
        val priceRows: List<JSONObject>,
        val localPrices: List<SyncPrecioEntity>,
        val failedProducts: Set<String>,
        val quoteCurrencies: Map<String, Set<String>>,
    )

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

    private fun MarketProduct.sameQuotes(other: MarketProduct) = series() == other.series() &&
        normalizedCurrency(currency) == normalizedCurrency(other.currency)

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
                            if (key.source == PriceSource.COINGECKO) minOf(COINGECKO_DAYS, span) else span, settings[provider].secret)
                            .also { providers.report(provider, null) }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: ProviderException) {
                        // Que falte un producto no es un fallo del proveedor.
                        if (error.failure != ProviderFailure.NO_DATA) providers.report(provider, error.failure)
                        // Sin datos o rechazada, ya ha contestado: solo se insiste si ha sido la conexión o el límite.
                        if (error.failure == ProviderFailure.LIMIT || error.failure == ProviderFailure.NETWORK) null else emptyMap()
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

    private companion object {
        const val PAGE_SIZE = 200
        const val COINGECKO_DAYS = 365L
        const val UPLOAD_DAYS = 14L
        const val MAX_DOWNLOADS = 4
        const val DOWNLOAD_TIMEOUT_MS = 60_000L
        const val BATCH_SIZE = 100
        const val MAX_ROW_REJECTIONS = 5
    }
}

internal fun fxKey(currency: String) = SeriesKey(PriceSource.YAHOO, "${currency}EUR=X")
