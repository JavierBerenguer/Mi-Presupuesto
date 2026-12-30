package com.mipatrimonio.app.data.sync

import com.mipatrimonio.app.data.db.SyncProductoEntity
import com.mipatrimonio.app.data.db.SyncMovimientoEntity
import com.mipatrimonio.app.data.db.SyncValoracionEntity
import com.mipatrimonio.app.domain.calc.motor.PAISES
import com.mipatrimonio.app.domain.calc.motor.PAISES_POR_REGION
import com.mipatrimonio.app.domain.model.MoneyMath
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

private val types = setOf(
    "fondo", "etf", "accion", "cripto", "commodity", "bono", "pension", "inmueble", "p2p", "private_equity", "otro",
)
private val sources = mapOf(
    "manual" to "Valor anotado a mano", "yahoo" to "Yahoo Finance",
    "morningstar" to "Morningstar", "coingecko" to "CoinGecko",
)

private fun String.productText(limit: Int = 200): String {
    val clean = replace("<", "").replace(">", "").trim()
    return if (clean.codePointCount(0, clean.length) <= limit) clean
    else clean.substring(0, clean.offsetByCodePoints(0, limit))
}

internal object LocalInvestmentRules {
    fun product(
        input: LocalProduct, old: SyncProductoEntity?, now: String,
        products: List<SyncProductoEntity> = emptyList(),
    ): SyncProductoEntity {
        require(input.tipo in types || input.tipo == old?.tipo) { "Elige de qué tipo es el producto." }
        val name = input.nombre.productText()
        val privateEquity = input.tipo == "private_equity"
        val source = if (privateEquity) "manual" else input.fuente.ifBlank { "manual" }
        val currency = input.moneda.productText().ifBlank { "EUR" }.let { if (it == "GBp") it else it.uppercase() }
        val code = input.codigo.productText().takeUnless { source == "manual" }
        val extra = old?.extra?.let { CloudCipher.parseJson(it) as JSONObject } ?: JSONObject()
        fun field(key: String, value: String?, limit: Int = 200) {
            extra.put(key, value?.productText(limit)?.ifBlank { null })
        }
        field("clase", input.clase?.productText()?.ifBlank { null } ?: if (privateEquity) old?.clase ?: "Private equity" else null)
        field("entidad", input.entidad)
        field("gestora", input.gestora)
        field("vivo", input.vivo.takeUnless { privateEquity })
        field("respaldo", input.respaldo.takeUnless { source == "manual" })
        field("respaldoMoneda", input.respaldoMoneda.takeUnless { source == "manual" }, 3)
        field("papel", input.papel, 400)
        val reference = input.expoComo.orEmpty().productText().replace(" ", "").uppercase()
        require(reference.isEmpty() || reference.matches(Regex("[A-Z]{2}[A-Z0-9]{9}[0-9]"))) {
            "«$reference» no parece un ISIN (12 caracteres, como IE00BYX5NX33)."
        }
        if (extra.nullableString("expoComo").orEmpty() != reference) extra.remove("exposicion")
        field("expoComo", reference)
        if (input.slot != null) {
            require(input.slot in 1..12) { "Elige un color del 1 al 12." }
            extra.put("slot", input.slot)
        } else if (old == null) {
            val slots = products.mapNotNull { it.extra?.let(::JSONObject)?.optInt("slot") }
            extra.put("slot", (1..12).minBy { slot -> slots.count { it == slot } })
        }
        extra.put("ter", input.comision.takeIf { it.isNotBlank() }?.let { text ->
            requireNotNull(MoneyMath.parse(text)) { "La comisión anual no es un porcentaje válido." }.movePointLeft(2)
        })
        extra.put("largoPlazo", input.largoPlazo)
        extra.put("liquidez", input.liquidez)
        extra.put("riesgo", input.riesgo)
        if (privateEquity) extra.remove("tipoDetalle")
        if (old != null && (old.fuente != source || old.codigo != code)) extra.remove("exposicion")
        // La marca de la web para los productos sin divisa anotada.
        if (old != null && old.moneda != currency) extra.remove("__rumbo_ausentes")
        val countries = input.paises.filled()
        val sectors = input.sectores.filled()
        extra.put("expoManual", if (countries.isEmpty() && sectors.isEmpty()) null else {
            JSONObject().put("paises", exposure(countries, "países")).put("sectores", exposure(sectors, "sectores"))
        })
        return SyncProductoEntity(
            old?.id ?: UUID.randomUUID().toString(), LOCAL_PROFILE, name, input.corto.productText().ifEmpty { name.productText(24).trim() },
            input.tipo, currency, input.identificador?.productText()?.ifEmpty { null }, null, now, source,
            extra.nullableString("clase"), extra.nullableString("entidad"), code, CloudCipher.json(extra),
        ).also(::validateProduct)
    }

    private fun List<ExposureRow>.filled() = filter { it.nombre.isNotBlank() || it.porcentaje.isNotBlank() }

