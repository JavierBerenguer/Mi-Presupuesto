package com.mipatrimonio.app.data.sync

import com.mipatrimonio.app.data.db.AccountDao
import com.mipatrimonio.app.data.db.SyncAjustesEntity
import com.mipatrimonio.app.data.db.SyncDao
import com.mipatrimonio.app.domain.calc.motor.Envio
import com.mipatrimonio.app.domain.calc.motor.clave
import com.mipatrimonio.app.domain.calc.motor.nombreBroker
import com.mipatrimonio.app.domain.calc.motor.unidadesPorCartera
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode.HALF_EVEN
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import org.json.JSONObject

internal const val MOVES = "traspasosCartera"

data class MoveAccount(val id: String, val name: String, val units: BigDecimal)
data class PortfolioMove(
    val id: String, val date: LocalDate, val units: BigDecimal, val from: String, val to: String, val productId: String,
) {
    internal fun toEngine() = Envio(productId, date.toEpochDay().toInt(), from, to, units.toDouble())
}
data class PortfolioMoves(
    val allowed: Boolean,
    val accounts: List<MoveAccount>,
    val rows: List<PortfolioMove>,
    val names: Map<String, String> = emptyMap(),
)

internal fun JSONObject.moveRows(): List<JSONObject> {
    if (isNull(MOVES)) return emptyList()
    val list = getJSONArray(MOVES)
    return List(list.length()) { list.getJSONObject(it) }
}

internal fun JSONObject.readMoves() = moveRows().map { row ->
    PortfolioMove(row.getString("id"), LocalDate.parse(row.getString("fecha")),
        row.get("unidades").toString().toBigDecimal(), row.getString("desde"), row.getString("hasta"),
        row.getString("producto"))
}

internal suspend fun PortfolioEditor.Edit.queueMove(id: String, delta: JSONObject) =
    queue("ajustes_cartera", "$profile:$MOVES:$id", JSONObject().put("datos", JSONObject().put(MOVES, delta)))

internal suspend fun SyncDao.dataFor(profile: String, fallback: JSONObject = JSONObject()) =
    goalsFor(profile)?.datosJson?.let { CloudCipher.parseJson(it) as JSONObject } ?: fallback

class PortfolioAccountMoves internal constructor(
    private val investments: PortfolioEditor, private val dao: SyncDao, private val now: () -> String,
    private val accounts: AccountDao, private val today: () -> LocalDate,
) {
    fun observe(productId: String, date: LocalDate): Flow<PortfolioMoves> = flow {
        val profile = investments.profile()
        emitAll(combine(dao.observeProductos(profile), dao.observeMovimientos(profile),
            dao.observeAjustes(profile), accounts.observeAll()) { _, _, _, _ ->
            moves(productId, date)
        })
    }

    suspend fun moves(productId: String, date: LocalDate) = investments.read { profile ->
        available(profile, productId, date, dao.dataFor(profile))
    }

    private suspend fun available(profile: String, productId: String, date: LocalDate, data: JSONObject): PortfolioMoves {
        val product = dao.producto(productId)?.takeIf { it.perfilId == profile && it.deletedAt == null }
        val movements = dao.movimientosOf(profile).filter { it.productoId == productId || it.destinoId == productId }
        val allowed = product != null && InvestmentMovementRules.canMove(product, movements)
        val input = taxInput(profile, listOfNotNull(product), movements, date)
        val item = input.productos.singleOrNull()
        val all = accounts.getAllForBackup().filter { it.deletedAt == null && !it.institution.isNullOrBlank() }
        val names = all.associate { SyncRepository.accountIdToRemoteId(it.id) to nombreBroker(it.institution.orEmpty()) }
        val active = all.filterNot { it.archived }.associate {
            val id = SyncRepository.accountIdToRemoteId(it.id)
            id to names.getValue(id)
        }
        val rows = data.readMoves().filter { it.productId == productId }
        val amounts = if (!allowed || item == null) emptyMap() else
            input.copy(traspasosCartera = rows.map { it.toEngine() }).unidadesPorCartera(item, active)
        val options = active.map { (id, name) ->
            MoveAccount(id, name, BigDecimal(amounts[id] ?: 0.0).setScale(10, HALF_EVEN).stripTrailingZeros())
        }
        return PortfolioMoves(allowed, options, rows.sortedByDescending { it.date }, names)
    }

    suspend fun move(productId: String, date: LocalDate, units: BigDecimal, from: String, to: String) = investments.edit {
        InvestmentMovementRules.validateDate(date, today())
        require(units.signum() > 0) { "La cantidad de unidades tiene que ser mayor que 0." }
        val data = dao.dataFor(profile)
        val state = available(profile, productId, date, data)
        require(state.allowed) { "Este producto no admite traspasos entre carteras." }
        val source = state.accounts.find { it.id == from }
        val target = state.accounts.find { it.id == to }
        require(source != null && target != null && source.name.clave() != target.name.clave()) {
            "Elige dos carteras distintas que sigan disponibles."
        }
        require(units <= source.units) {
            val day = date.format(DateTimeFormatter.ofPattern("dd/MM/yyyy"))
            val amount = source.units.round(MathContext(10, HALF_EVEN)).stripTrailingZeros().toPlainString()
            "El $day había $amount unidades en la cartera de origen."
        }
        val id = UUID.randomUUID().toString()
        val row = JSONObject().put("id", id).put("producto", productId)
            .put("fecha", date.toString()).put("unidades", units).put("desde", from).put("hasta", to)
        saveMove(data, id, row)
    }

    suspend fun deleteMove(id: String) = investments.edit {
        val data = dao.dataFor(profile)
        require(data.moveRows().any { it.getString("id") == id }) { "Ese traspaso ya no está anotado." }
        saveMove(data, id, null)
    }

    private suspend fun PortfolioEditor.Edit.saveMove(data: JSONObject, id: String, row: JSONObject?) {
        val delta = JSONObject().put(id, row ?: JSONObject.NULL)
        data.put(MOVES, delta.mergedInto(data.moveRows()))
        dao.upsertAjustes(SyncAjustesEntity(profile, CloudCipher.queueJson(data), now()))
        queueMove(id, delta)
    }
}
