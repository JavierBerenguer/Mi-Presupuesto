package com.mipatrimonio.app.data.importer.investments

import com.mipatrimonio.app.data.db.SyncDao
import com.mipatrimonio.app.data.prices.*
import java.io.IOException
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.flow.first
import org.json.JSONObject

internal class LocalImportMarket(
    private val dao: SyncDao,
    private val search: ProductSearch,
    private val providers: PriceProviderRepository,
    private val http: MarketHttp,
) : MercadoImportacion {
    private val downloads = mutableMapOf<SeriesKey, Map<LocalDate, BigDecimal>>()

    override suspend fun buscar(identificador: String): Registro? {
        val result = search.search(identificador)
        val match = result.products.firstOrNull() ?: if (result.offline) throw IOException() else return null
        return mapOf(
            "nombre" to match.name, "tipo" to match.type, "fuente" to match.source, "codigo" to match.code,
            "moneda" to match.currency, "vivo" to match.liveCode, "precio" to match.price,
            "fecha" to match.date.toString(), "mercado" to match.market,
        )
    }

    private suspend fun download(key: SeriesKey): Map<LocalDate, BigDecimal> = downloads.getOrPut(key) {
        providers.restore()
        val settings = providers.state.value.settings
        val provider = key.source.provider
        if (!settings.usable(provider)) return@getOrPut emptyMap()
        val days = if (key.source == PriceSource.COINGECKO) 365L
            else LocalDate.now().toEpochDay() - LocalDate.of(1950, 1, 1).toEpochDay()
        try {
            http.series(key.source, key.code, Instant.now(), days, settings[provider].secret)
                .also { providers.report(provider, null) }
        } catch (e: ProviderException) {
            if (e.failure != ProviderFailure.NO_DATA) providers.report(provider, e.failure)
            emptyMap()
        }
    }

    override suspend fun cambio(moneda: String, fresca: Boolean): PreciosImportacion {
        val key = fxKey(moneda)
        // Lo guardado puede empezar después de lo que se importa: completa la descarga, no la evita.
        val saved = dao.observeSeries().first().filter { it.clave == key.code }.associate { it.fecha to it.valor.toBigDecimal() }
        return saved + download(key).mapKeys { it.key.toString() }
    }

    override suspend fun serie(producto: Registro, fresca: Boolean): PreciosImportacion {
        val product = marketProduct(producto.str("id"), producto.str("tipo"), producto.str("fuente"),
            producto.str("codigo"), producto.str("moneda"), JSONObject(producto)) ?: return emptyMap()
        val saved = dao.observeCierres().first().filter { it.productoId == product.id }
            .associate { it.fecha to it.precioEur.toBigDecimal() }
        val keys = product.series()
        val main = combineSeries(product.source, download(keys.principal), keys.alternatives.map { it to download(it) })
        val backup = keys.backup?.let { download(it) }.orEmpty()
        if (keys.backup != null && backup.isEmpty()) return saved
        val rates = setOf(product.currency, product.backupCurrency).map(::normalizedCurrency)
            .filter { it != "EUR" }.associateWith { currency ->
                cambio(currency, true).mapKeys { LocalDate.parse(it.key) }
            }
        val quotes = acceptedQuotes(main, backup, product, rates)
        return saved + quotes.mapNotNull { q -> euroValue(q, rates)?.let { q.date.toString() to it } }
    }
}

/** La confirmación reutiliza exactamente las consultas de la vista previa, sin red dentro de Room. */
internal class ImportQuotes(private val source: MercadoImportacion) : MercadoImportacion {
    private val searches = mutableMapOf<String, Registro?>()
    private val series = mutableMapOf<Pair<Registro, Boolean>, PreciosImportacion>()
    private val rates = mutableMapOf<Pair<String, Boolean>, PreciosImportacion>()
    var frozen = false

    private fun allowFetch() = check(!frozen) { "La cartera ha cambiado. Vuelve a revisar la importación." }

    override suspend fun buscar(identificador: String): Registro? {
        if (identificador !in searches) {
            allowFetch()
            searches[identificador] = source.buscar(identificador)
        }
        return searches[identificador]
    }

    override suspend fun serie(producto: Registro, fresca: Boolean) = series.getOrPut(producto to fresca) {
        allowFetch()
        source.serie(producto, fresca)
    }

    override suspend fun cambio(moneda: String, fresca: Boolean) = rates.getOrPut(moneda to fresca) {
        allowFetch()
        source.cambio(moneda, fresca)
    }
}
