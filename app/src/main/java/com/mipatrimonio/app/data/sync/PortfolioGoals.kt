package com.mipatrimonio.app.data.sync

import com.mipatrimonio.app.data.db.SyncAjustesEntity
import com.mipatrimonio.app.data.db.SyncDao
import com.mipatrimonio.app.domain.model.MoneyMath
import java.math.BigDecimal
import java.math.RoundingMode.HALF_EVEN
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

/** Los hitos de partida, los mismos que propone la web. */
internal val DEFAULT_MILESTONES = listOf(10000, 25000, 50000, 100000, 250000, 500000, 1000000)

sealed interface FundGoal {
    /** Lo que hay que reunir; null si no cabe en un importe. */
    val totalMinor: Long?

    data class Months(val months: BigDecimal, val monthlyMinor: Long) : FundGoal {
        override val totalMinor get() = runCatching {
            MoneyMath.toMinor(months * MoneyMath.toDecimal(monthlyMinor, "EUR"), "EUR")
        }.getOrNull()
    }
    data class Amount(val amountMinor: Long) : FundGoal {
        override val totalMinor get() = amountMinor
    }
}

/** Los márgenes de partida, en puntos. */
private val WATCH = BigDecimal(3)
private val REBALANCE = BigDecimal(5)

data class AllocationGoal(
    val byProduct: Boolean = false,
    val weights: Map<String, BigDecimal> = emptyMap(),
    val watch: BigDecimal = WATCH,
    val rebalance: BigDecimal = REBALANCE,
    val includeAll: Boolean = false,
    /** Productos metidos o sacados a mano, por encima de la regla general. */
    val counts: Map<String, Boolean> = emptyMap(),
)

data class WealthTarget(val active: Boolean, val amountMinor: Long?, val label: String)

data class Goals(
    val fund: FundGoal? = null,
    val allocation: AllocationGoal? = null,
    val milestonesMinor: List<Long> = DEFAULT_MILESTONES.map { it * 100L },
    val target: WealthTarget? = null,
)

/** Las reglas y los nombres de `almacen.py`: lo guardado aquí tiene la misma forma que los ajustes de la cuenta. */
internal object GoalRules {
    const val MAX_MILESTONES = 20

    fun fund(goal: FundGoal): JSONObject = when (goal) {
        is FundGoal.Months -> {
            val months = goal.months.setScale(1, HALF_EVEN)
            require(months.signum() > 0) { "Escribe cuántos meses de gastos quieres tener." }
            require(months <= BigDecimal(60)) { "Más de 60 meses no parece un fondo de emergencia: revisa el número." }
            require(goal.monthlyMinor > 0) { "Escribe lo que gastas al mes." }
            JSONObject().put("modo", "meses").put("meses", months).put("gastoMensual", euros(goal.monthlyMinor))
        }
        is FundGoal.Amount -> {
            require(goal.amountMinor > 0) { "Escribe el importe del fondo de emergencia." }
            JSONObject().put("modo", "importe").put("importe", euros(goal.amountMinor))
        }
    }

    fun allocation(goal: AllocationGoal): JSONObject {
        require(goal.weights.values.none { it.signum() < 0 }) { "Los porcentajes no pueden ser negativos." }
        val weights = goal.weights.mapValues { it.value.setScale(2, HALF_EVEN) }.filterValues { it.signum() > 0 }
        require(weights.isNotEmpty()) { "Pon el % que quieres en al menos un grupo." }
        val sum = weights.values.reduce(BigDecimal::add)
        require(sumsHundred(sum)) {
            "Los porcentajes suman ${MoneyMath.formatQuantity(sum)} %: tienen que sumar 100 %."
        }
        val watch = goal.watch.takeIf { it.signum() > 0 } ?: WATCH
        val rebalance = goal.rebalance.takeIf { it.signum() > 0 } ?: REBALANCE
        require(rebalance >= watch) { "El margen para rebalancear tiene que ser mayor que el de vigilar." }
        return JSONObject().put("por", if (goal.byProduct) "producto" else "clase").put("pesos", JSONObject().also { json -> weights.forEach(json::put) })
            .put("vigilar", watch).put("rebalancear", rebalance).put("conEfectivo", goal.includeAll).apply {
                if (goal.counts.isNotEmpty()) put("cuenta", JSONObject(goal.counts))
            }
    }

