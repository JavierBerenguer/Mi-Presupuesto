package com.mipatrimonio.app.data.sync

import com.mipatrimonio.app.data.db.SyncProductoEntity
import com.mipatrimonio.app.domain.calc.motor.PAISES
import com.mipatrimonio.app.domain.calc.motor.PAISES_POR_REGION
import com.mipatrimonio.app.domain.model.MoneyMath
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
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
    fun leastUsedSlot(products: List<SyncProductoEntity>): Int {
        val counts = IntArray(13)
        for (product in products) {
            if (product.deletedAt != null) continue
            val slot = product.extra?.let(::JSONObject)?.optInt("slot") ?: continue
            if (slot in 1..12) counts[slot]++
        }
        return (1..12).minBy { counts[it] }
    }

    fun product(
        input: LocalProduct, old: SyncProductoEntity?, now: String,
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
        }
        extra.put("ter", input.comision.takeIf { it.isNotBlank() }?.let { text ->
            requireNotNull(MoneyMath.parse(text)) { "La comisión anual no es un porcentaje válido." }.movePointLeft(2)
        })
        // Lo que no se toca se deja como llegó: reescribirlo con otro formato contaría como un cambio.
        val before = old?.toLocalProduct()
        if (before?.largoPlazo != input.largoPlazo) extra.put("largoPlazo", input.largoPlazo)
        extra.put("liquidez", input.liquidez)
        extra.put("riesgo", input.riesgo)
        if (privateEquity) extra.remove("tipoDetalle")
        if (old != null && (old.fuente != source || old.codigo != code)) extra.remove("exposicion")
        // La marca de la web para los productos sin divisa anotada.
        if (old != null && old.moneda != currency) extra.remove("__rumbo_ausentes")
        if (before?.paises != input.paises || before.sectores != input.sectores) {
            val countries = input.paises.filled()
            val sectors = input.sectores.filled()
            extra.put("expoManual", if (countries.isEmpty() && sectors.isEmpty()) null else {
                JSONObject().put("paises", exposure(countries, "países")).put("sectores", exposure(sectors, "sectores"))
            })
        }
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
