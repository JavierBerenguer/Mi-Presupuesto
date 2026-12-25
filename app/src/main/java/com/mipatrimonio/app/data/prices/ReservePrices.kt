package com.mipatrimonio.app.data.prices

import com.mipatrimonio.app.data.sync.TextStore
import com.mipatrimonio.app.data.sync.encodePathSegment
import java.math.BigDecimal
import java.time.DayOfWeek
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

// Mismas reglas que rumbo-main/app/proveedores.py: si cambian allí, cambian aquí.

enum class ReserveKind { STOCK, CURRENCY }

private val SUFFIXES: Map<String, Pair<String, String?>> = mapOf(
    "" to (".US" to ""), ".DE" to (".XETRA" to ".DEX"), ".PA" to (".PA" to ".PAR"),
    ".AS" to (".AS" to ".AMS"), ".F" to (".F" to ".FRK"),
) + listOf(".MC", ".BR", ".SW", ".VI", ".LS").associateWith { it to null }
private val SYMBOL = Regex("[A-Z0-9][A-Z0-9-]{0,29}(?:\\.[A-Z]{1,5})?")
private val YAHOO_CURRENCY = Regex("([A-Z]{3})EUR=X")
private val MAX_JUMP = BigDecimal("0.15")

/** Cómo se pregunta a cada reserva y cómo se lee lo que contesta. */
enum class ReserveSource(val provider: DataProvider, val testSymbol: String) {
    EODHD(DataProvider.EODHD, "AAPL.US") {
        override fun symbol(code: String, kind: ReserveKind) = stockSymbol(code, kind) { it.first }
        override fun path(symbol: String, from: LocalDate) = "/api/eod/$symbol?fmt=json&period=d&from=$from"
        override fun rows(body: String) = JSONArray(body).let { rows ->
            (0 until rows.length()).mapNotNull(rows::optJSONObject).map { it.optString("date") to it.opt("close") }
        }
    },
    ALPHAVANTAGE(DataProvider.ALPHAVANTAGE, "IBM") {
        override fun symbol(code: String, kind: ReserveKind) = stockSymbol(code, kind) { it.second }
        override fun path(symbol: String, from: LocalDate) = "/query?function=TIME_SERIES_DAILY&symbol=$symbol&outputsize=compact"
        override fun rows(body: String) = JSONObject(body).getJSONObject("Time Series (Daily)").byDate("4. close")
    },
    FRANKFURTER(DataProvider.FRANKFURTER, "USD") {
        override fun symbol(code: String, kind: ReserveKind) =
            YAHOO_CURRENCY.matchEntire(code)?.groupValues?.get(1)?.takeIf { kind == ReserveKind.CURRENCY && it != "EUR" }
        override fun path(symbol: String, from: LocalDate) = "/v1/$from..?base=$symbol&symbols=EUR"
        override fun rows(body: String) = JSONObject(body).getJSONObject("rates").byDate("EUR")
    };

    /** El código de Yahoo en el idioma de la reserva, o null si no cubre ese mercado. */
    abstract fun symbol(code: String, kind: ReserveKind): String?
    protected abstract fun path(symbol: String, from: LocalDate): String
    protected abstract fun rows(body: String): List<Pair<String, Any?>>

    fun url(symbol: String, from: LocalDate) = "https://${provider.host}" + path(encodePathSegment(symbol), from)
    fun read(body: String): Map<LocalDate, BigDecimal> = rows(body).mapNotNull { (date, value) ->
        val day = runCatching { LocalDate.parse(date) }.getOrNull() ?: return@mapNotNull null
        positiveDecimal(value)?.let { day to it }
    }.toMap()

    companion object {
        fun of(provider: DataProvider): ReserveSource? = entries.firstOrNull { it.provider == provider }
    }
}

