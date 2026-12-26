package com.mipatrimonio.app.data.sync

import com.mipatrimonio.app.domain.model.Currencies
import com.mipatrimonio.app.domain.model.MoneyMath
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth

data class PortfolioDetail(
    val date: LocalDate?,
    val names: Map<String, String>,
    val netWorthMinor: Long?,
    val months: List<PortfolioMonth>?,
    val fund: EmergencyFund?,
    val milestones: List<PortfolioMilestone>?,
    val projection: PortfolioProjection?,
    val contributions: PortfolioContributions?,
    val annualReturns: PortfolioAnnualReturns?,
    val indexComparison: PortfolioIndexComparison?,
    val dividends: PortfolioDividends?,
    val fees: PortfolioFees?,
    val allocation: PortfolioAllocation?,
    /** La ficha de cada producto; null si la web que la publicó aún no la manda. */
    val profiles: Map<String, PortfolioProfile>? = null,
)

data class PortfolioMonth(
    val month: YearMonth,
    val startMinor: Long,
    val endMinor: Long,
    val savingsMinor: Long,
    val marketMinor: Long,
    val newMinor: Long,
    val purchasesMinor: Long,
    val salesMinor: Long,
    val returnsMinor: Long,
    val returnRate: BigDecimal?,
    val components: List<PortfolioMonthComponent>,
)

data class PortfolioMonthComponent(
    val id: String,
    val startMinor: Long,
    val endMinor: Long,
    val savingsMinor: Long,
    val marketMinor: Long,
    val newMinor: Long,
    val purchasesMinor: Long,
    val salesMinor: Long,
)

data class EmergencyFund(
    val liquidityMinor: Long,
    val accounts: List<EmergencyFundAccount>,
    val goal: EmergencyFundGoal?,
)

data class EmergencyFundAccount(val id: String, val valueMinor: Long)

enum class EmergencyFundMode { MONTHS, AMOUNT }

data class EmergencyFundGoal(
    val amountMinor: Long,
    val mode: EmergencyFundMode,
    val months: BigDecimal?,
    val monthlyExpenseMinor: Long?,
)

data class PortfolioMilestone(val amountMinor: Long, val date: LocalDate?)

data class PortfolioProjection(val valueMinor: Long, val contributedMinor: Long, val monthlyPaceMinor: Long?)

data class PortfolioContributions(
    val months: List<YearMonth>,
    val totalMinor: List<Long>,
    val products: List<PortfolioContributionSeries>,
    val entries: List<PortfolioContribution>,
)

data class PortfolioContributionSeries(val id: String, val amountsMinor: List<Long>)

data class PortfolioContribution(val date: LocalDate?, val id: String, val amountMinor: Long, val valueMinor: Long?)

data class PortfolioAnnualReturns(
    val years: List<Int>,
    val partial: List<Boolean>,
    val portfolio: List<BigDecimal?>,
    val products: List<PortfolioAnnualProduct>,
)

data class PortfolioAnnualProduct(
    val id: String,
    val returns: List<BigDecimal?>,
    val since: List<LocalDate?>,
    val sold: List<Boolean>,
)

data class PortfolioIndexComparison(
    val irr: BigDecimal?,
    val references: List<PortfolioIndexReference>,
    val risks: List<PortfolioRisk>,
)

data class PortfolioIndexReference(
    val id: String,
    val name: String,
    val detail: String?,
    val irr: BigDecimal?,
    val warning: String?,
)

data class PortfolioRisk(
    val name: String,
    val actual: Boolean,
    val totalReturn: BigDecimal?,
    val cagr: BigDecimal?,
    val volatility: BigDecimal?,
    val sharpe: BigDecimal?,
    val maxDrawdown: BigDecimal?,
    val since: LocalDate?,
    val until: LocalDate?,
)

data class PortfolioDividends(
    val totalMinor: Long,
    val last12MonthsMinor: Long,
    val dividendYield: BigDecimal?,
    val years: List<PortfolioDividendYear>,
    val products: List<PortfolioDividendProduct>,
)

data class PortfolioDividendYear(val year: Int, val amountMinor: Long)

data class PortfolioDividendProduct(
    val id: String,
    val totalMinor: Long,
    val last12MonthsMinor: Long,
    val yieldOnValue: BigDecimal?,
    val yieldOnCost: BigDecimal?,
    val paymentCount: Int,
    val lastPayment: LocalDate?,
)

data class PortfolioFees(
    val annualMinor: Long,
    val baseMinor: Long,
    val weightedTer: BigDecimal?,
    val entries: List<PortfolioFee>,
)

