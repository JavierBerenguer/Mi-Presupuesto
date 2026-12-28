package com.mipatrimonio.app.data.prices

import com.mipatrimonio.app.data.sync.CloudCipher
import com.mipatrimonio.app.data.sync.SyncAuthClient
import com.mipatrimonio.app.data.sync.SyncHttpRequest
import java.math.BigDecimal
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray

/** [unverified]: el principal ha respondido, pero falta la serie con la que se comprueba. */
internal data class ProductQuotes(val product: MarketProduct, val quotes: List<MarketQuote>, val unverified: Boolean = false)

/** Las reservas de una actualización: solo donde el principal falla o se ha quedado atrás. */
internal class ReserveCompletion(
    private val client: SyncAuthClient?, private val reserves: ReservePrices, private val settings: ProviderSettings,
    private val today: LocalDate, private val report: (DataProvider, ProviderFailure?) -> Unit,
    private val localPrices: Map<String, MarketQuote> = emptyMap(),
) {
    private val deadline = System.nanoTime() + TIMEOUT_MS * 1_000_000

    /** El último cierre conocido, si hay que preguntar a partir de él. */
    private fun startingPoint(main: MarketQuote?, shared: MarketQuote?): MarketQuote? {
        if (main != null) return main
        // Apagado no es caído: con un precio compartido reciente no se pregunta, como en la web.
        return shared?.takeIf { settings.usable(DataProvider.YAHOO) || isStale(it.date, today) }
    }

    private suspend fun ask(code: String, kind: ReserveKind, last: MarketQuote): Map<LocalDate, SourcedPrice> {
        val remaining = (deadline - System.nanoTime()) / 1_000_000
        if (remaining <= 0) return emptyMap()
        return withTimeoutOrNull(remaining) {
            reserves.complete(code, kind, last.date, last.price, settings, today, report)
        }.orEmpty()
    }

    suspend fun rates(main: Map<String, Map<LocalDate, BigDecimal>>): Map<String, Map<LocalDate, BigDecimal>> {
        val pending = main.filter { (currency, values) ->
            reserves.covers(fxKey(currency).code, ReserveKind.CURRENCY, settings) && (values.isEmpty() || isStale(values.keys.max(), today))
        }
        val shared = lastShared("tipos_cambio", "moneda", "tipo", pending.filterValues { it.isEmpty() }.keys)
        return main + pending.mapNotNull { (currency, values) ->
            val known = values.maxByOrNull { it.key }?.let { (date, rate) -> MarketQuote(date, rate, currency, PriceSource.YAHOO.id) }
            val last = startingPoint(known, shared[currency]) ?: return@mapNotNull null
            currency to values + ask(fxKey(currency).code, ReserveKind.CURRENCY, last).mapValues { it.value.price }
        }
    }

    suspend fun quotes(main: List<ProductQuotes>): List<ProductQuotes> {
        val pending = main.filter { (product, values, unverified) ->
            !unverified && product.source == PriceSource.YAHOO && product.type in STOCK_TYPES && !isPence(product.currency) &&
                reserves.covers(product.code, ReserveKind.STOCK, settings) && (values.isEmpty() || isStale(values.last().date, today))
        }
        val shared = lastShared("precios", "producto_id", "precio", pending.filter { it.quotes.isEmpty() }.map { it.product.id }, ",moneda")
        val pendingIds = pending.mapTo(mutableSetOf()) { it.product.id }
        return main.map { item ->
            val (product, values) = item
            if (product.id !in pendingIds) return@map item
            val currency = normalizedCurrency(product.currency)
            val last = startingPoint(values.lastOrNull(), shared[product.id])?.takeIf { it.currency == currency } ?: return@map item
            ProductQuotes(product, values + ask(product.code, ReserveKind.STOCK, last)
                .map { (date, value) -> MarketQuote(date, value.price, currency, value.source) })
        }
    }

    /** Si el principal no responde, la referencia es el último dato compartido con la web. */
    private suspend fun lastShared(
        table: String, key: String, value: String, ids: Collection<String>, extraField: String = "",
    ): Map<String, MarketQuote> {
        if (ids.isEmpty()) return emptyMap()
        if (client == null) {
            if (table != "precios") return emptyMap()
            return localPrices.filterValues { it.date >= today.minusDays(REFERENCE_DAYS) }
        }
        return try {
            val response = client.authorized(SyncHttpRequest("GET", "/rest/v1/$table?select=$key,fecha,$value$extraField" +
                "&$key=in.(${ids.joinToString(",")})&deleted_at=is.null&fecha=gte.${today.minusDays(REFERENCE_DAYS)}&order=fecha.desc"))
            if (response.status !in 200..299) return emptyMap()
            val rows = CloudCipher.parseJson(response.body) as JSONArray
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

    private companion object {
        const val TIMEOUT_MS = 60_000L
        const val REFERENCE_DAYS = 60L
        val STOCK_TYPES = setOf("accion", "etf")
    }
}
