package com.mipatrimonio.app.data.prices

import org.json.JSONArray
import org.json.JSONObject

enum class ProviderKey { NONE, OPTIONAL, REQUIRED }

/** Mismo catálogo que rumbo-main/app/proveedores.py; el orden es el de fábrica. */
enum class DataProvider(
    val id: String, val label: String, val host: String, val website: String,
    val key: ProviderKey = ProviderKey.NONE, val keyField: String = "", val keyInHeader: Boolean = false,
    val dailyLimit: Int? = null,
) {
    YAHOO("yahoo", "Yahoo Finance", "query1.finance.yahoo.com", "https://finance.yahoo.com/"),
    MORNINGSTAR("morningstar", "Morningstar", "lt.morningstar.com", "https://www.morningstar.com/"),
    COINGECKO("coingecko", "CoinGecko", "api.coingecko.com", "https://www.coingecko.com/en/api",
        ProviderKey.OPTIONAL, "x-cg-demo-api-key", keyInHeader = true),
    EODHD("eodhd", "EODHD", "eodhd.com", "https://eodhd.com/",
        ProviderKey.REQUIRED, "api_token", dailyLimit = 20),
    ALPHAVANTAGE("alphavantage", "Alpha Vantage", "www.alphavantage.co", "https://www.alphavantage.co/support/#api-key",
        ProviderKey.REQUIRED, "apikey", dailyLimit = 25),
    FRANKFURTER("frankfurter", "Frankfurter", "api.frankfurter.dev", "https://frankfurter.dev/"),
    ;

    /** Solo se consulta si falla el principal. */
    val reserve: Boolean get() = ReserveSource.of(this) != null

    companion object {
        fun of(id: String): DataProvider? = entries.firstOrNull { it.id == id }
    }
}

/** La clave de un proveedor: nunca se escribe en un texto. */
class ProviderSecret(val value: String) {
    override fun toString() = "ProviderSecret(oculta)"
    override fun equals(other: Any?) = other is ProviderSecret && other.value == value
    override fun hashCode() = value.hashCode()
}

data class ProviderSetting(val active: Boolean, val order: Int, val secret: ProviderSecret? = null)

data class ProviderSettings(private val values: Map<DataProvider, ProviderSetting> = emptyMap()) {
    operator fun get(provider: DataProvider): ProviderSetting =
        values[provider] ?: ProviderSetting(provider.key != ProviderKey.REQUIRED, provider.ordinal)

    /** En uso: no necesita clave o ya la tiene. */
    fun available(provider: DataProvider) = provider.key != ProviderKey.REQUIRED || get(provider).secret != null
    fun usable(provider: DataProvider) = get(provider).active && available(provider)
    fun reserves() = DataProvider.entries.filter { it.reserve }.sortedBy { get(it).order }
    fun with(changes: Map<DataProvider, ProviderSetting>) = ProviderSettings(values + changes)

    fun toJson(): String = JSONArray(values.map { (provider, setting) ->
        JSONObject().put("proveedor", provider.id).put("activo", setting.active).put("orden", setting.order)
            .put("clave", setting.secret?.value ?: JSONObject.NULL)
    }).toString()

    companion object {
        /** Lee filas de `proveedores_datos`; las desconocidas o incompletas se ignoran. */
        fun fromJson(body: String): ProviderSettings {
            val rows = JSONArray(body)
            val defaults = ProviderSettings()
            return ProviderSettings((0 until rows.length()).mapNotNull { index ->
                val row = rows.optJSONObject(index) ?: return@mapNotNull null
                val provider = DataProvider.of(row.optString("proveedor")) ?: return@mapNotNull null
                val secret = if (provider.key == ProviderKey.NONE || row.isNull("clave")) null
                else row.optString("clave").takeIf(String::isNotBlank)?.let(::ProviderSecret)
                provider to ProviderSetting(row.optBoolean("activo", defaults[provider].active), row.optInt("orden", provider.ordinal), secret)
            }.toMap())
        }
    }
}

enum class ProviderFailure { KEY, LIMIT, NETWORK, NO_DATA, REFUSED }

class ProviderException(val failure: ProviderFailure, val status: Int? = null) : Exception("El proveedor no ha dado datos: $failure")

internal fun failureOf(status: Int): ProviderFailure = when {
    status == 401 || status == 403 -> ProviderFailure.KEY
    status == 402 || status == 429 -> ProviderFailure.LIMIT
    status >= 500 || status in 300..399 || status == 408 -> ProviderFailure.NETWORK
    else -> ProviderFailure.NO_DATA
}

/** Algunos proveedores avisan del límite o de la clave con una respuesta correcta y un mensaje. */
internal fun failureOf(body: String): ProviderFailure {
    val json = runCatching { JSONObject(body) }.getOrNull()
        ?: return if (runCatching { JSONArray(body) }.isSuccess) ProviderFailure.NO_DATA else ProviderFailure.REFUSED
    val text = listOf("Information", "Note", "Error Message", "message", "error")
        .filter(json::has).joinToString(" ") { json.opt(it)?.toString().orEmpty() }.lowercase()
    return when {
        listOf("limit", "frequency", "too many", "quota").any(text::contains) -> ProviderFailure.LIMIT
        listOf("api key", "api_key", "api token", "api_token", "apikey", "unauthorized", "authentication").any(text::contains) -> ProviderFailure.KEY
        else -> ProviderFailure.NO_DATA
    }
}