data class PortfolioFee(val name: String, val ter: BigDecimal?, val valueMinor: Long, val annualMinor: Long)

data class PortfolioAllocation(
    val groupBy: PortfolioAllocationGrouping,
    val watchThreshold: BigDecimal?,
    val rebalanceThreshold: BigDecimal?,
    val totalMinor: Long,
    val rows: List<PortfolioAllocationRow>,
    val excludedNames: List<String>,
)

enum class PortfolioAllocationGrouping { PRODUCT, CLASS }
enum class PortfolioAllocationStatus { OK, WATCH, REBALANCE }

data class PortfolioAllocationRow(
    val name: String,
    val valueMinor: Long,
    val currentPercent: BigDecimal?,
    val targetPercent: BigDecimal?,
    val deviationPoints: BigDecimal?,
    val status: PortfolioAllocationStatus,
    val productNames: List<String>,
)

data class PortfolioProfile(
    val priceLabel: String?,
    val unitsLabel: String?,
    /** Etiqueta y texto, ya escritos por la web: ISIN, índice, entidad… */
    val facts: List<Pair<String, String>>,
    val role: String?,
    val indexDetail: String?,
    val ter: BigDecimal?,
    val averagePrice: BigDecimal?,
    val since: LocalDate?,
    /** Lo ya cobrado en ventas y dividendos, menos comisiones, y lo que había costado lo vendido. */
    val realizedMinor: Long,
    val soldCostMinor: Long,
    val rent: PortfolioRent?,
    val windows: Map<PriceWindow, BigDecimal>,
    val curve: List<PortfolioCurvePoint>,
    val inside: PortfolioInside?,
)

data class PortfolioRent(
    val totalMinor: Long, val totalCostMinor: Long, val last12MonthsMinor: Long, val last12MonthsCostMinor: Long,
)

enum class PriceWindow(internal val key: String) {
    MONTH("1m"), THREE_MONTHS("3m"), SIX_MONTHS("6m"), YEAR_TO_DATE("ytd"), YEAR("1a")
}

data class PortfolioCurvePoint(
    val date: LocalDate, val valueMinor: Long?, val contributedMinor: Long?, val price: BigDecimal?,
)

data class PortfolioInside(
    val date: LocalDate?, val source: String?, val companies: Int?, val top: List<ExposureHolding>,
)

data class ExposureHolding(val name: String, val percent: BigDecimal)

internal object PortfolioDetailParser {
    fun parse(detail: JSONObject?): PortfolioDetail? {
        if (detail == null || detail.block { decimal("version").compareTo(BigDecimal.ONE) } != 0) return null
        return PortfolioDetail(
            date = detail.block { nullableDate("fecha") },
            names = detail.block {
                val names = getJSONObject("nombres")
                names.keys().asSequence().associateWith { names.text(it) }
            }.orEmpty(),
            netWorthMinor = detail.block { nullableMinor("patrimonio") },
            months = detail.block { rows("mes") { month() } },
            fund = detail.block { getJSONObject("fondo").fund() },
            milestones = detail.block {
                rows("hitos") { PortfolioMilestone(minor("importe"), nullableDate("fecha")) }
            },
            projection = detail.block {
                with(getJSONObject("proyeccion")) {
                    PortfolioProjection(minor("valor"), minor("aportado"), nullableMinor("ritmoMensual"))
                }
            },
            contributions = detail.block { getJSONObject("aportaciones").contributions() },
            annualReturns = detail.block { getJSONObject("anual").annualReturns() },
            indexComparison = detail.block { getJSONObject("indexado").indexComparison() },
            dividends = detail.block { getJSONObject("dividendos").dividends() },
            fees = detail.block { getJSONObject("comisiones").fees() },
            allocation = detail.block { getJSONObject("reparto").allocation() },
            profiles = detail.block { getJSONObject("fichas").profiles() },
        )
    }

    private fun JSONObject.month() = PortfolioMonth(
        month = YearMonth.parse(text("mes")),
        startMinor = minor("inicio"),
        endMinor = minor("fin"),
        savingsMinor = minor("ahorro"),
        marketMinor = minor("mercado"),
        newMinor = minor("nuevo"),
        purchasesMinor = minor("compras"),
        salesMinor = minor("ventas"),
        returnsMinor = minor("rendimientos"),
        returnRate = nullableDecimal("rentabilidad"),
        components = rows("componentes") {
            PortfolioMonthComponent(
                id = text("id"),
                startMinor = minor("inicio"),
                endMinor = minor("fin"),
                savingsMinor = minor("ahorro"),
                marketMinor = minor("mercado"),
                newMinor = minor("nuevo"),
                purchasesMinor = minor("compras"),
                salesMinor = minor("ventas"),
            )
        },
    )

