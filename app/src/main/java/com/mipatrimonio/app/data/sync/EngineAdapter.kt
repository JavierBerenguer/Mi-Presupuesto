package com.mipatrimonio.app.data.sync

import com.mipatrimonio.app.data.db.*
import com.mipatrimonio.app.domain.calc.AccountShare
import com.mipatrimonio.app.domain.calc.BalanceCalculator
import com.mipatrimonio.app.domain.calc.accountHistoryValues
import com.mipatrimonio.app.domain.calc.completeUnits
import com.mipatrimonio.app.domain.calc.motor.*
import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.AccountBalanceRecord
import com.mipatrimonio.app.domain.model.MoneyMath
import com.mipatrimonio.app.domain.model.Transaction
import com.mipatrimonio.app.domain.model.Transfer
import java.time.Instant
import java.time.LocalDate
import org.json.JSONArray
import org.json.JSONObject

internal fun unpack(value: Any?): Any? = when (value) {
    is JSONObject -> value.keys().asSequence().associateWith { unpack(value.get(it)) }
    is JSONArray -> List(value.length()) { unpack(value.get(it)) }
    JSONObject.NULL -> null
    else -> value
}

private fun JSONObject.transfers(): List<Envio> {
    val rows = optJSONArray("traspasosCartera") ?: return emptyList()
    return List(rows.length()) { index ->
        val row = rows.getJSONObject(index)
        Envio(row.getString("producto"), dia(row.getString("fecha")), row.getString("desde"),
            row.getString("hasta"), row.getDouble("unidades"))
    }
}

private fun settings(data: JSONObject): Ajustes {
    fun value(key: String, start: Any? = null) = if (data.has(key)) unpack(data.get(key)) else start
    return Ajustes(value("hitos", DEFAULT_MILESTONES), value("colchon"), value("objetivoReparto"),
        value("comparador", listOf(mapOf("id" to "real", "nombre" to "Mi cartera real", "real" to true))))
}

private val detailKeys = setOf("isin", "indice", "gestora", "politica", "mercado", "papel", "indiceDetalle")

private fun SyncProductoEntity.product(): Producto {
    val data = extra?.let(::JSONObject) ?: JSONObject()
    fun text(key: String) = if (data.isNull(key)) null else data.optString(key)
    return Producto(
        id, nombre, tipo.lowercase(), corto ?: nombre.take(24).trim(), fuente ?: "manual",
        (clase ?: text("clase"))?.takeIf { it.isNotBlank() }, entidad ?: text("entidad").orEmpty(),
        moneda, codigo.orEmpty(), text("tipoDetalle").orEmpty(),
        liquidez = data.opt("liquidez") as? Boolean, ter = text("ter")?.toDoubleOrNull(),
        largoPlazo = data.optBoolean("largoPlazo", true),
        ficha = detailKeys.filter(data::has).associateWith { unpack(data.opt(it)) },
        expoManual = unpack(data.opt("expoManual")), exposicion = unpack(data.opt("exposicion")),
    )
}

private fun movementOrder(profile: String): Comparator<SyncMovimientoEntity> {
    val order = compareBy<SyncMovimientoEntity> { it.fecha }
    val byDate = if (profile == LOCAL_PROFILE) order else order.thenBy(nullsLast<String>()) { it.creadoAt }
    return byDate.thenBy { it.id }
}

internal fun taxInput(
    profile: String?, products: List<SyncProductoEntity>, rows: List<SyncMovimientoEntity>, today: LocalDate,
): MotorEntrada {
    val catalog = products.filter { it.perfilId == profile && it.deletedAt == null }.map {
        it.product().copy(identificador = it.identificador)
    }
    val movements = rows.filter { it.perfilId == profile && it.deletedAt == null }
        .sortedWith(movementOrder(profile.orEmpty())).map { row ->
            val op = row.operation()
            Movimiento(row.productoId, row.fecha.toInt(), op.tipo, op.unidades.toDouble(), op.importe.toDouble(),
                op.comision.toDouble(), row.cuentaId.orEmpty(), op.id, op.destino.orEmpty(),
                op.unidadesDestino.toDouble(), row.total.toBoolean(), row.retencionMinor?.euros())
        }
    return MotorEntrada(dia(today.toString()), catalog, movements)
}

internal data class EngineAccounts(
    val products: List<Producto> = emptyList(),
    val points: List<Valoracion> = emptyList(),
)

internal fun engineAccounts(
    accounts: List<Account>, transactions: List<Transaction>, transfers: List<Transfer>,
    balances: List<AccountBalanceRecord>, rows: List<SyncMovimientoEntity>,
    pending: Map<String, Long>, today: LocalDate,
): EngineAccounts {
    val liquidity = mapLiquidityMovements(rows, accounts).entries
    val points = mutableListOf<Valoracion>()
    val products = accounts.filterNot { it.archived }.map { account ->
        val remote = SyncRepository.accountIdToRemoteId(account.id)
        val id = "cuenta_app:$remote"
        fun add(date: LocalDate, amount: Long) {
            val weighted = AccountShare.applyShare(amount, account.shareBasisPoints)
            points += Valoracion(id, dia(date.toString()), MoneyMath.toDecimal(weighted, account.currency).toDouble())
        }
        if (account.useInApp) {
            for ((date, amount) in accountHistoryValues(account, transactions, transfers, liquidity, balances, today)) {
                add(date, amount)
            }
            val current = BalanceCalculator.balance(account, transactions, transfers, today, liquidity, balances)
            add(today, Math.subtractExact(current, pending[account.id] ?: 0L))
        } else {
            balances.filter { it.accountId == account.id && it.deletedAt == null }.forEach { add(it.date, it.balanceMinor) }
        }
        Producto(id, account.name, "efectivo", account.shortName.orEmpty().ifBlank { account.name },
            entidad = account.institution.orEmpty(), moneda = account.currency, cuentaApp = true,
            cuentaAppId = remote, liquidez = account.liquidity, parte = account.shareBasisPoints)
    }
    return EngineAccounts(products, points)
}

