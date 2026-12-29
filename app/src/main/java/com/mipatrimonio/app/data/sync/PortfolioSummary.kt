package com.mipatrimonio.app.data.sync

import com.mipatrimonio.app.domain.calc.PortfolioFlow
import com.mipatrimonio.app.domain.model.MoneyMath
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.Instant

data class PortfolioTotal(val valueMinor: Long, val contributedMinor: Long, val gainMinor: Long, val returnRate: BigDecimal, val irr: BigDecimal?, val realizedMinor: Long)
data class PortfolioClass(val name: String, val valueMinor: Long, val weight: BigDecimal)
data class PortfolioProduct(
    val id: String, val name: String, val type: String, val valueMinor: Long,
    val contributedMinor: Long, val gainMinor: Long, val returnRate: BigDecimal,
    val irr: BigDecimal?, val units: BigDecimal, val priceMinor: Long?, val weight: BigDecimal,
    /** Precio sin redondear a céntimos, para lo que cotiza muy barato. */
    val price: BigDecimal? = priceMinor?.let { BigDecimal.valueOf(it, 2) },
    val exposure: PortfolioExposure? = null,
) {
    val hasUnknownContributed: Boolean get() = valueMinor > 0L && contributedMinor <= 0L
}
data class ExposureFraction(val name: String, val fraction: BigDecimal)
data class PortfolioExposure(
    val regions: List<ExposureFraction>,
    val countries: List<ExposureFraction>,
    val sectors: List<ExposureFraction>,
)
data class PortfolioIndex(val id: String, val name: String, val levels: List<BigDecimal>)
data class PortfolioComparison(
    val dates: List<LocalDate>,
    /** Último valor publicado de todo lo invertido, para sumar lo que cambien los precios del móvil. */
    val publishedValue: BigDecimal,
    val comparableValues: List<BigDecimal>,
    val flows: List<PortfolioFlow>,
    val indices: List<PortfolioIndex>,
)
data class PortfolioHistoryPoint(val date: LocalDate, val investmentMinor: Long)
enum class PortfolioSource { OWN, PUBLISHED }

data class PortfolioSummary(
    val generated: String, val currency: String, val total: PortfolioTotal,
    val classes: List<PortfolioClass>, val products: List<PortfolioProduct>, val warnings: List<String>,
    val history: List<PortfolioHistoryPoint>? = null,
    val pricesUpdated: String? = null,
    val localPricesAt: Instant? = null,
    val localMarketDates: Map<String, LocalDate> = emptyMap(),
    /** Vacío si solo hay una cartera o el ordenador aún no las publica. */
    val portfolios: List<Portfolio> = emptyList(),
    val comparison: PortfolioComparison? = null,
    val detail: PortfolioDetail? = null,
    val pendingOperations: Int = 0,
    val source: PortfolioSource = PortfolioSource.PUBLISHED,
) {
    val isOwn get() = source == PortfolioSource.OWN
}
/** Una cartera es el resumen de lo que hay en un mismo bróker. */
data class Portfolio(val name: String, val summary: PortfolioSummary)

sealed interface PortfolioSummaryResult {
    data class Success(val summary: PortfolioSummary) : PortfolioSummaryResult
    data class Error(val message: String) : PortfolioSummaryResult
}