    private fun exposure(rows: List<ExposureRow>, label: String) = JSONArray().also { json ->
        for (row in rows) {
            val percent = requireNotNull(MoneyMath.parse(row.porcentaje)) { "En $label, el porcentaje de «${row.nombre}» no es válido." }
            json.put(JSONArray().put(row.nombre.trim().take(80)).put(percent.setScale(4, RoundingMode.HALF_EVEN)))
        }
    }

    private fun validateExposure(rows: JSONArray?, label: String, valid: (String) -> Boolean) {
        var total = BigDecimal.ZERO
        for (i in 0 until (rows?.length() ?: 0)) {
            val row = requireNotNull(rows).getJSONArray(i)
            val name = row.getString(0)
            require(name.isNotBlank() && valid(name)) { "En $label, elige un nombre de la lista." }
            val percent = row.getString(1).toBigDecimal()
            require(percent.signum() > 0) { "El porcentaje de «$name» debe ser mayor que 0." }
            total += percent
        }
        require(total <= BigDecimal("100.0001")) {
            "Los porcentajes de $label suman ${MoneyMath.formatQuantity(total)} %: no pueden superar 100 %."
        }
    }

    fun validateProduct(row: SyncProductoEntity) {
        require(row.nombre.isNotBlank()) { "Ponle un nombre al producto." }
        // La plantilla también admite cuentas que se siguen solo por saldos.
        require(row.tipo in types || row.fuente == "manual" && row.tipo == "efectivo") {
            "Elige de qué tipo es el producto."
        }
        val source = row.fuente
        require(source != null && source in sources && (row.tipo != "private_equity" || source == "manual")) {
            "Elige de dónde sale el precio."
        }
        require(source == "manual" || !row.codigo.isNullOrBlank()) {
            "Falta el código del producto en ${sources[source]}. Búscalo con el buscador o elige «a mano»."
        }
        require(row.moneda.matches(Regex("[A-Z]{3}|GBp"))) {
            "La divisa «${row.moneda}» no es válida: usa un código de tres letras, como EUR o USD."
        }
        val extra = row.extra?.let { JSONObject(it) } ?: JSONObject()
        if (source == "manual") {
            require(row.codigo.isNullOrBlank() && extra.isNull("respaldo") && extra.isNull("respaldoMoneda"))
        }
        require(extra.isNull("ter") || (extra.optString("ter").toBigDecimalOrNull()?.signum() ?: -1) >= 0) {
            "La comisión anual no puede ser menor que 0."
        }
        extra.optJSONObject("expoManual")?.let { exposure ->
            validateExposure(exposure.optJSONArray("paises"), "países") { it in PAISES.values || it in PAISES_POR_REGION }
            validateExposure(exposure.optJSONArray("sectores"), "sectores") { true }
        }
        require(extra.isNull("riesgo") || (extra.optString("riesgo").toIntOrNull() ?: 0) in 1..7) {
            "El nivel de riesgo va de 1 a 7."
        }
    }

    fun valuation(date: LocalDate, valueMinor: Long, contributedMinor: Long?, today: LocalDate) {
        require(valueMinor >= 0) { "El valor no puede ser menor que 0." }
        require(contributedMinor == null || contributedMinor >= 0) { "Lo aportado no puede ser menor que 0." }
        InvestmentMovementRules.validateDate(date, today)
    }
}

internal fun SyncProductoEntity.monthlyReturns(): Map<String, BigDecimal> {
    val fields = extra?.let { CloudCipher.parseJson(it) as JSONObject }
    val rates = fields?.optJSONObject("rendimientos") ?: return emptyMap()
    return rates.keys().asSequence().associateWith { rates.get(it).toString().toBigDecimal() }
}

internal object MonthlyReturnRules {
    private val minimumUnits = BigDecimal("0.000000001")
    private val monthLabel = DateTimeFormatter.ofPattern("MM/uuuu")
    private const val NEED_TOTAL = "Escribe el total que enseña tu bróker."

    private fun number(text: String): BigDecimal? {
        val digits = text.filterNot { it == '€' || it == '%' }
        if (digits.any { !it.isWhitespace() && it !in '0'..'9' && it !in "+-.," }) return null
        return MoneyMath.parse(digits)
    }

    fun close(product: SyncProductoEntity, month: String): LocalDate {
        require(product.tipo == "private_equity") { "Elige un producto de private equity." }
        val parsed = runCatching { YearMonth.parse(month) }.getOrNull()
        require(parsed != null && parsed.year in 1..9999 && month != "9999-12") { "Elige el mes y el año." }
        return parsed.atEndOfMonth()
    }

    fun replaced(
        product: SyncProductoEntity, month: String, valuations: List<SyncValoracionEntity>,
    ): List<SyncValoracionEntity> {
        val date = close(product, month)
        val range = date.withDayOfMonth(1)..YearMonth.from(date).plusMonths(1).atEndOfMonth()
        val rates = product.monthlyReturns()
        return valuations.filter { row ->
            if (row.productoId != product.id || row.perfilId != product.perfilId) return@filter false
            val day = LocalDate.parse(row.fecha)
            day in range && day != date && (day.dayOfMonth != day.lengthOfMonth() || row.fecha.take(7) !in rates)
        }
    }