    private fun JSONObject.fund() = EmergencyFund(
        liquidityMinor = minor("liquidez"),
        accounts = rows("cuentas") { EmergencyFundAccount(text("id"), minor("valor")) },
        goal = get("objetivo").unlessNull { (it as JSONObject).fundGoal() },
    )

    private fun JSONObject.fundGoal(): EmergencyFundGoal {
        val mode = when (text("modo")) {
            "meses" -> EmergencyFundMode.MONTHS
            "importe" -> EmergencyFundMode.AMOUNT
            else -> error("modo")
        }
        val amount = minor("importe")
        val months = nullableDecimal("meses")
        val expense = nullableMinor("gastoMensual")
        require(amount > 0L)
        if (mode == EmergencyFundMode.MONTHS) {
            require(months != null && months.signum() > 0 && expense != null && expense > 0L)
        }
        return EmergencyFundGoal(amount, mode, months, expense)
    }

    private fun JSONObject.contributions(): PortfolioContributions {
        val months = list("meses") { YearMonth.parse(it as String) }
        val total = list("total", ::money)
        val products = rows("productos") { PortfolioContributionSeries(text("id"), list("importes", ::money)) }
        val entries = rows("lista") {
            PortfolioContribution(nullableDate("fecha"), text("id"), minor("importe"), nullableMinor("valor"))
        }
        require(total.size == months.size && products.all { it.amountsMinor.size == months.size })
        return PortfolioContributions(months, total, products, entries)
    }

    private fun JSONObject.annualReturns(): PortfolioAnnualReturns {
        val years = list("anos") { number(it).intValueExact() }
        val partial = list("parcial") { it as Boolean }
        val portfolio = list("cartera") { it.unlessNull(::number) }
        val products = rows("productos") {
            PortfolioAnnualProduct(
                id = text("id"),
                returns = list("valores") { it.unlessNull(::number) },
                since = list("desde") { it.unlessNull { date -> LocalDate.parse(date as String) } },
                sold = list("vendido") { it as Boolean },
            )
        }
        require(partial.size == years.size && portfolio.size == years.size)
        require(products.all {
            it.returns.size == years.size && it.since.size == years.size && it.sold.size == years.size
        })
        return PortfolioAnnualReturns(years, partial, portfolio, products)
    }

    private fun JSONObject.indexComparison() = PortfolioIndexComparison(
        irr = nullableDecimal("tuTir"),
        references = rows("referencias") {
            PortfolioIndexReference(
                text("id"), text("nombre"), nullableText("detalle"), nullableDecimal("tir"), nullableText("aviso"),
            )
        },
        risks = rows("riesgo") {
            PortfolioRisk(
                name = text("nombre"),
                actual = get("real") as Boolean,
                totalReturn = nullableDecimal("rentTotal"),
                cagr = nullableDecimal("cagr"),
                volatility = nullableDecimal("vol"),
                sharpe = nullableDecimal("sharpe"),
                maxDrawdown = nullableDecimal("maxDD"),
                since = nullableDate("desde"),
                until = nullableDate("hasta"),
            )
        },
    )

    private fun JSONObject.dividends() = PortfolioDividends(
        totalMinor = minor("total"),
        last12MonthsMinor = minor("ultimos12"),
        dividendYield = nullableDecimal("rentabilidad"),
        years = list("porAno") {
            val row = it as JSONArray
            require(row.length() == 2)
            PortfolioDividendYear((row.get(0) as String).toInt(), money(row.get(1)))
        },
        products = rows("productos") {
            PortfolioDividendProduct(
                id = text("id"),
                totalMinor = minor("total"),
                last12MonthsMinor = minor("ultimos12"),
                yieldOnValue = nullableDecimal("sobreValor"),
                yieldOnCost = nullableDecimal("sobreCoste"),
                paymentCount = decimal("cobros").intValueExact(),
                lastPayment = nullableDate("ultimo"),
            )
        },
    )

    private fun JSONObject.fees() = PortfolioFees(
        annualMinor = minor("anual"),
        baseMinor = minor("base"),
        weightedTer = nullableDecimal("terPonderado"),
        entries = rows("lineas") { PortfolioFee(text("nombre"), nullableDecimal("ter"), minor("valor"), minor("anual")) },
    )