object PortfolioSummaryParser {
    fun parse(json: String): PortfolioSummaryResult = runCatching {
        val root = CloudCipher.parseJson(json) as JSONObject
        require(root.optInt("version", -1) == 1) { "La versión del resumen no es compatible" }
        val totalJson = root.getJSONObject("total")
        val array = root.getJSONArray("productos")
        val excludedProducts = buildList {
            repeat(array.length()) { index ->
                val value = array.getJSONObject(index)
                if (value.getString("id").startsWith("cuenta_app:")) add(value)
            }
        }
        val rawProducts = buildList {
            repeat(array.length()) { index ->
                val value = array.getJSONObject(index)
                if (!value.getString("id").startsWith("cuenta_app:")) add(value)
            }
        }
        val excludedValue = excludedProducts.fold(0L) { sum, value -> Math.addExact(sum, value.moneyMinor("valor")) }
        val portfolioValue = Math.subtractExact(totalJson.moneyMinor("valor"), excludedValue)
        val products = rawProducts.map { value ->
            val productValue = value.moneyMinor("valor")
            PortfolioProduct(
                value.getString("id"), value.getString("nombre"), value.getString("tipo"), productValue,
                value.moneyMinor("aportado"), value.moneyMinor("ganancia"), value.decimal("rentabilidad"),
                value.nullableDecimal("tir"), value.decimal("unidades"),
                value.nullableDecimal("precio")?.let { MoneyMath.toMinor(it, "EUR") },
                weight(productValue, portfolioValue), value.nullableDecimal("precio"),
                exposure = value.optJSONObject("reparto")?.validExposure(),
            )
        }
        val excludedByClass = excludedProducts.groupBy { it.getString("tipo") }
            .mapValues { (_, values) -> values.fold(0L) { sum, item -> Math.addExact(sum, item.moneyMinor("valor")) } }
        val classesJson = root.optJSONArray("porClase") ?: JSONArray()
        val classes = buildList {
            repeat(classesJson.length()) { index ->
                val value = classesJson.getJSONObject(index)
                val name = value.getString("clase")
                val classValue = Math.subtractExact(value.moneyMinor("valor"), excludedByClass[name] ?: 0L)
                if (classValue != 0L) add(PortfolioClass(name, classValue, weight(classValue, portfolioValue)))
            }
        }.sortedByDescending(PortfolioClass::valueMinor)
        val warnings = root.optJSONArray("avisos")
        val series = root.optJSONObject("serie")
        val history = series?.validHistory()
        val summary = PortfolioSummary(
            root.getString("generado"), root.optString("moneda", "EUR"),
            PortfolioTotal(
                portfolioValue, totalJson.moneyMinor("aportado"), totalJson.moneyMinor("ganancia"),
                totalJson.decimal("rentabilidad"), totalJson.nullableDecimal("tir"), totalJson.moneyMinor("realizado"),
            ),
            classes, products,
            buildList { if (warnings != null) repeat(warnings.length()) { add(warnings.getString(it)) } },
            history,
            root.optString("preciosActualizados").takeIf { it.isNotBlank() && it != "null" },
            comparison = totalJson.validComparison(series, series?.optJSONArray("fechas"), root.validIndices()),
        )
        // Las carteras son un añadido: si vienen mal, el total se sigue viendo.
        summary.copy(
            portfolios = runCatching { root.portfolios(summary, series) }.getOrDefault(emptyList()),
            detail = PortfolioDetailParser.parse(root.optJSONObject("detalle")),
        )
    }.fold(
        onSuccess = { PortfolioSummaryResult.Success(it) },
        onFailure = { PortfolioSummaryResult.Error(it.message ?: "El resumen de las inversiones está incompleto") },
    )

    private fun JSONObject.portfolios(whole: PortfolioSummary, wholeSeries: JSONObject?): List<Portfolio> {
        val array = optJSONArray("carteras") ?: return emptyList()
        val catalog = whole.products.associateBy(PortfolioProduct::id)
        return List(array.length()) { index ->
            val item = array.getJSONObject(index)
            val value = item.moneyMinor("valor")
            val productsJson = item.getJSONArray("productos")
            val products = List(productsJson.length()) { position ->
                val part = productsJson.getJSONObject(position)
                val partValue = part.moneyMinor("valor")
                val contributed = part.nullableMoneyMinor("aportado") ?: 0L
                val gain = part.nullableMoneyMinor("ganancia") ?: 0L
                catalog.getValue(part.getString("id")).copy(
                    valueMinor = partValue, contributedMinor = contributed, gainMinor = gain,
                    returnRate = if (contributed > 0L) weight(gain, contributed) else BigDecimal.ZERO,
                    irr = null, units = part.decimal("unidades"), weight = weight(partValue, value),
                )
            }
            val classesJson = item.getJSONArray("porClase")
            val classes = List(classesJson.length()) { position ->
                val part = classesJson.getJSONObject(position)
                val classValue = part.moneyMinor("valor")
                PortfolioClass(part.getString("clase"), classValue, weight(classValue, value))
            }.filter { it.valueMinor != 0L }.sortedByDescending(PortfolioClass::valueMinor)
            val series = item.optJSONObject("serie")
            val dates = series?.optJSONArray("fechas") ?: wholeSeries?.optJSONArray("fechas")
            Portfolio(
                item.getString("nombre"),
                whole.copy(
                    total = PortfolioTotal(
                        value, item.nullableMoneyMinor("aportado") ?: 0L, item.nullableMoneyMinor("ganancia") ?: 0L,
                        item.nullableDecimal("rentabilidad") ?: BigDecimal.ZERO, item.nullableDecimal("tir"),
                        item.moneyMinor("realizado"),
                    ),
                    classes = classes, products = products,
                    comparison = item.validComparison(series, dates, whole.comparison?.indices.orEmpty()),
                    history = series?.validHistory(dates)
                        ?.dropWhile { it.investmentMinor == 0L }, // Antes de la primera compra no hay curva.
                ),
            )
        }
    }

