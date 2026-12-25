package com.mipatrimonio.app.data.prices

import com.mipatrimonio.app.data.sync.encodePathSegment
import java.io.File
import java.io.IOException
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

/** El código de Yahoo en el idioma de la reserva, o null si no cubre ese mercado. */
fun reserveSymbol(provider: DataProvider, code: String, kind: ReserveKind): String? = when (provider) {
    DataProvider.FRANKFURTER -> if (kind != ReserveKind.CURRENCY) null
    else YAHOO_CURRENCY.matchEntire(code)?.groupValues?.get(1)?.takeIf { it != "EUR" }
    DataProvider.EODHD, DataProvider.ALPHAVANTAGE -> if (kind != ReserveKind.STOCK || !SYMBOL.matches(code)) null else {
        val base = code.substringBefore('.')
        val suffixes = SUFFIXES[code.removePrefix(base)]
        val suffix = if (provider == DataProvider.EODHD) suffixes?.first else suffixes?.second
        suffix?.let { base + it }
    }
    else -> null
}

internal fun reserveUrl(provider: DataProvider, symbol: String, from: LocalDate): String {
    val code = encodePathSegment(symbol)
    return "https://${provider.host}" + when (provider) {
        DataProvider.EODHD -> "/api/eod/$code?fmt=json&period=d&from=$from"
        DataProvider.ALPHAVANTAGE -> "/query?function=TIME_SERIES_DAILY&symbol=$code&outputsize=compact"
        DataProvider.FRANKFURTER -> "/v1/$from..?base=$code&symbols=EUR"
        else -> error("No es un proveedor de reserva")
    }
}