    private fun JSONObject.allocation() = PortfolioAllocation(
        groupBy = when (text("por")) {
            "producto" -> PortfolioAllocationGrouping.PRODUCT
            "clase" -> PortfolioAllocationGrouping.CLASS
            else -> error("por")
        },
        watchThreshold = nullableDecimal("vigilar"),
        rebalanceThreshold = nullableDecimal("rebalancear"),
        totalMinor = minor("total"),
        rows = rows("filas") {
            PortfolioAllocationRow(
                name = text("nombre"),
                valueMinor = minor("valor"),
                currentPercent = nullableDecimal("ahora"),
                targetPercent = nullableDecimal("objetivo"),
                deviationPoints = nullableDecimal("desviacion"),
                status = when (text("estado")) {
                    "ok" -> PortfolioAllocationStatus.OK
                    "vigilar" -> PortfolioAllocationStatus.WATCH
                    "rebalancear" -> PortfolioAllocationStatus.REBALANCE
                    else -> error("estado")
                },
                productNames = list("productos") { it as String },
            )
        },
        excludedNames = list("fuera") { it as String },
    )

    /** Una ficha que no se entiende se omite sin afectar a las demás. */
    private fun JSONObject.profiles(): Map<String, PortfolioProfile> {
        val dates = list("fechas") { LocalDate.parse(it as String) }
        return rows("productos") { block { text("id") to profile(dates) } }.filterNotNull().toMap()
    }

    private fun JSONObject.profile(dates: List<LocalDate>) = PortfolioProfile(
        priceLabel = nullableText("etqPrecio"),
        unitsLabel = nullableText("etqUnidades"),
        facts = list("datos") { (it as JSONArray).getString(0) to it.getString(1) },
        role = nullableText("papel"),
        indexDetail = nullableText("indiceDetalle"),
        ter = nullableDecimal("ter"),
        averagePrice = nullableDecimal("precioMedio"),
        since = nullableDate("desde"),
        realizedMinor = nullableMinor("realizado") ?: 0L,
        soldCostMinor = nullableMinor("costeVendido") ?: 0L,
        rent = optJSONObject("alquiler")?.run { PortfolioRent(minor("cobrado"), minor("gastos"), minor("cobrado12"), minor("gastos12")) },
        windows = getJSONObject("ventanas").run {
            PriceWindow.entries.filter { has(it.key) }.associateWith { decimal(it.key) }
        },
        curve = optJSONObject("serie")?.curve(dates).orEmpty(),
        inside = optJSONObject("dentro")?.run {
            PortfolioInside(
                date = nullableDate("fecha"),
                source = nullableText("fuente"),
                companies = nullableDecimal("empresas")?.toInt(),
                top = list("principales") { (it as JSONArray).run { ExposureHolding(getString(0), number(get(1))) } },
            )
        },
    )

    private fun JSONObject.curve(dates: List<LocalDate>): List<PortfolioCurvePoint> {
        fun <T> series(key: String, read: (Any) -> T): List<T?>? =
            if (isNull(key)) null else list(key) { it.unlessNull(read) }
        val shown = dates.drop(getInt("inicio"))
        val values = series("valor", ::money)
        val contributed = series("aportado", ::money)
        val prices = series("precio", ::number)
        require(listOfNotNull(values, contributed, prices).all { it.size == shown.size }) { "serie" }
        return shown.mapIndexed { i, date -> PortfolioCurvePoint(date, values?.get(i), contributed?.get(i), prices?.get(i)) }
    }

    private inline fun <T> JSONObject.block(read: JSONObject.() -> T): T? = runCatching { read() }.getOrNull()

    private inline fun <T> JSONObject.rows(key: String, read: JSONObject.() -> T): List<T> =
        list(key) { (it as JSONObject).read() }

    private inline fun <T> JSONObject.list(key: String, read: (Any) -> T): List<T> {
        val array = getJSONArray(key)
        return List(array.length()) { read(array.get(it)) }
    }

    private inline fun <T> Any.unlessNull(read: (Any) -> T): T? = if (this === JSONObject.NULL) null else read(this)

    private fun JSONObject.text(key: String) = get(key) as String
    private fun JSONObject.nullableText(key: String) = get(key).unlessNull { it as String }
    private fun JSONObject.nullableDate(key: String) = nullableText(key)?.let(LocalDate::parse)
    private fun JSONObject.decimal(key: String) = number(get(key))
    private fun JSONObject.nullableDecimal(key: String) = get(key).unlessNull(::number)
    private fun JSONObject.minor(key: String) = money(get(key))
    private fun JSONObject.nullableMinor(key: String) = get(key).unlessNull(::money)
    private fun number(value: Any): BigDecimal = (value as Number).toString().toBigDecimal()
    private fun money(value: Any): Long = MoneyMath.toMinor(number(value), Currencies.EUR)
}
