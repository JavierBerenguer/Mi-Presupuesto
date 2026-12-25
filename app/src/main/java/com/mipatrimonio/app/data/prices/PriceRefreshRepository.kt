package com.mipatrimonio.app.data.prices

import androidx.room.withTransaction
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.db.SyncPrecioEntity
import com.mipatrimonio.app.data.sync.SyncAuthClient
import com.mipatrimonio.app.data.sync.SyncHttpRequest
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

data class PriceRefreshResult(val failedProducts: Int = 0, val catalogUnavailable: Boolean = false)

class PriceRefreshRepository(
    private val authProvider: suspend () -> SyncAuthClient?,
    private val db: AppDatabase,
    private val market: MarketHttp = RestrictedMarketHttp(),
    private val now: () -> Instant = Instant::now,
    private val providers: PriceProviderRepository? = null,
) {
    suspend fun refresh(): PriceRefreshResult {
        val client = authProvider() ?: return PriceRefreshResult()
        val dao = db.syncDao()
        val clearGeneration = db.priceClearGeneration()
        val products = try { loadProducts(client) } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) { return PriceRefreshResult(catalogUnavailable = true) }
        val currencies = products.flatMap { product ->
            listOf(product.currency, product.backupCurrency.takeIf { product.backup != null } ?: "EUR")
        }.map(::normalizedCurrency).filter { it != "EUR" }.distinct()
        val keys = products.flatMap { it.series().all }.toSet() +
            currencies.map(::fxKey)
        val settings = providers?.load() ?: ProviderSettings()
        val refreshTime = now()
        val today = refreshTime.atZone(ZoneOffset.UTC).toLocalDate()
        val downloaded = downloadSeries(keys.filterTo(mutableSetOf()) { settings.usable(it.source.provider) }, refreshTime, settings)
        val mainRates = currencies.associateWith { downloaded[fxKey(it)].orEmpty() }
        val reserve = providers?.let { ReserveRun(client, it, settings, today) }
        val rates = reserve?.completeRates(mainRates) ?: mainRates
        val failed = mutableSetOf<String>()
        val mainQuotes = products.map { ProductQuotes(it, mainQuotes(it, downloaded, rates, failed)) }
        val quotes = reserve?.completeQuotes(mainQuotes) ?: mainQuotes
        val uploadFrom = today.minusDays(UPLOAD_DAYS)
        val timestamp = refreshTime.atOffset(ZoneOffset.UTC).toString()
        val fxRows = rates.flatMap { (currency, values) -> values.filterKeys { it >= uploadFrom }.map { (date, rate) ->
            JSONObject().put("moneda", currency).put("fecha", date.toString()).put("tipo", rate)
                .put("editado_en", timestamp).put("editado_por", "movil")
        } }
        val built = buildPriceRows(quotes, rates, uploadFrom, timestamp, failed)
        db.withTransaction {
            if (db.priceClearGeneration() == clearGeneration && authProvider() === client && client.hasSession()) {
                val existing = dao.allPrecios().associateBy(SyncPrecioEntity::productoId)
                val newer = built.localPrices.filter { row ->
                    existing[row.productoId]?.fecha?.let { row.fecha >= it } ?: true
                }
                if (newer.isNotEmpty()) dao.upsertPrecios(newer)
                val downloadedIds = products.mapTo(mutableSetOf(), MarketProduct::id)
                dao.allPrecios().map(SyncPrecioEntity::productoId).filterNot(downloadedIds::contains)
                    .chunked(500).forEach { dao.deletePrecios(it) }
            }
        }
        val failedRates = upload(client, "tipos_cambio", "user_id,moneda,fecha", fxRows).mapTo(mutableSetOf()) { it.getString("moneda") }
        val failedCurrencies = currencies.filter { currency ->
            currency in failedRates || rates[currency].orEmpty().none { it.key >= uploadFrom }
        }
        val failedProducts = built.failedProducts.toMutableSet()
        failedProducts += built.quoteCurrencies.filterValues { it.any(failedCurrencies::contains) }.keys
        failedProducts += upload(client, "precios", "user_id,producto_id,fecha", built.priceRows).map { it.getString("producto_id") }
        return PriceRefreshResult(failedProducts.size)
    }

    private data class ProductQuotes(val product: MarketProduct, val quotes: List<MarketQuote>)

    private data class BuiltPrices(
        val priceRows: List<JSONObject>,
        val localPrices: List<SyncPrecioEntity>,
        val failedProducts: Set<String>,
        val quoteCurrencies: Map<String, Set<String>>,
    )

    /** Cierres del proveedor principal; sin la serie de comparación no se da por bueno ninguno. */
    private fun mainQuotes(
        product: MarketProduct, downloaded: Map<SeriesKey, Map<LocalDate, BigDecimal>>,
        rates: Map<String, Map<LocalDate, BigDecimal>>, failed: MutableSet<String>,
    ): List<MarketQuote> {
        val series = product.series()
        val mainValues = downloaded[series.principal].orEmpty()
        val principal = combineSeries(series.principal.source, mainValues, series.alternatives.map { it to downloaded[it].orEmpty() })
        val backup = series.backup?.let { downloaded[it] }.orEmpty()
        val missingComparisonRate = series.backup != null && (
            principal.any { (date, value) -> euroValue(normalizedQuote(date, value.price, product.currency, value.source), rates) == null } ||
                backup.any { (date, value) -> euroValue(normalizedQuote(date, value, product.backupCurrency, PriceSource.YAHOO.id), rates) == null }
            )
        if ((series.backup != null && backup.isEmpty()) || missingComparisonRate) {
            failed += product.id
            return emptyList()
        }
        return acceptedQuotes(principal, backup, product, rates)
    }

    private fun buildPriceRows(
        productQuotes: List<ProductQuotes>, rates: Map<String, Map<LocalDate, BigDecimal>>,
        uploadFrom: LocalDate, timestamp: String, failed: MutableSet<String>,
    ): BuiltPrices {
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

    /** Las reservas de una actualización: solo donde el principal falla o se ha quedado atrás. */
    private class ReserveRun(
        private val client: SyncAuthClient, private val providers: PriceProviderRepository,
        private val settings: ProviderSettings, private val today: LocalDate,
    ) {
        private val deadline = System.nanoTime() + RESERVE_TIMEOUT_MS * 1_000_000

        private fun covers(code: String, kind: ReserveKind) =
            settings.reserves().any { settings.usable(it) && reserveSymbol(it, code, kind) != null }

        private suspend fun ask(code: String, kind: ReserveKind, last: LocalDate, reference: BigDecimal): Map<LocalDate, SourcedPrice> {
            val remaining = (deadline - System.nanoTime()) / 1_000_000
            if (remaining <= 0) return emptyMap()
            return withTimeoutOrNull(remaining) {
                providers.reserves.complete(code, kind, last, reference, settings, today, providers::report)
            }.orEmpty()
        }

        suspend fun completeRates(rates: Map<String, Map<LocalDate, BigDecimal>>): Map<String, Map<LocalDate, BigDecimal>> {
            val pending = rates.filter { (currency, values) ->
                covers(fxKey(currency).code, ReserveKind.CURRENCY) && (values.isEmpty() || isStale(values.keys.max(), today))
            }
            val shared = lastShared("tipos_cambio", "moneda", "tipo", pending.filterValues { it.isEmpty() }.keys)
            return rates + pending.mapNotNull { (currency, values) ->
                val (last, reference) = values.maxByOrNull { it.key }?.toPair() ?: shared[currency]?.let { it.date to it.price } ?: return@mapNotNull null
                currency to values + ask(fxKey(currency).code, ReserveKind.CURRENCY, last, reference).mapValues { it.value.price }
            }
        }

        suspend fun completeQuotes(quotes: List<ProductQuotes>): List<ProductQuotes> {
            val pending = quotes.filter { (product, values) ->
                product.source == PriceSource.YAHOO && product.type in STOCK_TYPES && normalizedCurrency(product.currency) == product.currency.uppercase() &&
                    covers(product.code, ReserveKind.STOCK) && (values.isEmpty() || isStale(values.last().date, today))
            }
            val shared = lastShared("precios", "producto_id", "precio", pending.filter { it.quotes.isEmpty() }.map { it.product.id })
            return quotes.map { item ->
                val (product, values) = item
                if (item !in pending) return@map item
                val currency = normalizedCurrency(product.currency)
                val last = (values.lastOrNull() ?: shared[product.id])?.takeIf { it.currency == currency } ?: return@map item
                ProductQuotes(product, values + ask(product.code, ReserveKind.STOCK, last.date, last.price)
                    .map { (date, value) -> MarketQuote(date, value.price, currency, value.source) })
            }
        }

        /** Si el principal no responde, la referencia es el último dato compartido con la web. */
        private suspend fun lastShared(table: String, key: String, value: String, ids: Collection<String>): Map<String, MarketQuote> {
            if (ids.isEmpty()) return emptyMap()
            val fields = if (table == "precios") "$key,fecha,$value,moneda" else "$key,fecha,$value"
            return try {
                val response = client.authorized(SyncHttpRequest("GET", "/rest/v1/$table?select=$fields&$key=in.(${ids.joinToString(",")})" +
                    "&fecha=gte.${today.minusDays(REFERENCE_DAYS)}&order=fecha.desc"))
                if (response.status !in 200..299) return emptyMap()
                val rows = JSONArray(response.body)
                val result = mutableMapOf<String, MarketQuote>()
                for (index in 0 until rows.length()) {
                    val row = rows.optJSONObject(index) ?: continue
                    val date = runCatching { LocalDate.parse(row.optString("fecha")) }.getOrNull() ?: continue
                    val price = positiveDecimal(row.opt(value)) ?: continue
                    result.putIfAbsent(row.optString(key), MarketQuote(date, price, row.optString("moneda"), "compartido"))
                }
                result
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) { emptyMap() }
        }
    }

    private suspend fun downloadSeries(
        keys: Set<SeriesKey>, refreshTime: Instant, settings: ProviderSettings,
    ): Map<SeriesKey, Map<LocalDate, BigDecimal>> = coroutineScope {
        val permits = Semaphore(MAX_DOWNLOADS)
        val jobs = keys.associateWith { key ->
            async {
                permits.withPermit {
                    val provider = key.source.provider
                    try {
                        market.series(key.source, key.code, refreshTime, DOWNLOAD_DAYS, settings[provider].secret)
                            .also { providers?.report(provider, null) }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: ProviderException) {
                        // Que falte un producto no es un fallo del proveedor.
                        if (error.failure != ProviderFailure.NO_DATA) providers?.report(provider, error.failure)
                        emptyMap()
                    } catch (_: Exception) { emptyMap() }
                }
            }
        }
        withTimeoutOrNull(DOWNLOAD_TIMEOUT_MS) { jobs.values.awaitAll() }
        jobs.values.filterNot { it.isCompleted }.forEach { it.cancel() }
        val result = mutableMapOf<SeriesKey, Map<LocalDate, BigDecimal>>()
        for ((key, job) in jobs) result[key] = if (job.isCancelled) emptyMap() else job.await()
        result
    }

    private suspend fun loadProducts(client: SyncAuthClient): List<MarketProduct> {
        val result = mutableListOf<MarketProduct>()
        var offset = 0
        do {
            val response = client.authorized(SyncHttpRequest("GET", "/rest/v1/productos?select=id,tipo,fuente,codigo,moneda,extra&deleted_at=is.null&order=id.asc&limit=$PAGE_SIZE&offset=$offset"))
            if (response.status !in 200..299) error("No se pudieron leer los productos")
            val page = JSONArray(response.body)
            for (index in 0 until page.length()) {
                val row = page.getJSONObject(index)
                val extra = row.optJSONObject("extra")
                val source = PriceSource.entries.firstOrNull { it.id == row.textOrEmpty("fuente").lowercase() } ?: continue
                val code = row.textOrEmpty("codigo")
                if (code.isBlank()) continue
                result += MarketProduct(
                    id = row.getString("id"), source = source, code = code,
                    currency = source.fixedCurrency ?: row.textOrEmpty("moneda").ifBlank { "EUR" },
                    backup = extra?.textOrEmpty("respaldo")?.takeIf { it.isNotBlank() },
                    backupCurrency = extra?.textOrEmpty("respaldoMoneda")?.ifBlank { "EUR" } ?: "EUR",
                    productClass = if (extra?.has("clase") == true && !extra.isNull("clase"))
                        extra.textOrEmpty("clase").trim().ifEmpty { "Otros" }
                    else DEFAULT_CLASSES[row.textOrEmpty("tipo").trim().lowercase()] ?: "Otros",
                    type = row.textOrEmpty("tipo").trim().lowercase(),
                )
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
            "POST", "/rest/v1/$table?on_conflict=$conflict", body = JSONArray(rows).toString(),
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
        // Misma asignación que CLASE_DEFECTO en rumbo-main/app/motor.py.
        val DEFAULT_CLASSES = mapOf(
            "fondo" to "Fondos", "etf" to "Renta variable", "accion" to "Renta variable",
            "cripto" to "Criptoactivos", "commodity" to "Materias primas", "bono" to "Renta fija",
            "pension" to "Jubilación", "efectivo" to "Efectivo", "inmueble" to "Inmuebles",
            "deuda" to "Deudas", "p2p" to "P2P y crowdfunding",
            "private_equity" to "Private equity", "otro" to "Otros",
        )
        const val PAGE_SIZE = 200
        const val DOWNLOAD_DAYS = 30L
        const val UPLOAD_DAYS = 14L
        const val MAX_DOWNLOADS = 4
        const val DOWNLOAD_TIMEOUT_MS = 60_000L
        const val BATCH_SIZE = 100
        const val MAX_ROW_REJECTIONS = 5
        const val RESERVE_TIMEOUT_MS = 60_000L
        const val REFERENCE_DAYS = 60L
        val STOCK_TYPES = setOf("accion", "etf")
    }
}

internal fun fxKey(currency: String) = SeriesKey(PriceSource.YAHOO, "${currency}EUR=X")
