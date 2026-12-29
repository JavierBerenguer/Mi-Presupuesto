package com.mipatrimonio.app.data.importer.investments

import com.mipatrimonio.app.data.db.SyncDao
import com.mipatrimonio.app.data.prices.MarketHttp
import com.mipatrimonio.app.data.prices.PriceProviderRepository
import com.mipatrimonio.app.data.prices.PriceSource
import com.mipatrimonio.app.data.prices.ProductSearch
import com.mipatrimonio.app.data.prices.ProviderException
import com.mipatrimonio.app.data.prices.ProviderFailure
import com.mipatrimonio.app.data.prices.SeriesKey
import com.mipatrimonio.app.data.prices.euroValue
import com.mipatrimonio.app.data.prices.fxKey
import com.mipatrimonio.app.data.prices.mainQuotes
import com.mipatrimonio.app.data.prices.marketProduct
import com.mipatrimonio.app.data.prices.normalizedCurrency
import com.mipatrimonio.app.data.prices.series
import java.io.IOException
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.flow.first
import org.json.JSONObject

/** Sin precios no se puede saber qué lotes son traspasos: se para, en vez de seguir como si no los hubiera. */
internal class ImportPricesException : IOException(
    "No se han podido consultar los precios. Comprueba la conexión e inténtalo de nuevo.",
)

/** Lo guardado puede empezar después de lo que se importa: completa la descarga, no la evita. */
internal class LocalImportMarket(
    private val dao: SyncDao,
    private val search: ProductSearch,
    private val providers: PriceProviderRepository,
    private val http: MarketHttp,
) : MercadoImportacion {
    private val downloads = mutableMapOf<SeriesKey, Map<LocalDate, BigDecimal>?>()

    override suspend fun buscar(identificador: String): Registro? {
        val result = search.search(identificador)
        val match = result.products.firstOrNull() ?: if (result.offline) throw IOException() else return null
        return mapOf(
            "nombre" to match.name, "tipo" to match.type, "fuente" to match.source, "codigo" to match.code,
            "moneda" to match.currency, "vivo" to match.liveCode, "precio" to match.price,
            "fecha" to match.date.toString(), "mercado" to match.market,
        )
    }

    /** Nulo si no se ha podido consultar: esos no se recuerdan y se vuelven a pedir. */
    private suspend fun download(key: SeriesKey) = downloads.getOrPut(key) { fetch(key) }

    private suspend fun fetch(key: SeriesKey): Map<LocalDate, BigDecimal>? {
        providers.restore()
        val settings = providers.state.value.settings
        val provider = key.source.provider
        if (!settings.usable(provider)) return emptyMap()
        val days = if (key.source == PriceSource.COINGECKO) 365L
            else LocalDate.now().toEpochDay() - LocalDate.of(1950, 1, 1).toEpochDay()
        return try {
            http.series(key.source, key.code, Instant.now(), days, settings[provider].secret)
                .also { providers.report(provider, null) }
        } catch (e: ProviderException) {
            if (e.failure != ProviderFailure.NO_DATA) providers.report(provider, e.failure)
            if (e.failure == ProviderFailure.NETWORK || e.failure == ProviderFailure.LIMIT) null else emptyMap()
        }
    }

    override suspend fun cambio(moneda: String): PreciosImportacion {
        val key = fxKey(moneda)
        val saved = dao.observeSeries().first().filter { it.clave == key.code }.associate { it.fecha to it.valor.toBigDecimal() }
        val rates = download(key) ?: throw ImportPricesException()
        return saved + rates.mapKeys { it.key.toString() }
    }

    override suspend fun serie(producto: Registro): PreciosImportacion {
        val product = marketProduct(producto.str("id"), producto.str("tipo"), producto.str("fuente"),
            producto.str("codigo"), producto.str("moneda"), JSONObject(producto)) ?: return emptyMap()
        val saved = dao.observeCierres().first().filter { it.productoId == product.id }
            .associate { it.fecha to it.precioEur.toBigDecimal() }
        val downloaded = product.series().all.associateWith { download(it) }
        val rates = listOfNotNull(product.currency, product.backupCurrency.takeIf { product.backup != null })
            .map(::normalizedCurrency).distinct().filter { it != "EUR" }
            .associateWith { currency -> cambio(currency).mapKeys { LocalDate.parse(it.key) } }
        val quotes = mainQuotes(product, downloaded.mapValues { it.value.orEmpty() }, rates).quotes
        // Aunque responda otra fuente: suele empezar más tarde, y lo anterior parecería un traspaso.
        if (downloaded[product.series().principal] == null || quotes.isEmpty() && null in downloaded.values) throw ImportPricesException()
        return saved + quotes.mapNotNull { q -> euroValue(q, rates)?.let { q.date.toString() to it } }
    }
}

/** La confirmación reutiliza exactamente las consultas de la vista previa, sin red dentro de Room. */
internal class ImportQuotes(private val source: MercadoImportacion) : MercadoImportacion {
    private val searches = mutableMapOf<String, Registro?>()
    private val series = mutableMapOf<Registro, PreciosImportacion>()
    private val rates = mutableMapOf<String, PreciosImportacion>()
    private var frozen = false

    suspend fun <T> withoutNetwork(block: suspend () -> T): T {
        frozen = true
        return try { block() } finally { frozen = false }
    }

    private fun allowFetch() = require(!frozen) { "La cartera ha cambiado. Vuelve a revisar la importación." }

    override suspend fun buscar(identificador: String): Registro? {
        if (identificador !in searches) {
            allowFetch()
            searches[identificador] = source.buscar(identificador)
        }
        return searches[identificador]
    }

    override suspend fun serie(producto: Registro) = series.getOrPut(producto) {
        allowFetch()
        source.serie(producto)
    }

    override suspend fun cambio(moneda: String) = rates.getOrPut(moneda) {
        allowFetch()
        source.cambio(moneda)
    }
}