private fun stockSymbol(code: String, kind: ReserveKind, suffix: (Pair<String, String?>) -> String?): String? {
    if (kind != ReserveKind.STOCK || !SYMBOL.matches(code)) return null
    val base = code.substringBefore('.')
    return SUFFIXES[code.removePrefix(base)]?.let(suffix)?.let { base + it }
}

private fun JSONObject.byDate(field: String): List<Pair<String, Any?>> =
    keys().asSequence().map { it to optJSONObject(it)?.opt(field) }.toList()

private fun LocalDate.isWeekend() = dayOfWeek >= DayOfWeek.SATURDAY

/** Más de cuatro días laborables sin cierre. */
fun isStale(date: LocalDate, today: LocalDate): Boolean {
    var day = today
    repeat(5) {
        while (day.isWeekend()) day = day.minusDays(1)
        if (day <= date) return false
        day = day.minusDays(1)
    }
    return true
}

/** Cierres posteriores al último conocido que no se alejan más del 15 % del anterior. */
fun filterReserve(
    last: LocalDate, reference: BigDecimal,
    candidates: List<Pair<DataProvider, Map<LocalDate, BigDecimal>>>, today: LocalDate,
): Map<LocalDate, SourcedPrice> {
    if (reference.signum() <= 0) return emptyMap()
    var previous = reference
    val result = sortedMapOf<LocalDate, SourcedPrice>()
    for (date in candidates.flatMap { it.second.keys }.distinct().sorted()) {
        if (date <= last || date > today || date.isWeekend()) continue
        val (provider, price) = candidates.firstNotNullOfOrNull { (provider, values) ->
            values[date]?.takeIf { (it - previous).abs() <= previous * MAX_JUMP }?.let { provider to it }
        } ?: continue
        result[date] = SourcedPrice(price, provider.id)
        previous = price
    }
    return result
}

/**
 * Pregunta a las reservas sin pasar del cupo gratuito ni repetir la misma pregunta en el día.
 * [log] guarda cuántas consultas van y lo que han contestado.
 */
class ReservePrices(private val market: MarketHttp, private val log: TextStore) {
    private val mutex = Mutex()   // de una en una
    private val lock = Any()      // el registro; con él nunca se espera a la red
    private var generation = 0

    private class Day(val json: JSONObject) {
        private val counts = json.getJSONObject(COUNTS)
        private val answers = json.getJSONObject(ANSWERS)

        /** Cuenta la consulta antes de hacerla: también gasta cupo si falla o se cancela. */
        fun spend(provider: DataProvider) {
            val count = counts.optInt(provider.id)
            if (count >= limit(provider)) throw ProviderException(ProviderFailure.LIMIT)
            counts.put(provider.id, count + 1)
        }
        fun exhaust(provider: DataProvider) { counts.put(provider.id, limit(provider)) }
        fun answer(provider: DataProvider, symbol: String): Map<LocalDate, BigDecimal>? =
            answers.optJSONObject(provider.id)?.optJSONObject(symbol)?.let { saved ->
                saved.keys().asSequence().associate { LocalDate.parse(it) to BigDecimal(saved.getString(it)) }
            }
        fun save(provider: DataProvider, symbol: String, values: Map<LocalDate, BigDecimal>) {
            val saved = answers.optJSONObject(provider.id) ?: JSONObject().also { answers.put(provider.id, it) }
            saved.put(symbol, JSONObject().also { json -> values.forEach { (date, price) -> json.put(date.toString(), price.toPlainString()) } })
        }
        private fun limit(provider: DataProvider) = provider.dailyLimit ?: Int.MAX_VALUE
    }

    private fun saved(): JSONObject? = log.read()?.let { text -> runCatching { JSONObject(text) }.getOrNull() }
        ?.takeIf { it.optJSONObject(COUNTS) != null && it.optJSONObject(ANSWERS) != null }

