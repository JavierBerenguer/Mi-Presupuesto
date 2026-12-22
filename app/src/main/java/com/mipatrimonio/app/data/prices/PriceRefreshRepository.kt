package com.mipatrimonio.app.data.prices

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
    private val market: MarketHttp = RestrictedMarketHttp(),
    private val now: () -> Instant = Instant::now,
) {
    suspend fun refresh(): PriceRefreshResult {
        val client = authProvider() ?: return PriceRefreshResult()
        val products = try { loadProducts(client) } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) { return PriceRefreshResult(catalogUnavailable = true) }
        val currencies = products.flatMap { product ->
            listOf(product.currency, product.backupCurrency.takeIf { product.backup != null } ?: "EUR")
        }.map(::normalizedCurrency).filter { it != "EUR" }.distinct()
        val keys = products.flatMap { it.series().all }.toSet() +
            currencies.map(::fxKey)
        val refreshTime = now()
        val downloaded = downloadSeries(keys, refreshTime)
        val rates = currencies.associateWith { downloaded[fxKey(it)].orEmpty() }
        val uploadFrom = refreshTime.atZone(ZoneOffset.UTC).toLocalDate().minusDays(UPLOAD_DAYS)
        val timestamp = refreshTime.atOffset(ZoneOffset.UTC).toString()
        val fxRows = rates.flatMap { (currency, values) -> values.filterKeys { it >= uploadFrom }.map { (date, rate) ->
            JSONObject().put("moneda", currency).put("fecha", date.toString()).put("tipo", rate)
                .put("editado_en", timestamp).put("editado_por", "movil")
        } }
        val failedRates = currencies.filterTo(mutableSetOf()) { currency -> rates[currency].orEmpty().none { it.key >= uploadFrom } } +
            upload(client, "tipos_cambio", "user_id,moneda,fecha", fxRows).map { it.getString("moneda") }
        val (priceRows, failedProducts) = buildPriceRows(products, downloaded, rates, failedRates, uploadFrom, timestamp)
        failedProducts += upload(client, "precios", "user_id,producto_id,fecha", priceRows).map { it.getString("producto_id") }
        return PriceRefreshResult(failedProducts.size)
    }

    private fun buildPriceRows(
        products: List<MarketProduct>, downloaded: Map<SeriesKey, Map<LocalDate, BigDecimal>>,
        rates: Map<String, Map<LocalDate, BigDecimal>>, failedRates: Set<String>, uploadFrom: LocalDate, timestamp: String,
    ): Pair<List<JSONObject>, MutableSet<String>> {
        val failed = mutableSetOf<String>()
        val rows = products.flatMap { product ->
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
                emptyList()
            } else {
                val quotes = acceptedQuotes(principal, backup, product, rates)
                if (quotes.none { it.date >= uploadFrom }) failed += product.id
                if (quotes.any { it.currency in failedRates }) failed += product.id
                quotes.filter { it.date >= uploadFrom }.map { quote -> JSONObject().put("producto_id", product.id).put("fecha", quote.date.toString())
                    .put("precio", quote.price).put("moneda", quote.currency).put("fuente", quote.source)
                    .put("descargado_en", timestamp).put("editado_en", timestamp).put("editado_por", "movil") }
            }
        }
        return rows to failed
    }

    private suspend fun downloadSeries(keys: Set<SeriesKey>, refreshTime: Instant): Map<SeriesKey, Map<LocalDate, BigDecimal>> = coroutineScope {
        val permits = Semaphore(MAX_DOWNLOADS)
        val jobs = keys.associateWith { key ->
            async {
                permits.withPermit {
                    try {
                        val body = market.get(key.source.url(key.code, refreshTime, DOWNLOAD_DAYS))
                        key.source.read(body)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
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

    private fun fxKey(currency: String) = SeriesKey(PriceSource.YAHOO, "${currency}EUR=X")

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
