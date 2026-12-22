package com.mipatrimonio.app.data.prices

import com.mipatrimonio.app.data.sync.SyncAuthClient
import com.mipatrimonio.app.data.sync.SyncHttpRequest
import java.math.BigDecimal
import java.net.URLEncoder
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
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
        val client = authProvider()?.takeIf { it.hasSession() } ?: return PriceRefreshResult()
        val products = try { loadProducts(client) } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) { return PriceRefreshResult(catalogUnavailable = true) }
        val active = products.filter { it.source in SOURCES && it.code.isNotBlank() }
        val currencies = active.flatMap { product ->
            listOf(product.currency, product.backupCurrency.takeIf { product.backup != null } ?: "EUR")
        }.map(::normalizedCurrency).filter { it != "EUR" }.distinct()
        val downloaded = downloadSeries(active, currencies)
        fun yahoo(code: String) = downloaded["Y:$code"].orEmpty()
        val rates = currencies.associateWith { currency -> yahoo("${currency}EUR=X") }
        val fxTimestamp = now().atOffset(ZoneOffset.UTC).toString()
        val fxRows = rates.mapNotNull { (currency, values) ->
            values.maxByOrNull { it.key }?.let { (date, rate) ->
                JSONObject().put("moneda", currency).put("fecha", date.toString()).put("tipo", rate)
                    .put("editado_en", fxTimestamp).put("editado_por", "movil")
            }
        }
        val failedRates = currencies.filterTo(mutableSetOf()) { rates[it].isNullOrEmpty() } +
            upload(client, "tipos_cambio", "user_id,moneda,fecha", fxRows).map { it.getString("moneda") }

        val failedProducts = mutableSetOf<String>()
        val priceRows = active.mapNotNull { product ->
            val principal = when (product.source) {
                "yahoo" -> yahoo(product.code).mapValues { SourcedPrice(it.value, "yahoo") }
                "morningstar" -> combineMorningstar(downloaded["M:${product.code}"].orEmpty(),
                    if (product.code.startsWith("0P")) yahoo("${product.code}.F") else emptyMap())
                else -> downloaded["C:${product.code}"].orEmpty().mapValues { SourcedPrice(it.value, "coingecko") }
            }
            val backup = product.backup?.let { yahoo(it) }.orEmpty()
            val quote = latestQuote(principal, backup, product, rates)
            if (quote == null) {
                failedProducts += product.id
                null
            } else {
                val timestamp = now().atOffset(ZoneOffset.UTC).toString()
                if (quote.currency in failedRates) failedProducts += product.id
                JSONObject().put("producto_id", product.id).put("fecha", quote.date.toString())
                    .put("precio", quote.price).put("moneda", quote.currency).put("fuente", quote.source)
                    .put("descargado_en", timestamp).put("editado_en", timestamp).put("editado_por", "movil")
            }
        }
        failedProducts += upload(client, "precios", "user_id,producto_id,fecha", priceRows).map { it.getString("producto_id") }
        return PriceRefreshResult(failedProducts.size)
    }

    private suspend fun downloadSeries(products: List<MarketProduct>, currencies: List<String>): Map<String, Map<LocalDate, BigDecimal>> = coroutineScope {
        val permits = Semaphore(4)
        val jobs = mutableMapOf<String, Deferred<Map<LocalDate, BigDecimal>>>()
        fun schedule(key: String, url: String, parse: (String) -> Map<LocalDate, BigDecimal>) {
            jobs.getOrPut(key) {
                async {
                    permits.withPermit {
                        try { parse(market.get(url)) } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) { emptyMap() }
                    }
                }
            }
        }
        currencies.forEach { schedule("Y:${it}EUR=X", yahooUrl("${it}EUR=X")) { body -> parseYahoo(body) } }
        products.forEach { product ->
            when (product.source) {
                "yahoo" -> schedule("Y:${product.code}", yahooUrl(product.code)) { body -> parseYahoo(body) }
                "morningstar" -> {
                    schedule("M:${product.code}", morningstarUrl(product.code), ::parseMorningstar)
                    if (product.code.startsWith("0P")) schedule("Y:${product.code}.F", yahooUrl("${product.code}.F")) { body -> parseYahoo(body) }
                }
                "coingecko" -> schedule("C:${product.code}", coinGeckoUrl(product.code), ::parseCoinGecko)
            }
            product.backup?.let { schedule("Y:$it", yahooUrl(it)) { body -> parseYahoo(body) } }
        }
        withTimeoutOrNull(60_000) { jobs.values.awaitAll() }
        jobs.values.filterNot { it.isCompleted }.forEach { it.cancel() }
        val result = mutableMapOf<String, Map<LocalDate, BigDecimal>>()
        for ((key, job) in jobs) result[key] = if (job.isCancelled) emptyMap() else job.await()
        result
    }

    private suspend fun loadProducts(client: SyncAuthClient): List<MarketProduct> {
        val result = mutableListOf<MarketProduct>()
        var offset = 0
        do {
            val response = client.authorized(SyncHttpRequest("GET", "/rest/v1/productos?select=id,tipo,fuente,codigo,moneda,extra&deleted_at=is.null&limit=$PAGE_SIZE&offset=$offset"))
            if (response.status !in 200..299) error("No se pudieron leer los productos")
            val page = JSONArray(response.body)
            for (index in 0 until page.length()) {
                val row = page.getJSONObject(index)
                val extra = row.optJSONObject("extra")
                val source = row.textOrEmpty("fuente")
                result += MarketProduct(
                    id = row.getString("id"), source = source, code = row.textOrEmpty("codigo"),
                    currency = if (source == "morningstar" || source == "coingecko") "EUR"
                        else row.textOrEmpty("moneda").ifBlank { "EUR" },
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
        for ((index, batch) in rows.chunked(100).withIndex()) {
            val batchStatus = post(client, table, conflict, batch)
            when {
                batchStatus != null && batchStatus in 200..299 -> Unit
                batchStatus != null && batchStatus in 400..499 -> {
                    if (batchStatus == 401 || batchStatus == 403) {
                        failed += rows.drop(index * 100)
                        return failed
                    }
                    for ((rowIndex, row) in batch.withIndex()) {
                        val status = post(client, table, conflict, listOf(row))
                        if (status == null || status !in 200..299) failed += row
                        if (status == null || status == 401 || status == 403 || status >= 500) {
                            failed += batch.drop(rowIndex + 1)
                            failed += rows.drop((index + 1) * 100)
                            return failed
                        }
                    }
                }
                else -> {
                    failed += rows.drop(index * 100)
                    return failed
                }
            }
        }
        return failed
    }

    private suspend fun post(client: SyncAuthClient, table: String, conflict: String, rows: List<JSONObject>): Int? = try {
        val response = client.authorized(SyncHttpRequest(
            "POST", "/rest/v1/$table?on_conflict=$conflict", body = JSONArray(rows).toString(),
            headers = mapOf("Prefer" to "resolution=merge-duplicates,return=minimal"),
        ))
        response.status
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) { null }

    private fun yahooUrl(code: String): String {
        val end = now().epochSecond
        return "https://query1.finance.yahoo.com/v8/finance/chart/${encode(code)}?period1=${end - 14 * 86400}&period2=$end&interval=1d"
    }

    private fun morningstarUrl(code: String): String {
        val today = now().atZone(ZoneOffset.UTC).toLocalDate()
        return "https://lt.morningstar.com/api/rest.svc/timeseries_price/t92wz0sj7c?currencyId=EUR&idtype=Morningstar&frequency=daily&startDate=${today.minusDays(14)}&endDate=$today&outputType=COMPACTJSON&id=${encode(code + "]2]0]FOESP\$\$ALL")}"
    }

    private fun coinGeckoUrl(code: String) =
        "https://api.coingecko.com/api/v3/coins/${encode(code)}/market_chart?vs_currency=eur&days=14&interval=daily"

    private fun encode(value: String) = URLEncoder.encode(value, Charsets.UTF_8.name()).replace("+", "%20")

    private fun JSONObject.textOrEmpty(key: String) = if (isNull(key)) "" else optString(key)

    private companion object {
        const val PAGE_SIZE = 200
        val SOURCES = setOf("yahoo", "morningstar", "coingecko")
    }
}
