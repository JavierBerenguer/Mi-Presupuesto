package com.mipatrimonio.app.data.sync

import com.mipatrimonio.app.data.db.AccountDao
import com.mipatrimonio.app.data.db.SyncAjustesEntity
import com.mipatrimonio.app.data.db.SyncDao
import com.mipatrimonio.app.domain.calc.motor.Envio
import com.mipatrimonio.app.domain.calc.motor.nombreBroker
import com.mipatrimonio.app.domain.calc.motor.unidadesPorCartera
import com.mipatrimonio.app.domain.model.MoneyMath
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode.HALF_EVEN
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.UUID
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

data class Goals(
    val fund: FundGoal? = null,
    val allocation: AllocationGoal? = null,
    val milestonesMinor: List<Long> = DEFAULT_MILESTONES.map { it * 100L },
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

    fun read(json: String?): Goals {
        val data = json?.let(::JSONObject) ?: return Goals()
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
        )
    }

    /** Para lo que llega de una copia: tiene que poder leerse y cumplir las reglas. */
    fun validate(json: String) {
        val goals = read(json)
        goals.fund?.let(::fund)
        goals.allocation?.let(::allocation)
        milestones(goals.milestonesMinor)
    }

    private fun euros(minor: Long) = MoneyMath.toDecimal(minor, "EUR")
    private fun JSONObject.decimal(key: String) = getString(key).toBigDecimal()
    private fun JSONObject.minor(key: String) = MoneyMath.toMinor(decimal(key), "EUR")
}

internal const val MOVES = "traspasosCartera"

data class MoveAccount(val id: String, val name: String, val units: BigDecimal)
data class PortfolioMove(val id: String, val date: LocalDate, val units: BigDecimal, val from: String, val to: String)
data class PortfolioMoves(
    val allowed: Boolean,
    val accounts: List<MoveAccount>,
    val rows: List<PortfolioMove>,
    val names: Map<String, String> = emptyMap(),
)

private fun JSONArray.forProduct(productId: String) = (0 until length()).mapNotNull { i ->
    val row = getJSONObject(i)
    if (row.getString("producto") != productId) return@mapNotNull null
    PortfolioMove(row.getString("id"), LocalDate.parse(row.getString("fecha")),
        row.get("unidades").toString().toBigDecimal(), row.getString("desde"), row.getString("hasta"))
}

class PortfolioGoals internal constructor(
    private val investments: PortfolioEditor, private val dao: SyncDao, private val now: () -> String,
    private val accounts: AccountDao, private val today: () -> LocalDate,
) {
    suspend fun load(): Goals = GoalRules.read(dao.goalsFor(investments.profile())?.datosJson)

    suspend fun saveFund(goal: FundGoal?) = save("colchon", goal?.let(GoalRules::fund))
    suspend fun saveAllocation(goal: AllocationGoal?) = save("objetivoReparto", goal?.let(GoalRules::allocation))

    /** Sin importes, vuelven los de partida. */
    suspend fun saveMilestones(amounts: List<Long>?) = save("hitos", amounts?.let(GoalRules::milestones))

    suspend fun moves(productId: String, date: LocalDate) = investments.read { profile ->
        available(profile, productId, date, dataFor(profile).optJSONArray(MOVES) ?: JSONArray())
    }

    private suspend fun available(profile: String, productId: String, date: LocalDate, list: JSONArray): PortfolioMoves {
        val product = dao.producto(productId)?.takeIf { it.perfilId == profile && it.deletedAt == null }
        val input = taxInput(profile, listOfNotNull(product), dao.movimientosOf(profile).filter {
            it.productoId == productId || it.destinoId == productId
        }, date)
        val item = input.productos.singleOrNull()
        val allowed = item != null && item.fuente != "manual" && input.movimientos.none { it.tipo == "traspaso" }
        val all = accounts.getAllForBackup().filter { it.deletedAt == null && !it.institution.isNullOrBlank() }
        val names = all.associate { SyncRepository.accountIdToRemoteId(it.id) to nombreBroker(it.institution.orEmpty()) }
        val active = all.filterNot { it.archived }.associate {
            val id = SyncRepository.accountIdToRemoteId(it.id)
            id to names.getValue(id)
        }
        val rows = list.forProduct(productId)
        val amounts = if (!allowed || item == null) emptyMap() else input.copy(traspasosCartera = rows.map {
            Envio(productId, it.date.toEpochDay().toInt(), it.from, it.to, it.units.toDouble())
        }).unidadesPorCartera(item, active)
        val options = active.map { (id, name) ->
            MoveAccount(id, name, BigDecimal(amounts[id] ?: 0.0).setScale(10, HALF_EVEN).stripTrailingZeros())
        }
        return PortfolioMoves(allowed, options, rows.sortedByDescending { it.date }, names)
    }

    suspend fun move(productId: String, date: LocalDate, units: BigDecimal, from: String, to: String) = investments.edit {
        val day = date.format(DateTimeFormatter.ofPattern("dd/MM/yyyy"))
        require(date <= today()) { "La fecha $day es futura." }
        require(date.year in 1950..2100) { "La fecha $day parece un error." }
        require(units.signum() > 0) { "La cantidad de unidades tiene que ser mayor que 0." }
        val data = dataFor(profile)
        val list = data.optJSONArray(MOVES) ?: JSONArray()
        val state = available(profile, productId, date, list)
        require(state.allowed) { "Este producto no admite traspasos entre carteras." }
        val source = state.accounts.find { it.id == from }
        val target = state.accounts.find { it.id == to }
        require(source != null && target != null && source.name.uppercase().lowercase() != target.name.uppercase().lowercase()) {
            "Elige dos carteras distintas que sigan disponibles."
        }
        require(units <= source.units) {
            val amount = source.units.round(MathContext(10, HALF_EVEN)).stripTrailingZeros().toPlainString()
            "El $day había $amount unidades en la cartera de origen."
        }
        val id = UUID.randomUUID().toString()
        val row = JSONObject().put("id", id).put("producto", productId)
            .put("fecha", date.toString()).put("unidades", units).put("desde", from).put("hasta", to)
        keep(data.put(MOVES, list.put(row)))
        queueMove(id, row)
    }

    suspend fun deleteMove(id: String) = investments.edit {
        val data = dataFor(profile)
        val rows = data.optJSONArray(MOVES) ?: JSONArray()
        val index = (0 until rows.length()).find { rows.getJSONObject(it).getString("id") == id }
        requireNotNull(index) { "Ese traspaso ya no está anotado." }
        rows.remove(index)
        keep(data.put(MOVES, rows))
        queueMove(id, null)
    }

    private suspend fun PortfolioEditor.Edit.queueMove(id: String, row: JSONObject?) = queue("ajustes_cartera", "$profile:$MOVES:$id",
        JSONObject().put("datos", JSONObject().put(MOVES, JSONObject().put(id, row ?: JSONObject.NULL))))

    private suspend fun dataFor(profile: String) =
        dao.goalsFor(profile)?.datosJson?.let { CloudCipher.parseJson(it) as JSONObject } ?: JSONObject()

    private suspend fun save(key: String, value: Any?) = investments.edit {
        keep(dataFor(profile).put(key, value))
        queue("ajustes_cartera", "$profile:$key", JSONObject().put("datos", JSONObject().put(key, value ?: JSONObject.NULL)))
    }

    private suspend fun PortfolioEditor.Edit.keep(data: JSONObject) {
        if (data.length() == 0) dao.deleteAjustes(profile)
        else {
            dao.upsertAjustes(SyncAjustesEntity(profile, CloudCipher.queueJson(data), now()))
        }
    }
}