    fun sumsHundred(sum: BigDecimal) = (sum - BigDecimal(100)).abs() <= BigDecimal("0.5")

    fun milestones(amounts: List<Long>): JSONArray {
        val sorted = amounts.distinct().sorted()
        require(sorted.isNotEmpty()) { "Deja al menos un hito." }
        require(sorted.first() > 0) { "Los hitos tienen que ser mayores que 0." }
        require(sorted.size <= MAX_MILESTONES) { "Como mucho, $MAX_MILESTONES hitos." }
        return JSONArray().also { json -> sorted.forEach { json.put(euros(it)) } }
    }

    fun target(goal: WealthTarget): JSONObject {
        require(!goal.active || goal.amountMinor != null) { "Falta el importe del objetivo." }
        require(goal.amountMinor == null || goal.amountMinor > 0) { "El importe del objetivo tiene que ser mayor que 0." }
        val label = goal.label.filterNot { it == '<' || it == '>' }.trim().take(60).ifEmpty { "Mi objetivo" }
        return JSONObject().put("activo", goal.active).put("importe", goal.amountMinor?.let(::euros) ?: JSONObject.NULL)
            .put("etiqueta", label).put("elegido", true)
    }

    fun readTarget(data: JSONObject): WealthTarget? = data.optJSONObject("objetivo")?.let { goal ->
        val amount = if (goal.isNull("importe")) null else goal.minor("importe")
        val legacy = amount == 10_000_000L && !goal.optBoolean("elegido")
        WealthTarget(goal.optBoolean("activo") && !legacy, amount, goal.optString("etiqueta", ""))
    }

    /** La web guarda un objetivo vacío aunque nadie lo haya puesto: ese no cuenta. */
    fun hasOwnTarget(data: JSONObject) =
        data.optJSONObject("objetivo")?.optBoolean("elegido") == true || readTarget(data)?.active == true

    fun read(json: String?): Goals {
        val data = json?.let { CloudCipher.parseJson(it) as JSONObject } ?: return Goals()
        return Goals(
            data.optJSONObject("colchon")?.let { fund ->
                if (fund.optString("modo") == "importe") FundGoal.Amount(fund.minor("importe"))
                else FundGoal.Months(fund.decimal("meses"), fund.minor("gastoMensual"))
            },
            data.optJSONObject("objetivoReparto")?.let { goal ->
                val weights = goal.getJSONObject("pesos")
                val counts = goal.optJSONObject("cuenta") ?: JSONObject()
                AllocationGoal(
                    goal.optString("por") == "producto", weights.keys().asSequence().associateWith { weights.decimal(it) },
                    goal.decimal("vigilar"), goal.decimal("rebalancear"), goal.optBoolean("conEfectivo"),
                    counts.keys().asSequence().associateWith { counts.getBoolean(it) },
                )
            },
            data.optJSONArray("hitos")?.let { list ->
                List(list.length()) { MoneyMath.toMinor(list.getString(it).toBigDecimal(), "EUR") }
            } ?: Goals().milestonesMinor,
            readTarget(data),
        )
    }

    /** Para lo que llega de una copia: tiene que poder leerse y cumplir las reglas. */
    fun validate(json: String) {
        val goals = read(json)
        goals.fund?.let(::fund)
        goals.allocation?.let(::allocation)
        milestones(goals.milestonesMinor)
        val settings = CloudCipher.parseJson(json) as JSONObject
        if (settings.has("objetivo")) {
            val goal = settings.getJSONObject("objetivo")
            require(goal.get("activo") is Boolean && goal.has("importe"))
            if (!goal.isNull("importe")) {
                val value = (goal.get("importe") as Number).toString().toBigDecimal()
                require(value.stripTrailingZeros().scale() <= 2)
            }
            require(!goal.has("elegido") || goal.get("elegido") is Boolean)
            val label = goal.opt("etiqueta")
            require(label == null || label is String && label.length <= 60 && '<' !in label && '>' !in label)
            target(requireNotNull(goals.target))
        }
        validatePeriodicRules(settings)
    }

