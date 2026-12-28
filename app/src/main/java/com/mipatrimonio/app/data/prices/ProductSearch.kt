package com.mipatrimonio.app.data.prices

import java.io.IOException
import java.math.BigDecimal
import java.net.URLEncoder
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONObject

data class ProductCandidate(
    val source: String, val code: String, val name: String, val type: String,
    val identifier: String, val liveCode: String?, val market: String?,
    val currency: String, val price: BigDecimal, val date: LocalDate,
)

data class ProductSearchResult(val products: List<ProductCandidate>, val offline: Boolean)

class ProductSearch(
    private val providers: PriceProviderRepository,
    private val market: MarketHttp = RestrictedMarketHttp(),
    private val now: () -> Instant = Instant::now,
) {
    private data class Match(
        val code: String, val name: String?, val type: String, val identifier: String = code,
        val live: String? = null, val source: PriceSource = PriceSource.YAHOO,
    )

    suspend fun search(text: String): ProductSearchResult = coroutineScope {
        val query = text.trim()
        if (query.isEmpty()) return@coroutineScope ProductSearchResult(emptyList(), false)
        providers.restore()
        val settings = providers.state.value.settings
        val offline = AtomicBoolean()

        suspend fun fetch(provider: DataProvider, url: String): String? = try {
            market.get(url, provider, settings[provider].secret)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: MarketHttpException) {
            val failure = failureOf(error.status)
            if (failure == ProviderFailure.LIMIT) providers.report(provider, failure)
            if (failure == ProviderFailure.NETWORK || failure == ProviderFailure.LIMIT) offline.set(true)
            null
        } catch (_: IOException) {
            offline.set(true)
            null
        }

        suspend fun rows(provider: DataProvider, term: String): List<JSONObject> {
            if (!settings.usable(provider)) return emptyList()
            val encoded = URLEncoder.encode(term, "UTF-8")
            val (path, field) = when (provider) {
                DataProvider.YAHOO -> "/v1/finance/search?q=$encoded&quotesCount=8&newsCount=0" to "quotes"
                DataProvider.COINGECKO -> "/api/v3/search?query=$encoded" to "coins"
                else -> return emptyList()
            }
            val body = fetch(provider, "https://${provider.host}$path") ?: return emptyList()
            val array = runCatching { JSONObject(body).optJSONArray(field) }.getOrNull() ?: return emptyList()
            return (0 until array.length()).mapNotNull(array::optJSONObject).filter { it.text("symbol") != null }
        }

        val isin = query.uppercase().takeIf { ISIN.matches(it) }
        val coins = async {
            if (isin != null) emptyList() else rows(DataProvider.COINGECKO, query).filter { it.text("id") != null }
        }
        val quotes = rows(DataProvider.YAHOO, isin ?: query)
        val matches = mutableListOf<Match>()
        if (settings.usable(DataProvider.YAHOO)) shortcuts[query.lowercase()]?.let(matches::add)
        val explored = mutableSetOf<String>()
        for (row in quotes.take(8)) {
            val symbol = row.getString("symbol")
            val type = when {
                symbol.startsWith("0P") || ISIN.matches(symbol.substringBefore('.')) -> "fondo"
                else -> types[row.optString("quoteType")] ?: if (isin != null) "otro" else continue
            }
            if (type == "cripto") {
                val base = symbol.substringBefore('-')
                val live = coins.await().firstOrNull { it.optString("symbol").equals(base, true) }?.text("id")
                matches += Match("$base-EUR", row.text("shortname")?.replace(" USD", "") ?: base, type, base, live)
                continue
            }
            matches += Match(symbol, row.name(), type, isin ?: symbol)
            val base = symbol.substringBefore('.')
            if (isin != null && (type == "etf" || type == "accion") && explored.add(base)) {
                for (other in rows(DataProvider.YAHOO, base)) {
                    val code = other.getString("symbol")
                    if (code.substringBefore('.') == base && types[other.optString("quoteType")] == type) {
                        matches += Match(code, other.name(), type, isin)
                    }
                }
            }
        }
        if (matches.none { it.type == "cripto" }) {
            for (coin in coins.await().filter { it.optInt("market_cap_rank") > 0 }.take(3)) {
                val id = coin.getString("id")
                matches += Match(id, coin.text("name"), "cripto", coin.getString("symbol").uppercase(), id, PriceSource.COINGECKO)
            }
        }

        val instant = now()
        val permits = Semaphore(8)
        val verified = matches.distinctBy { it.source to it.code }.take(12).map { match ->
            async {
                permits.withPermit {
                    val body = fetch(match.source.provider, match.source.url(match.code, instant, 20))
                    body?.let { runCatching { verify(match, it) }.getOrNull() }
                }
            }
        }.awaitAll().filterNotNull()
        ProductSearchResult(
            verified.sortedWith(compareBy({ !it.code.equals(query, true) }, { it.currency != "EUR" })),
            offline.get(),
        )
    }

    private fun verify(match: Match, body: String): ProductCandidate? {
        val (date, price) = match.source.read(body).maxByOrNull { it.key } ?: return null
        val meta = if (match.source == PriceSource.YAHOO) {
            JSONObject(body).getJSONObject("chart").getJSONArray("result").getJSONObject(0).optJSONObject("meta")
        } else null
        return ProductCandidate(
            match.source.id, match.code, match.name ?: meta?.text("longName") ?: meta?.text("shortName") ?: match.code,
            match.type, match.identifier, match.live,
            if (match.source == PriceSource.COINGECKO) "CoinGecko" else meta?.text("fullExchangeName") ?: meta?.text("exchangeName"),
            meta?.text("currency") ?: "EUR", price, date,
        )
    }

    private fun JSONObject.text(key: String) = if (isNull(key)) null else optString(key).takeIf { it.isNotBlank() }
    private fun JSONObject.name() = text("longname") ?: text("shortname")

    private companion object {
        val ISIN = Regex("[A-Z]{2}[A-Z0-9]{9}[0-9]")
        val types = mapOf(
            "EQUITY" to "accion", "ETF" to "etf", "MUTUALFUND" to "fondo",
            "CRYPTOCURRENCY" to "cripto", "FUTURE" to "commodity",
        )
        val shortcuts = buildMap<String, Match> {
            put("oro", Match("GC=F", "Oro (onza troy, futuro COMEX)", "commodity"))
            put("gold", getValue("oro"))
            put("plata", Match("SI=F", "Plata (onza troy, futuro COMEX)", "commodity"))
            put("silver", getValue("plata"))
            put("platino", Match("PL=F", "Platino (onza troy, futuro NYMEX)", "commodity"))
            put("cobre", Match("HG=F", "Cobre (libra, futuro COMEX)", "commodity"))
            put("petróleo", Match("BZ=F", "Petróleo Brent (barril)", "commodity"))
            put("petroleo", getValue("petróleo"))
        }
    }
}
