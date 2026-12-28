package com.mipatrimonio.app.data.sync

import com.mipatrimonio.app.data.db.SyncProductoEntity
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.UUID
import org.json.JSONObject

private val types = setOf(
    "fondo", "etf", "accion", "cripto", "commodity", "bono", "pension", "inmueble", "p2p", "private_equity", "otro",
)
private val sources = mapOf(
    "manual" to "Valor anotado a mano", "yahoo" to "Yahoo Finance",
    "morningstar" to "Morningstar", "coingecko" to "CoinGecko",
)

internal object LocalInvestmentRules {
    fun product(input: LocalProduct, old: SyncProductoEntity?, now: String): SyncProductoEntity {
        val name = input.nombre.trim().take(200)
        val privateEquity = input.tipo == "private_equity"
        val source = if (privateEquity) "manual" else input.fuente.ifBlank { "manual" }
        val currency = input.moneda.trim().ifBlank { "EUR" }.let { if (it == "GBp") it else it.uppercase() }
        val code = input.codigo.trim().take(200).takeUnless { source == "manual" }
        val extra = old?.extra?.let { JSONObject(it) } ?: JSONObject()
        fun field(key: String, value: String?) {
            extra.put(key, value?.trim()?.ifBlank { null })
        }
        field("clase", input.clase?.takeIf { it.isNotBlank() } ?: if (privateEquity) "Private equity" else null)
        field("entidad", input.entidad)
        field("gestora", input.gestora)
        field("vivo", input.vivo.takeUnless { privateEquity })
        field("respaldo", input.respaldo.takeUnless { source == "manual" })
        field("respaldoMoneda", input.respaldoMoneda.takeUnless { source == "manual" })
        extra.put("ter", input.ter)
        extra.put("riesgo", input.riesgo)
        if (privateEquity) extra.remove("tipoDetalle")
        return SyncProductoEntity(
            old?.id ?: UUID.randomUUID().toString(), LOCAL_PROFILE, name, input.corto.trim().ifEmpty { name.take(24) },
            input.tipo, currency, input.identificador?.trim()?.ifEmpty { null }, null, now, source,
            extra.nullableString("clase"), extra.nullableString("entidad"), code, extra.toString(),
        ).also(::validateProduct)
    }

    fun validateProduct(row: SyncProductoEntity) {
        require(row.nombre.isNotBlank()) { "Ponle un nombre al producto." }
        require(row.tipo in types) { "Elige de qué tipo es el producto." }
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
        require(extra.isNull("riesgo") || (extra.optString("riesgo").toIntOrNull() ?: 0) in 1..7) {
            "El nivel de riesgo va de 1 a 7."
        }
    }

    fun valuation(date: LocalDate, valueMinor: Long, contributedMinor: Long?, today: LocalDate) {
        require(valueMinor >= 0) { "El valor no puede ser menor que 0." }
        require(contributedMinor == null || contributedMinor >= 0) { "Lo aportado no puede ser menor que 0." }
        val formatted = date.format(DateTimeFormatter.ofPattern("dd/MM/yyyy"))
        require(date <= today) { "La fecha $formatted es futura." }
        require(date.year in 1950..2100) { "La fecha $formatted parece un error." }
    }
}