    fun calculate(
        product: SyncProductoEntity, month: String, percentage: String, total: String,
        movements: List<SyncMovimientoEntity>, valuations: List<SyncValoracionEntity>, today: LocalDate,
    ): Pair<BigDecimal, Long> {
        val date = close(product, month)
        val rows = movements.filter { it.perfilId == product.perfilId && it.deletedAt == null }
        rows.firstOrNull {
            it.productoId == product.id && (it.tipo == "compra" || it.tipo == "venta") &&
                (it.unidades.toBigDecimalOrNull()?.signum() ?: 0) <= 0
        }?.let {
            val day = LocalDate.ofEpochDay(it.fecha).format(DateTimeFormatter.ofPattern("dd/MM/uuuu"))
            throw IllegalArgumentException("Completa las unidades de la ${it.tipo} del $day.")
        }
        require(date < today.withDayOfMonth(1)) { "Solo puedes anotar meses terminados." }
        val units = mutableMapOf<LocalDate, BigDecimal>()
        fun unitsAt(day: LocalDate) = units.getOrPut(day) { InvestmentMovementRules.unitsAt(product.id, day, rows) }
        require(unitsAt(date) > minimumUnits) { "Al cierre de ${date.format(monthLabel)} no tenías unidades." }
        val raw = percentage.replace('−', '-')
        require(raw.isNotBlank()) { "Falta el porcentaje." }
        val rate = requireNotNull(number(raw)) { "El porcentaje no es un número: «$raw»." }
        require(rate > BigDecimal("-100")) { "El porcentaje tiene que ser mayor que -100." }
        require(rate <= BigDecimal("10000")) { "El porcentaje no puede ser mayor que 10000." }
        val amount = if (total.isBlank()) {
            val values = valuations.filter { it.productoId == product.id && it.perfilId == product.perfilId }
                .associate { LocalDate.parse(it.fecha) to MoneyMath.toDecimal(it.valorMinor ?: 0L, "EUR") }
            estimate(YearMonth.from(date), rate, product.monthlyReturns(), values, ::unitsAt)
        } else {
            val value = requireNotNull(number(total)) { "El total no es un número: «$total»." }
            require(value.signum() > 0) { "El total tiene que ser mayor que 0." }
            value
        }
        val minor = runCatching { MoneyMath.toMinor(amount, "EUR") }.getOrNull()
        require(minor != null && minor in 1L..100_000_000_000_000L) {
            "El valor está fuera de rango. Revisa el porcentaje y el total."
        }
        return rate to minor
    }

    private fun estimate(
        month: YearMonth, rate: BigDecimal, rates: Map<String, BigDecimal>,
        values: Map<LocalDate, BigDecimal>, units: (LocalDate) -> BigDecimal,
    ): BigDecimal {
        fun factor(percent: BigDecimal) = BigDecimal.ONE + percent.movePointLeft(2)
        fun usable(day: LocalDate) = (values[day]?.signum() ?: 0) > 0 && units(day) > minimumUnits
        fun consistent(before: LocalDate, after: LocalDate): Boolean {
            val change = rates[YearMonth.from(after).toString()] ?: return true
            if (!usable(before) || !usable(after)) return true
            val ratio = units(after).divide(units(before), MathContext.DECIMAL128)
            val expected = values.getValue(before) * ratio * factor(change)
            val actual = values.getValue(after)
            val tolerance = BigDecimal("0.05") + actual.movePointLeft(4) + ratio.movePointLeft(2)
            return (actual - expected).abs() <= tolerance
        }
        val previous = month.minusMonths(1).atEndOfMonth()
        val next = month.plusMonths(1).atEndOfMonth()
        val nextRate = rates[month.plusMonths(1).toString()]?.takeIf { usable(next) }
        val neighbor: LocalDate
        val matches: Boolean
        val base: BigDecimal
        if (usable(previous) && (month.minusMonths(1).toString() in rates || nextRate == null)) {
            neighbor = previous
            matches = consistent(month.minusMonths(2).atEndOfMonth(), previous)
            base = values.getValue(previous) * factor(rate)
        } else {
            require(nextRate != null && factor(nextRate).signum() > 0) { NEED_TOTAL }
            neighbor = next
            matches = consistent(next, month.plusMonths(2).atEndOfMonth())
            base = values.getValue(next).divide(factor(nextRate), MathContext.DECIMAL128)
        }
        require(matches) {
            "El valor de ${neighbor.format(monthLabel)} no cuadra con su porcentaje o con las compras. $NEED_TOTAL"
        }
        return (base * units(month.atEndOfMonth())).divide(units(neighbor), MathContext.DECIMAL128)
    }
}