internal data class EngineInput(
    val market: PortfolioMarket,
    val rows: List<SyncMovimientoEntity>,
    val valuations: List<SyncValoracionEntity>,
    val series: List<SyncSerieEntity>,
    val adjustments: String?,
    val perfilId: String = LOCAL_PROFILE,
) {
    private val catalog = market.products.filter { it.deletedAt == null && it.perfilId == perfilId }.associateBy { it.id }
    private val prices = market.prices.filter { it.productoId in catalog }
    val missingValuations get() = valuations.any { it.productoId in catalog && it.valorMinor == null }

    fun input(today: LocalDate, accounts: EngineAccounts, missingClose: (LocalDate, String) -> Unit): MotorEntrada {
        val closes = market.closesByProduct()
        val movements = rows.sortedWith(movementOrder(perfilId)).mapNotNull { row ->
            if (row.deletedAt != null || row.perfilId != perfilId) return@mapNotNull null
            val item = catalog[row.productoId] ?: return@mapNotNull null
            val original = row.operation()
            val op = original.completeUnits(item.market, closes[item.id].orEmpty()) ?: original.also {
                missingClose(it.fecha, item.corto.orEmpty().ifBlank { item.nombre })
            }
            Movimiento(item.id, dia(op.fecha.toString()), op.tipo, op.unidades.toDouble(), op.importe.toDouble(),
                op.comision.toDouble(), row.cuentaId.orEmpty(), op.id, op.destino.orEmpty(), op.unidadesDestino.toDouble(), row.total.toBoolean())
        }
        val points = valuations.mapNotNull { row ->
            if (row.perfilId != perfilId || row.productoId !in catalog) return@mapNotNull null
            val value = row.valorMinor ?: return@mapNotNull null
            Valoracion(row.productoId, dia(row.fecha), value.euros().toDouble(), row.aportadoMinor?.euros()?.toDouble())
        }
        val quotes = closes.filterKeys { it in catalog }.mapValuesTo(mutableMapOf()) { (_, values) ->
            values.entries.associateTo(mutableMapOf()) { dia(it.key.toString()) to it.value.toDouble() }
        }
        for (price in prices) {
            quotes.getOrPut(price.productoId) { mutableMapOf() }[dia(price.fecha)] = price.precioEur.toDouble()
        }
        val values = series.groupBy { it.clave }.mapValues { (_, rows) -> rows.associate { dia(it.fecha) to it.valor.toDouble() } }
        // Una divisa sin ningún cambio va vacía, para que el motor avise de lo que falta.
        val rates = catalog.values.associate { it.moneda.uppercase() to emptyMap<Int, Double>() } +
            values.filterKeys { it.endsWith("EUR=X") }.mapKeys { it.key.removeSuffix("EUR=X") }
        val data = adjustments?.let(::JSONObject) ?: JSONObject()
        return MotorEntrada(dia(today.toString()), catalog.values.map { it.product() } + accounts.products,
            movements, points + accounts.points, traspasosCartera = data.transfers(), ajustes = settings(data), precios = quotes,
            cambios = rates, referencias = values.filterKeys { !it.endsWith("EUR=X") })
    }

    fun summary(today: LocalDate, now: Instant, accounts: EngineAccounts,
                missingClose: (LocalDate, String) -> String): PortfolioSummaryResult? {
        val warnings = linkedSetOf<String>()
        val entry = input(today, accounts) { date, name -> warnings += missingClose(date, name) }
        val result = calcularResumen(entry)
        val last = prices.mapNotNull { runCatching { Instant.parse(it.descargadoAt) }.getOrNull() }.maxOrNull()
        val parsed = if (result == null) {
            if (catalog.isEmpty()) return null
            PortfolioSummary(now.toString(), "EUR", PortfolioTotal(0, 0, 0, java.math.BigDecimal.ZERO, null, 0),
                emptyList(), emptyList(), emptyList(), pricesUpdated = last?.toString())
        } else {
            val json = JSONObject(result).put("generado", now.toString()).put("preciosActualizados", last?.toString())
            when (val read = PortfolioSummaryParser.parse(json.toString())) {
                is PortfolioSummaryResult.Error -> return read
                is PortfolioSummaryResult.Success -> read.summary
            }
        }
        // El motor omite las posiciones sin compras ni valoración. La ficha debe seguir disponible para registrarlas.
        val included = parsed.products.mapTo(mutableSetOf()) { it.id }
        val zero = java.math.BigDecimal.ZERO
        val pending = catalog.values.filterNot { it.id in included }.map {
            PortfolioProduct(it.id, it.nombre, market.productTypes[it.tipo] ?: it.tipo, 0, 0, 0, zero, null, zero, null, zero)
        }
        val dates = prices.associate { it.productoId to LocalDate.parse(it.fecha) }
        return PortfolioSummaryResult.Success(parsed.copy(
            source = PortfolioSource.OWN,
            products = parsed.products + pending, warnings = (warnings + parsed.warnings).toList(),
            localPricesAt = last, localMarketDates = dates,
            portfolios = parsed.portfolios.map { part ->
                part.copy(summary = part.summary.copy(source = PortfolioSource.OWN, localPricesAt = last, localMarketDates = dates))
            },
        ))
    }
}