internal fun readReserve(provider: DataProvider, body: String): Map<LocalDate, BigDecimal> {
    val rows = when (provider) {
        DataProvider.EODHD -> JSONArray(body).let { rows ->
            (0 until rows.length()).mapNotNull(rows::optJSONObject).map { it.optString("date") to it.opt("close") }
        }
        DataProvider.ALPHAVANTAGE -> JSONObject(body).getJSONObject("Time Series (Daily)").byDate("4. close")
        DataProvider.FRANKFURTER -> JSONObject(body).getJSONObject("rates").byDate("EUR")
        else -> error("No es un proveedor de reserva")
    }
    return rows.mapNotNull { (date, value) ->
        val day = runCatching { LocalDate.parse(date) }.getOrNull() ?: return@mapNotNull null
        positiveDecimal(value)?.let { day to it }
    }.toMap()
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

/** Lo consultado hoy: evita pasar del cupo gratuito y repetir la misma pregunta. */
interface ReserveLog {
    fun read(): String?
    fun write(text: String)
}

class FileReserveLog(private val file: File) : ReserveLog {
    override fun read(): String? = if (file.exists()) file.readText() else null
    override fun write(text: String) {
        val temporary = File(file.path + ".tmp")
        temporary.writeText(text)
        if (!temporary.renameTo(file) && !(file.delete() && temporary.renameTo(file))) throw IOException("No se pudo guardar el registro de consultas")
    }
}

class ReservePrices(private val market: MarketHttp, private val log: ReserveLog) {
    private val mutex = Mutex()

    private class Day(val date: LocalDate, val json: JSONObject) {
        fun series(provider: DataProvider): JSONObject = child("series", provider)
        fun extra(provider: DataProvider): Int = json.getJSONObject("otras").optInt(provider.id)
        fun addExtra(provider: DataProvider) { json.getJSONObject("otras").put(provider.id, extra(provider) + 1) }
        fun exhausted(provider: DataProvider) = json.getJSONObject("agotados").optBoolean(provider.id)
        fun exhaust(provider: DataProvider) { json.getJSONObject("agotados").put(provider.id, true) }
        private fun child(name: String, provider: DataProvider): JSONObject = json.getJSONObject(name).let { parent ->
            parent.optJSONObject(provider.id) ?: JSONObject().also { parent.put(provider.id, it) }
        }
    }

    private fun load(today: LocalDate): Day {
        val saved = log.read()?.let { text -> runCatching { JSONObject(text) }.getOrNull() }
            ?.takeIf { it.optString("dia") == today.toString() && SECTIONS.all { name -> it.optJSONObject(name) != null } }
        return Day(today, saved ?: JSONObject().put("dia", today.toString()).also { json -> SECTIONS.forEach { json.put(it, JSONObject()) } })
    }

    private fun Day.reserveAttempt(provider: DataProvider) {
        val limit = provider.dailyLimit ?: Int.MAX_VALUE
        if (exhausted(provider) || series(provider).length() + extra(provider) >= limit) throw ProviderException(ProviderFailure.LIMIT)
    }

    private suspend fun ask(provider: DataProvider, symbol: String, from: LocalDate, secret: ProviderSecret?): Map<LocalDate, BigDecimal> {
        if (provider == DataProvider.ALPHAVANTAGE) delay(ALPHAVANTAGE_PAUSE_MS)
        val body = try { market.get(reserveUrl(provider, symbol, from), provider, secret) } catch (error: MarketHttpException) {
            throw ProviderException(failureOf(error.status), error.status)
        } catch (_: IOException) { throw ProviderException(ProviderFailure.NETWORK) }
        return runCatching { readReserve(provider, body) }.getOrNull()?.takeIf { it.isNotEmpty() }
            ?: throw ProviderException(failureOf(body))
    }

    /** Una consulta de prueba, que también cuenta en el cupo del día. */
    suspend fun test(provider: DataProvider, secret: ProviderSecret?, today: LocalDate) = mutex.withLock {
        val day = load(today)
        day.reserveAttempt(provider)
        day.addExtra(provider)
        log.write(day.json.toString())
        try { ask(provider, TEST_SYMBOLS.getValue(provider), today.minusDays(10), secret) } catch (error: ProviderException) {
            if (error.status == 402) { day.exhaust(provider); log.write(day.json.toString()) }
            throw error
        }
        Unit
    }

    /** Pregunta por orden y solo hasta que una reserva pone al día el precio. */
    suspend fun complete(
        code: String, kind: ReserveKind, last: LocalDate, reference: BigDecimal,
        settings: ProviderSettings, today: LocalDate, report: (DataProvider, ProviderFailure?) -> Unit,
    ): Map<LocalDate, SourcedPrice> = mutex.withLock {
        val found = mutableListOf<Pair<DataProvider, Map<LocalDate, BigDecimal>>>()
        for (provider in settings.reserves().filter(settings::usable)) {
            val symbol = reserveSymbol(provider, code, kind) ?: continue
            val values = try {
                consult(provider, symbol, last.plusDays(1), settings[provider].secret, today, report)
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
        provider: DataProvider, symbol: String, from: LocalDate, secret: ProviderSecret?, today: LocalDate,
        report: (DataProvider, ProviderFailure?) -> Unit,
    ): Map<LocalDate, BigDecimal> {
        val day = load(today)
        val series = day.series(provider)
        series.optJSONObject(symbol)?.let { saved ->
            return saved.keys().asSequence().associate { LocalDate.parse(it) to BigDecimal(saved.getString(it)) }
        }
        day.reserveAttempt(provider)
        series.put(symbol, JSONObject())
        log.write(day.json.toString())
        val values = try { ask(provider, symbol, from, secret) } catch (error: ProviderException) {
            if (error.failure == ProviderFailure.NETWORK) {   // cuenta para el cupo, pero se podrá reintentar hoy
                series.remove(symbol)
                day.addExtra(provider)
            }
            if (error.status == 402) day.exhaust(provider)
            log.write(day.json.toString())
            throw error
        }
        report(provider, null)
        val recent = values.filterKeys { it >= from }
        series.put(symbol, JSONObject().also { json -> recent.forEach { (date, price) -> json.put(date.toString(), price.toPlainString()) } })
        log.write(day.json.toString())
        return recent
    }

    private companion object {
        val SECTIONS = listOf("series", "otras", "agotados")
        const val ALPHAVANTAGE_PAUSE_MS = 600L
        val TEST_SYMBOLS = mapOf(DataProvider.EODHD to "AAPL.US", DataProvider.ALPHAVANTAGE to "IBM", DataProvider.FRANKFURTER to "USD")
    }
}