    private fun euros(minor: Long) = MoneyMath.toDecimal(minor, "EUR")
    private fun JSONObject.decimal(key: String) = getString(key).toBigDecimal()
    private fun JSONObject.minor(key: String) = MoneyMath.toMinor(decimal(key), "EUR")
}

class PortfolioGoals internal constructor(
    private val investments: PortfolioEditor, private val dao: SyncDao, private val now: () -> String,
) {
    suspend fun load(): Goals = GoalRules.read(dao.goalsFor(investments.profile())?.datosJson)

    internal fun observeTarget(profile: String) = dao.observeAjustes(profile).map { row ->
        row?.let { runCatching { GoalRules.readTarget(CloudCipher.parseJson(it.datosJson) as JSONObject) }.getOrNull() }
    }

    suspend fun saveTarget(goal: WealthTarget) = save("objetivo", GoalRules.target(goal))

    suspend fun saveFund(goal: FundGoal?) = save("colchon", goal?.let(GoalRules::fund))
    suspend fun saveAllocation(goal: AllocationGoal?) = save("objetivoReparto", goal?.let(GoalRules::allocation))

    /** Sin importes, vuelven los de partida. */
    suspend fun saveMilestones(amounts: List<Long>?) = save("hitos", amounts?.let(GoalRules::milestones))

    private suspend fun save(key: String, value: Any?) = investments.edit {
        saveSetting(dao, now(), key, value)
    }
}

private suspend fun PortfolioEditor.Edit.saveSetting(dao: SyncDao, at: String, key: String, value: Any?) {
    val data = dao.dataFor(profile)
    data.put(key, value)
    if (data.length() == 0) dao.deleteAjustes(profile)
    else dao.upsertAjustes(SyncAjustesEntity(profile, CloudCipher.queueJson(data), at))
    queue("ajustes_cartera", "$profile:$key", JSONObject().put("datos", JSONObject().put(key, value ?: JSONObject.NULL)))
}

internal suspend fun PortfolioEditor.Edit.savePurchase(dao: SyncDao, at: String, rule: JSONObject) {
    val data = dao.dataFor(profile)
    data.put("periodicas", JSONArray().put(rule).mergedPurchases(data.optJSONArray("periodicas")))
    dao.upsertAjustes(SyncAjustesEntity(profile, CloudCipher.queueJson(data), at))
    queuePurchase(rule)
}

internal suspend fun PortfolioEditor.Edit.queuePurchase(rule: JSONObject) {
    val product = rule.getString("producto")
    val day = rule.getInt("dia")
    val delta = JSONObject().put("periodicas", JSONArray().put(rule))
    queue("ajustes_cartera", "$profile:periodicas:$product:$day", JSONObject().put("datos", delta))
}

/** En `datos` viaja como un ajuste, pero es una orden: quitar ese producto del comparador que haya en la nube. */
internal const val REMOVE_PRODUCT = "quitarProducto"

internal suspend fun PortfolioEditor.Edit.removeFromComparison(dao: SyncDao, at: String, product: String) {
    val data = dao.dataFor(profile)
    if (!data.removeProductWeights(product)) return
    dao.upsertAjustes(SyncAjustesEntity(profile, CloudCipher.queueJson(data), at))
    queue("ajustes_cartera", "$profile:$REMOVE_PRODUCT:$product", JSONObject().put("datos", JSONObject().put(REMOVE_PRODUCT, product)))
}

/** Como `borra_producto` de la web: también quita las carteras comparadas que se quedan vacías. El reparto no se toca. */
internal fun JSONObject.removeProductWeights(product: String): Boolean {
    val rows = optJSONArray("comparador") ?: return false
    var changed = false
    for (index in rows.length() - 1 downTo 0) {
        val row = rows.optJSONObject(index) ?: continue
        val weights = row.optJSONObject("pesos") ?: continue
        if (weights.remove(product) == null) continue
        changed = true
        if (weights.length() == 0 && !row.optBoolean("real")) rows.remove(index)
    }
    return changed
}
