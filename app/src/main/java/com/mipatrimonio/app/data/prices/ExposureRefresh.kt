package com.mipatrimonio.app.data.prices

import androidx.room.withTransaction
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.db.SyncProductoEntity
import com.mipatrimonio.app.data.sync.LOCAL_PROFILE
import com.mipatrimonio.app.domain.calc.motor.PAISES
import com.mipatrimonio.app.domain.calc.motor.SECTORES
import java.math.BigDecimal
import java.math.RoundingMode.HALF_EVEN
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject

private const val VALID_DAYS = 30L
private const val MAX_SECONDS = 30
private val msCode = Regex("(F0|0P)[A-Z0-9]{6,10}")
private val types = setOf("fondo", "etf", "pension", "otro", "bono")

/** Países y sectores de los productos con código de Morningstar, como `exposicion.py`. Dura treinta días. */
internal class ExposureRefresh(
    private val db: AppDatabase, private val providers: PriceProviderRepository, private val market: MarketHttp,
) {
    suspend fun refresh(today: LocalDate) {
        val provider = DataProvider.MORNINGSTAR
        if (!providers.localOnly() || !providers.load().usable(provider)) return
        val start = System.nanoTime()
        for (product in db.syncDao().productosForBackup(LOCAL_PROFILE)) {
            if (!product.needsExposure(today)) continue
            // Con el servidor lento, lo que falte queda para la siguiente actualización.
            if (System.nanoTime() - start > MAX_SECONDS * 1_000_000_000L) return
            val data = try {
                parseExposure(market.get(url(requireNotNull(product.codigo)), provider, null))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                continue   // se conserva la que hubiera
            }
            save(product, (data ?: JSONObject()).put("consulta", today.toString()))
        }
    }

    private suspend fun save(product: SyncProductoEntity, data: JSONObject) = db.withTransaction {
        val current = db.syncDao().producto(product.id) ?: return@withTransaction
        if (current.deletedAt != null || current.fuente != product.fuente || current.codigo != product.codigo) return@withTransaction
        db.syncDao().upsertProducto(current.copy(extra = current.fields().put("exposicion", data).toString()))
    }

    private fun SyncProductoEntity.fields() = extra?.let(::JSONObject) ?: JSONObject()

    private fun SyncProductoEntity.needsExposure(today: LocalDate): Boolean {
        if (deletedAt != null || fuente != "morningstar" || tipo !in types || codigo?.matches(msCode) != true) return false
        val fields = fields()
        if (fields.optJSONObject("expoManual") != null) return false
        val asked = fields.optJSONObject("exposicion")?.optString("consulta").orEmpty()
        return asked.isEmpty() || LocalDate.parse(asked) <= today.minusDays(VALID_DAYS)
    }

    private fun url(code: String) = "https://${DataProvider.MORNINGSTAR.host}/api/rest.svc/klr5zyak8x/security_details/$code" +
        "?viewId=MFsnapshot&idtype=msid&responseViewFormat=json&languageId=es-ES&currencyId=EUR"
}

/** Null si el producto no publica su composición. */
internal fun parseExposure(body: String): JSONObject? {
    val root = if (body.trimStart().startsWith("[")) JSONArray(body).optJSONObject(0) else JSONObject(body)
    val portfolio = root?.optJSONArray("Portfolios")?.optJSONObject(0) ?: return null
    fun block(key: String, type: String? = null): List<Pair<String, BigDecimal>> {
        val rows = portfolio.optJSONArray(key)?.objects().orEmpty()
        val row = rows.firstOrNull {
            it.optString("SalePosition") == "N" && (type == null || it.isNull("Type") || it.optString("Type") == type)
        }
        return row?.optJSONArray("BreakdownValues")?.objects().orEmpty()
            .map { it.optString("Type") to (it.optString("Value").toBigDecimalOrNull() ?: BigDecimal.ZERO) }
    }
    val countries = normalized(block("CountryExposure", "Equity").map { (code, value) -> (PAISES[code] ?: code) to value })
    val sectors = normalized(block("GlobalStockSectorBreakdown").map { (code, value) -> (SECTORES[code] ?: "Otros") to value })
    val assets = block("AssetAllocations")
    val equity = assets.firstOrNull { it.first == "1" }?.second
    if (countries.length() == 0 && sectors.length() == 0) {
        // Un fondo sin acciones (monetario, renta fija): se sabe que su parte en bolsa es cero.
        val bondsOnly = equity != null && equity < BigDecimal.ONE && assets.any { it.second > BigDecimal.ONE }
        return if (bondsOnly) JSONObject().put("paises", countries).put("sectores", sectors).put("rv", 0) else null
    }
    return JSONObject().put("paises", countries).put("sectores", sectors).apply {
        if (equity != null) put("rv", equity.movePointLeft(2).coerceIn(BigDecimal.ZERO, BigDecimal.ONE).setScale(4, HALF_EVEN))
    }
}

private fun JSONArray.objects() = List(length()) { getJSONObject(it) }

/** De mayor a menor y sumando 100. */
private fun normalized(rows: List<Pair<String, BigDecimal>>): JSONArray {
    val totals = rows.filter { it.second.signum() > 0 }.groupBy({ it.first }, { it.second }).mapValues { (_, v) -> v.reduce(BigDecimal::add) }
    val sum = totals.values.fold(BigDecimal.ZERO, BigDecimal::add)
    return JSONArray().also { json ->
        totals.entries.sortedByDescending { it.value }.forEach { (name, value) ->
            json.put(JSONArray().put(name).put(value.multiply(BigDecimal(100)).divide(sum, 2, HALF_EVEN)))
        }
    }
}
