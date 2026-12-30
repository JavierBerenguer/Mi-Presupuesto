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

private fun JSONObject.transfers(): List<Envio> = readMoves().map { it.toEngine() }

private fun settings(data: JSONObject): Ajustes {
    fun value(key: String, start: Any? = null) = if (data.has(key)) unpack(data.get(key)) else start
    return Ajustes(value("hitos", DEFAULT_MILESTONES), value("colchon"), value("objetivoReparto"),
        value("comparador", listOf(mapOf("id" to "real", "nombre" to "Mi cartera real", "real" to true))))
}

private val detailKeys = setOf("isin", "indice", "gestora", "politica", "mercado", "papel", "indiceDetalle")

private fun SyncProductoEntity.product(data: JSONObject = extra?.let(::JSONObject) ?: JSONObject()): Producto {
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

private fun Collection<SyncProductoEntity>.productsWithExposure(): List<Producto> {
    val references = mutableMapOf<String, String>()
    val byIsin = mutableMapOf<String, Producto>()
    val products = map { row ->
        val data = row.extra?.let(::JSONObject) ?: JSONObject()
        val product = row.product(data)
        val reference = data.nullableString("expoComo")?.trim()?.uppercase()
        val isin = row.identificador?.trim()?.uppercase()
        if (!reference.isNullOrBlank() && product.expoManual == null) {
            if (reference != isin) references[row.id] = reference
        } else if (!isin.isNullOrBlank() && (product.expoManual != null || product.exposicion != null)) {
            byIsin[isin] = product
        }
        product
    }
    // Solo se consulta el reparto directo. Sin él se conserva lo descargado por la web.
    return products.map { product ->
        val source = references[product.id]?.let(byIsin::get) ?: return@map product
        product.copy(expoManual = source.expoManual, exposicion = source.exposicion)
    }
}

/** Como la web: por fecha y, el mismo día, por orden de llegada. */
internal val movementOrder =
    compareBy<SyncMovimientoEntity> { it.fecha }.thenBy(nullsLast<String>()) { it.creadoAt }.thenBy { it.id }

internal fun taxInput(
    profile: String?, products: List<SyncProductoEntity>, rows: List<SyncMovimientoEntity>, today: LocalDate,
): MotorEntrada {
    val catalog = products.filter { it.perfilId == profile && it.deletedAt == null }.map {
        it.product().copy(identificador = it.identificador)
    }
    val movements = rows.filter { it.perfilId == profile && it.deletedAt == null }
        .sortedWith(movementOrder).map { row ->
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
) {
    private val catalog = market.products.filter { it.deletedAt == null }.associateBy { it.id }
    private val prices = market.prices.filter { it.productoId in catalog }
    private val downloads = prices.mapNotNull { row ->
        runCatching { java.time.OffsetDateTime.parse(row.descargadoAt).toInstant() }.getOrNull()?.let { row.productoId to it }
    }.toMap()
    val pricesAt = downloads.values.maxOrNull()
    /** Tras una descarga a medias, el precio que se quedó atrás. */
    val oldestPriceAt get() = rows.mapNotNull { downloads[it.productoId] }.minOrNull()
    val ownExposure get() = catalog.values.filter { it.extra?.let(::JSONObject)?.optJSONObject("expoManual") != null }
        .mapTo(mutableSetOf()) { it.id }
    val missingValuations get() = valuations.any { it.productoId in catalog && it.valorMinor == null }

    fun input(today: LocalDate, accounts: EngineAccounts, missingClose: (LocalDate, String) -> Unit): MotorEntrada {
        val closes = market.closesByProduct()
        val movements = rows.sortedWith(movementOrder).mapNotNull { row ->
            if (row.deletedAt != null) return@mapNotNull null
            val item = catalog[row.productoId] ?: return@mapNotNull null
            val original = row.operation()
            val op = original.completeUnits(item.market, closes[item.id].orEmpty()) ?: original.also {
                missingClose(it.fecha, item.label)
            }
            Movimiento(item.id, dia(op.fecha.toString()), op.tipo, op.unidades.toDouble(), op.importe.toDouble(),
                op.comision.toDouble(), row.cuentaId.orEmpty(), op.id, op.destino.orEmpty(), op.unidadesDestino.toDouble(), row.total.toBoolean())
        }
        val points = valuations.mapNotNull { row ->
            if (row.productoId !in catalog) return@mapNotNull null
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
        return MotorEntrada(dia(today.toString()), catalog.values.productsWithExposure() + accounts.products,
            movements, points + accounts.points, traspasosCartera = data.transfers(), ajustes = settings(data), precios = quotes,
            cambios = rates, referencias = values.filterKeys { !it.endsWith("EUR=X") })
    }

    fun summary(today: LocalDate, now: Instant, accounts: EngineAccounts,
                missingClose: (LocalDate, String) -> String): PortfolioSummaryResult? {
        val warnings = linkedSetOf<String>()
        val entry = input(today, accounts) { date, name -> warnings += missingClose(date, name) }
        val result = calcularResumen(entry)
        val parsed = if (result == null) {
            if (catalog.isEmpty()) return null
            PortfolioSummary(now.toString(), "EUR", PortfolioTotal(0, 0, 0, java.math.BigDecimal.ZERO, null, 0),
                emptyList(), emptyList(), emptyList(), pricesUpdated = pricesAt?.toString())
        } else {
            val json = JSONObject(result).put("generado", now.toString()).put("preciosActualizados", pricesAt?.toString())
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
            localPricesAt = pricesAt, localMarketDates = dates,
            portfolios = parsed.portfolios.map { part ->
                part.copy(summary = part.summary.copy(source = PortfolioSource.OWN, localPricesAt = pricesAt, localMarketDates = dates))
            },
        ))
    }
}