    private fun <T> onDay(today: LocalDate, action: Day.() -> T): T = synchronized(lock) {
        val day = Day(saved()?.takeIf { it.optString("dia") == today.toString() }
            ?: JSONObject().put("dia", today.toString()).put(COUNTS, JSONObject()).put(ANSWERS, JSONObject()))
        val before = day.json.toString()
        day.action().also { if (day.json.toString() != before) log.write(day.json.toString()) }
    }

    /** Al cerrar sesión solo queda cuántas consultas van hoy. */
    fun clear() = synchronized(lock) {
        generation++
        saved()?.let { log.write(it.put(ANSWERS, JSONObject()).toString()) } ?: log.clear()
    }

    private suspend fun ask(source: ReserveSource, symbol: String, from: LocalDate, secret: ProviderSecret?, today: LocalDate): Map<LocalDate, BigDecimal> {
        onDay(today) { spend(source.provider) }
        if (source == ReserveSource.ALPHAVANTAGE) delay(ALPHAVANTAGE_PAUSE_MS)
        return try { market.closes(source.url(symbol, from), source.provider, secret, source::read) } catch (error: ProviderException) {
            if (error.status == 402) onDay(today) { exhaust(source.provider) }
            throw error
        }
    }

    /** Una consulta de prueba, que también cuenta en el cupo del día. */
    suspend fun test(source: ReserveSource, secret: ProviderSecret?, today: LocalDate) {
        mutex.withLock { ask(source, source.testSymbol, today.minusDays(10), secret, today) }
    }

    private fun sources(settings: ProviderSettings) = settings.reserves().filter(settings::usable).mapNotNull(ReserveSource::of)

    fun covers(code: String, kind: ReserveKind, settings: ProviderSettings) = sources(settings).any { it.symbol(code, kind) != null }

    /** Pregunta por orden y solo hasta que una reserva pone al día el precio. */
    suspend fun complete(
        code: String, kind: ReserveKind, last: LocalDate, reference: BigDecimal,
        settings: ProviderSettings, today: LocalDate, report: (DataProvider, ProviderFailure?) -> Unit,
    ): Map<LocalDate, SourcedPrice> = mutex.withLock {
        if (last >= today) return emptyMap()
        val found = mutableListOf<Pair<DataProvider, Map<LocalDate, BigDecimal>>>()
        for (source in sources(settings)) {
            val provider = source.provider
            val symbol = source.symbol(code, kind) ?: continue
            val values = try {
                consult(source, symbol, last.plusDays(1), settings[provider].secret, today) { report(provider, null) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: ProviderException) {
                if (error.failure != ProviderFailure.NO_DATA) report(provider, error.failure)
                continue
            } catch (_: Exception) { continue }   // sin registro no se pregunta: se perdería la cuenta
            found += provider to values
            val useful = filterReserve(last, reference, listOf(provider to values), today)
            if (useful.isNotEmpty() && !isStale(useful.keys.max(), today)) break
        }
        filterReserve(last, reference, found, today)
    }

    private suspend fun consult(
        source: ReserveSource, symbol: String, from: LocalDate, secret: ProviderSecret?, today: LocalDate, onAnswer: () -> Unit,
    ): Map<LocalDate, BigDecimal> {
        val started = synchronized(lock) { generation }
        fun keep(values: Map<LocalDate, BigDecimal>) = onDay(today) { if (started == generation) save(source.provider, symbol, values) }
        onDay(today) { answer(source.provider, symbol) }?.let { return it }
        val values = try { ask(source, symbol, from, secret, today) } catch (error: ProviderException) {
            // Sin conexión o cortada a mitad, se podrá volver a preguntar hoy; lo demás ya es una respuesta.
            if (error.failure != ProviderFailure.NETWORK) keep(emptyMap())
            throw error
        }
        onAnswer()
        return values.filterKeys { it >= from }.also(::keep)
    }

    private companion object {
        const val COUNTS = "consultas"
        const val ANSWERS = "series"
        const val ALPHAVANTAGE_PAUSE_MS = 600L
    }
}
