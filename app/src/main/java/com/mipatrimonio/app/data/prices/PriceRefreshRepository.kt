package com.mipatrimonio.app.data.prices

import com.mipatrimonio.app.data.sync.SyncAuthClient
import com.mipatrimonio.app.data.sync.SyncHttpRequest
import java.math.BigDecimal
import java.net.URLEncoder
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.CancellationException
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
        val cache = mutableMapOf<String, Map<LocalDate, BigDecimal>>()
        suspend fun series(key: String, load: suspend () -> Map<LocalDate, BigDecimal>): Map<LocalDate, BigDecimal> {
            cache[key]?.let { return it }
            val value = try { load() } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) { emptyMap() }
            cache[key] = value
            return value
        }
        suspend fun yahoo(code: String): Map<LocalDate, BigDecimal> = series("Y:$code") { parseYahoo(market.get(yahooUrl(code))) }

        val currencies = active.flatMap { product ->
            listOf(product.currency, product.backupCurrency.takeIf { product.backup != null } ?: "EUR")
        }.map(::normalizedCurrency).filter { it != "EUR" }.distinct()
        val rates = currencies.associateWith { currency -> yahoo("${currency}EUR=X") }
        val fxTimestamp = now().atOffset(ZoneOffset.UTC).toString()
        val fxRows = rates.mapNotNull { (currency, values) ->
            values.maxByOrNull { it.key }?.let { (date, rate) ->
                JSONObject().put("moneda", currency).put("fecha", date.toString()).put("tipo", rate)
                    .put("editado_en", fxTimestamp).put("editado_por", "movil")
            }
        }
        upload(client, "tipos_cambio", "user_id,moneda,fecha", fxRows)

        var failed = 0
        val priceRows = active.mapNotNull { product ->
            var morningstar = emptyMap<LocalDate, BigDecimal>()
            var fundYahoo = emptyMap<LocalDate, BigDecimal>()
            val principal = when (product.source) {
                "yahoo" -> yahoo(product.code)
                "morningstar" -> {
                    morningstar = series("M:${product.code}") { parseMorningstar(market.get(morningstarUrl(product.code))) }
                    fundYahoo = if (product.code.startsWith("0P")) yahoo("${product.code}.F") else emptyMap()
                    combineMorningstar(morningstar, fundYahoo)
                }
                else -> series("C:${product.code}") { parseCoinGecko(market.get(coinGeckoUrl(product.code))) }
            }
            val backup = product.backup?.let { yahoo(it) }.orEmpty()
            val quote = latestQuote(principal, backup, product, rates)
            if (quote == null) {
                failed++
                null
            } else {
                val timestamp = now().atOffset(ZoneOffset.UTC).toString()
                val source = if (product.source == "morningstar" && quote.source == "morningstar" &&
                    fundYahoo[quote.date] != null && (morningstar[quote.date] == null ||
                    (morningstar.getValue(quote.date) - fundYahoo.getValue(quote.date)).abs() <= BigDecimal("0.0006"))) "yahoo" else quote.source
                JSONObject().put("producto_id", product.id).put("fecha", quote.date.toString())
                    .put("precio", quote.price).put("moneda", quote.currency).put("fuente", source)
                    .put("descargado_en", timestamp).put("editado_en", timestamp).put("editado_por", "movil")
            }
        }
        failed += upload(client, "precios", "user_id,producto_id,fecha", priceRows)
        return PriceRefreshResult(failed)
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

    private suspend fun upload(client: SyncAuthClient, table: String, conflict: String, rows: List<JSONObject>): Int {
        var failed = 0
        for (batch in rows.chunked(100)) {
            if (!post(client, table, conflict, batch)) {
                for (row in batch) if (!post(client, table, conflict, listOf(row))) failed++
            }
        }
        return failed
    }

    private suspend fun post(client: SyncAuthClient, table: String, conflict: String, rows: List<JSONObject>): Boolean = try {
        val response = client.authorized(SyncHttpRequest(
            "POST", "/rest/v1/$table?on_conflict=$conflict", body = JSONArray(rows).toString(),
            headers = mapOf("Prefer" to "resolution=merge-duplicates,return=minimal"),
        ))
        response.status in 200..299
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) { false }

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