    internal fun weight(value: Long, total: Long): BigDecimal = if (total == 0L) BigDecimal.ZERO else
        BigDecimal.valueOf(value).divide(BigDecimal.valueOf(total), 10, RoundingMode.HALF_EVEN)
    private fun JSONObject.moneyMinor(name: String) = MoneyMath.toMinor(decimal(name), "EUR")
    private fun JSONObject.decimal(name: String) = BigDecimal(get(name).toString())
    private fun JSONObject.nullableDecimal(name: String): BigDecimal? = if (!has(name) || isNull(name)) null else decimal(name)

    private fun JSONObject.nullableMoneyMinor(name: String): Long? = nullableDecimal(name)?.let { MoneyMath.toMinor(it, "EUR") }

    private fun JSONObject.validExposure(): PortfolioExposure? = runCatching {
        PortfolioExposure(fractions("regiones"), fractions("paises"), fractions("sectores"))
    }.getOrNull()

    private fun JSONObject.fractions(key: String): List<ExposureFraction> {
        val rows = getJSONArray(key)
        val fractions = List(rows.length()) { index ->
            val row = rows.getJSONArray(index)
            require(row.length() == 2)
            val name = row.get(0) as String
            val fraction = BigDecimal((row.get(1) as Number).toString())
            require(name.isNotBlank() && fraction in BigDecimal.ZERO..BigDecimal.ONE)
            ExposureFraction(name, fraction)
        }
        // El publicador admite un resto de hasta una millonésima.
        require((fractions.sumOf { it.fraction } - BigDecimal.ONE).abs() <= BigDecimal("0.000001001"))
        return fractions
    }

    /** Los flujos y la serie propia van en el total o en cada cartera; los índices, una sola vez en la raíz. */
    private fun JSONObject.validComparison(
        series: JSONObject?, dates: JSONArray?, indices: List<PortfolioIndex>,
    ): PortfolioComparison? = runCatching {
        require(series != null && dates != null)
        val days = List(dates.length()) { LocalDate.parse(dates.getString(it)) }
        require(days.isNotEmpty() && days.zipWithNext().all { (first, second) -> first < second })
        val flowRows = getJSONArray("flujos")
        val flows = List(flowRows.length()) { index ->
            val row = flowRows.getJSONArray(index)
            PortfolioFlow(LocalDate.parse(row.getString(0)), row.decimalAt(1))
        }
        val investments = series.getJSONArray("inversion").decimals()
        val comparable = optJSONArray("serieComparable")?.decimals() ?: investments
        require(flows.isNotEmpty() && investments.size == days.size && comparable.size == days.size)
        PortfolioComparison(days, investments.last(), comparable, flows, indices.filter { it.levels.size == days.size })
    }.getOrNull()

    private fun JSONObject.validIndices(): List<PortfolioIndex> {
        val published = optJSONObject("comparacion")?.takeIf { it.optInt("version") == 2 }
        val array = published?.optJSONArray("referencias") ?: return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            runCatching {
                val item = array.getJSONObject(index)
                val id = item.getString("id")
                val levels = item.getJSONArray("indice").decimals()
                require(levels.all { it.signum() > 0 })
                PortfolioIndex(id, if (id == "6040") "60/40" else item.getString("nombre"), levels)
            }.getOrNull()
        }
    }

    private fun JSONArray.decimals(): List<BigDecimal> = List(length()) { decimalAt(it) }

    private fun JSONArray.decimalAt(index: Int): BigDecimal = get(index).toString().toBigDecimal()

    private fun JSONObject.validHistory(dates: JSONArray? = optJSONArray("fechas")): List<PortfolioHistoryPoint>? {
        if (dates == null) return null
        val investments = optJSONArray("inversion") ?: return null
        if (dates.length() == 0 || dates.length() != investments.length()) return null
        return runCatching {
            buildList {
                repeat(dates.length()) { index ->
                    add(
                        PortfolioHistoryPoint(
                            date = LocalDate.parse(dates.getString(index)),
                            investmentMinor = MoneyMath.toMinor(BigDecimal(investments.get(index).toString()), "EUR"),
                        ),
                    )
                }
            }.sortedBy(PortfolioHistoryPoint::date)
        }.getOrNull()
    }
}
