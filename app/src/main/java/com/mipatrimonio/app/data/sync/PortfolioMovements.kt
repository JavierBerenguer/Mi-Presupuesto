package com.mipatrimonio.app.data.sync

import com.mipatrimonio.app.data.db.SyncCierreEntity
import com.mipatrimonio.app.data.db.SyncMovimientoEntity
import com.mipatrimonio.app.data.db.SyncPrecioEntity
import com.mipatrimonio.app.data.db.SyncProductoEntity
import com.mipatrimonio.app.domain.calc.motor.claseDeTipo
import com.mipatrimonio.app.domain.calc.FifoPosition
import com.mipatrimonio.app.domain.calc.PortfolioFlow
import com.mipatrimonio.app.domain.calc.PositionMovement
import com.mipatrimonio.app.domain.calc.calculatePositions
import com.mipatrimonio.app.domain.calc.completeUnits
import com.mipatrimonio.app.domain.calc.economic
import com.mipatrimonio.app.domain.model.MoneyMath
import java.math.BigDecimal
import java.math.BigDecimal.ZERO
import java.math.MathContext.DECIMAL128
import java.math.RoundingMode.HALF_EVEN
import java.time.LocalDate

internal data class PortfolioMarket(
    val products: List<SyncProductoEntity>,
    val prices: List<SyncPrecioEntity>,
    val closes: List<SyncCierreEntity>,
    val productTypes: Map<String, String> = emptyMap(),
    /** Última fecha con valor anotado a mano: ese valor ya incluye las operaciones de ese día y las anteriores. */
    val valuedOn: Map<String, LocalDate> = emptyMap(),
)

/** Igual que EngineInput, la última cotización prevalece sobre el cierre de su día. */
internal fun PortfolioMarket.dailyEuros(productId: String): Map<LocalDate, BigDecimal> = buildMap {
    putAll(closesByProduct()[productId].orEmpty())
    for (price in prices) if (price.productoId == productId) {
        put(LocalDate.parse(price.fecha), price.precioEur.toBigDecimal())
    }
}

internal fun PortfolioMarket.priceAt(productId: String, date: LocalDate): BigDecimal? {
    val start = date.minusDays(7).toString()
    val end = date.toString()
    val latest = prices.firstOrNull { it.productoId == productId && it.fecha in start..end }
    val close = closes.asSequence().filter { it.productoId == productId && it.fecha in start..end }
        .maxByOrNull { it.fecha }
    val value = if (latest != null && (close == null || latest.fecha >= close.fecha)) {
        latest.precioEur
    } else close?.precioEur
    return value?.toBigDecimalOrNull()?.takeIf { it.signum() > 0 }
}

internal val SyncProductoEntity.label get() = corto.orEmpty().ifBlank { nombre }
internal val SyncProductoEntity.market get() = !fuente.isNullOrBlank() && !fuente.equals("manual", true)
internal val SyncProductoEntity.cash get() = tipo.lowercase() in listOf("efectivo", "deuda")
internal val SyncProductoEntity.assetClass get() = clase?.trim()?.takeIf { it.isNotEmpty() }
    ?: claseDeTipo(tipo.lowercase())

internal fun Long.euros() = BigDecimal.valueOf(this, 2)
internal fun BigDecimal.minor() = MoneyMath.toMinor(this, "EUR")
private fun BigDecimal.per(units: BigDecimal) = if (units > ZERO) divide(units, DECIMAL128) else null

/** El precio publicado lleva 4 decimales y el valor, 2: se usa el que menos error arrastra. */
private fun PortfolioProduct.publishedPrice(): BigDecimal? {
    val listed = price?.takeIf { it > ZERO }
    val implied = valueMinor.euros().per(units)?.takeIf { it > ZERO } ?: return listed
    return if (listed == null || valueMinor.euros() > listed * BigDecimal(100)) implied else listed
}
internal fun Long.rate(cost: Long) = if (cost > 0) euros().divide(cost.euros(), 4, HALF_EVEN) else ZERO

private data class Entry(val op: PositionMovement, val account: String?)
internal fun SyncMovimientoEntity.operation() = PositionMovement(
    id, productoId, LocalDate.ofEpochDay(fecha), tipo, importeMinor.euros(),
    unidades.toBigDecimalOrNull()?.stripTrailingZeros() ?: ZERO, (comisionMinor ?: 0L).euros(),
    destinoId, unidadesDestino?.toBigDecimalOrNull()?.stripTrailingZeros() ?: ZERO, origen = origen,
)

internal fun PortfolioMarket.closesByProduct() = closes.groupBy { it.productoId }.mapValues { (_, rows) ->
    rows.mapNotNull { row ->
        val day = runCatching { LocalDate.parse(row.fecha) }.getOrNull() ?: return@mapNotNull null
        row.precioEur.toBigDecimalOrNull()?.let { day to it }
    }.toMap()
}

internal fun applyMovements(
    summary: PortfolioSummary,
    base: List<SyncMovimientoEntity>,
    current: List<SyncMovimientoEntity>,
    market: PortfolioMarket,
    institutions: Map<String, String?>,
    missingClose: (LocalDate, String) -> String,
): PortfolioSummary {
    val catalog = market.products.filter { it.deletedAt == null && !it.id.startsWith("cuenta_app:") }.associateBy { it.id }
    val closes = market.closesByProduct()
    val warnings = mutableListOf<String>()
    // Las dos listas en el mismo orden: con dos compras del mismo día, el orden decide qué lote sale primero.
    fun entries(rows: List<SyncMovimientoEntity>, estimate: Boolean) = rows.sortedWith(compareBy({ it.fecha }, { it.id })).mapNotNull { row ->
        val item = catalog[row.productoId] ?: return@mapNotNull null
        if (row.deletedAt != null || item.cash && row.tipo != "dividendo") return@mapNotNull null
        val op = row.operation()
        val completed = if (!estimate) op else op.completeUnits(item.market, closes[item.id].orEmpty())
        if (completed == null) warnings += missingClose(op.fecha, item.label)
        val actual = completed ?: op
        Entry(actual.copy(unidades = actual.unidades.stripTrailingZeros()), row.cuentaId)
    }.associateBy { it.op.id }
    val before = entries(base, false)
    val after = entries(current, true)
    val changed = (before.keys + after.keys).filterTo(mutableSetOf()) { before[it] != after[it] }
    val original = if (warnings.isEmpty()) summary else summary.copy(warnings = summary.warnings + (warnings.distinct() - summary.warnings.toSet()))
    if (changed.isEmpty()) return original

    val published = summary.products.associateBy { it.id }
    fun valued(entry: Entry, id: String) = catalog[id]?.market == false && market.valuedOn[id]?.let { entry.op.fecha <= it } == true
    val prices = market.prices.associate { it.productoId to it.precioEur.toBigDecimalOrNull() }
    val all = before.values + after.values
    val transfers = all.filter { it.op.tipo == "traspaso" }.flatMap { listOfNotNull(it.op.producto, it.op.destino) }.toSet()
    val fixed = catalog.values.filter { !it.market || it.id in transfers }.map { it.id }.toSet()
    val owners = summary.portfolios.flatMap { p -> p.summary.products.map { it.id to p.name } }.toMap()
    val fixedBrokers = fixed.associateWith { id ->
        owners[id] ?: catalog[id]?.entidad?.trim()?.takeIf { it.isNotEmpty() }
            ?: all.firstNotNullOfOrNull { entry ->
                if (entry.op.producto == id) institutions[entry.account]?.trim()?.takeIf { it.isNotEmpty() } else null
            }
    }
    fun broker(entry: Entry, id: String): String {
        val account = if (id in fixed) fixedBrokers[id] else institutions[entry.account]
        return sequenceOf(account, catalog[id]?.entidad, owners[id]).filterNotNull()
            .map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: "Sin cartera"
    }
    fun positions(rows: Collection<Entry>) = calculatePositions(catalog.keys, rows.map { it.op })
    val old = positions(before.values)
    val now = positions(after.values)
    // Una compra antigua editada también cambia el coste de los lotes que ya se traspasaron.
    val indirect = transfers.filter { it in catalog && old[it] != now[it] }
    val affected = indirect.toSet() + changed.flatMap { key -> listOfNotNull(before[key], after[key]) }
        .flatMap { listOfNotNull(it.op.producto, it.op.destino) }.toSet().intersect(catalog.keys)
    // Seguro contra contar dos veces: si lo publicado ya coincide con lo de ahora, no se suma nada.
    val included = affected.filter { id ->
        val product = published[id] ?: return@filter false
        val start = old.getValue(id)
        val end = now.getValue(id)
        catalog.getValue(id).market &&
            (start.unidades.compareTo(end.unidades) != 0 || start.aportado.compareTo(end.aportado) != 0) &&
            (product.units - end.unidades).abs() <= end.unidades.abs().max(BigDecimal.ONE) * BigDecimal("0.0001") &&
            (product.contributedMinor.euros() - end.aportado).abs() <= BigDecimal("0.01")
    }.toSet()
    val ids = affected - included
    if (ids.isEmpty()) return original
    val tradesByProduct = after.values.map { it.op }.filter { it.tipo == "compra" || it.tipo == "venta" }.groupBy { it.producto }
    val changes = ids.associateWith { id ->
        val trades = tradesByProduct[id].orEmpty()
        val product = published[id]
        val item = catalog.getValue(id)
        val manualUnits = !item.market && product != null && product.units > ZERO &&
            trades.all { it.unidades > ZERO } && before.values.none {
                it.op.producto == id && it.op.tipo in listOf("compra", "venta") && it.op.unidades <= ZERO && it.op.id !in after
            }
        val last = trades.filter { it.unidades > ZERO && (item.market || it.id in changed) }.maxOfOrNull { it.fecha }
        val day = trades.filter { it.fecha == last && it.unidades > ZERO }
            .let { if (item.market) it.takeLast(1) else it }
        val tradePrice = day.sumOf { it.economic }.per(day.sumOf { it.unidades })
            ?: after.values.map { it.op }.filter { it.destino == id && it.unidadesDestino > ZERO }
                .maxByOrNull { it.fecha }?.let { it.importe.per(it.unidadesDestino) }
        val valuedOn = market.valuedOn[id]
        val moved = changed.any { key ->
            listOfNotNull(before[key], after[key]).any { (it.op.producto == id || it.op.destino == id) && !valued(it, id) }
        }
        val units = product?.units?.plus(now.getValue(id).unidades - old.getValue(id).unidades)
        val lastPoint = last != null && (valuedOn == null || last > valuedOn) && trades.none { it.fecha > last }
        val price = when {
            // A mano y todo lo cambiado es anterior a su último valor: se conserva ese valor.
            manualUnits && !moved && units != null && units > ZERO -> product?.valueMinor?.euros()?.per(units)
            // A mano y la operación es lo último que se sabe de él: manda su precio.
            manualUnits && lastPoint -> tradePrice
            else -> product?.publishedPrice() ?: prices[id]?.takeIf { it > ZERO } ?: tradePrice
        }
        ProductChange(item, old.getValue(id), now.getValue(id), price, item.market || manualUnits,
            product?.type ?: market.productTypes[item.tipo] ?: item.tipo)
    }

    fun adjust(source: PortfolioSummary, name: String?): PortfolioSummary {
        fun belongs(entry: Entry, id: String) = name == null || broker(entry, id).equals(name, true)
        val events = mutableMapOf<LocalDate, Long>()
        val economic = mutableMapOf<String, Long>()
        val touched = mutableSetOf<String>()
        val operations = mutableSetOf<String>()
        fun record(entry: Entry, id: String, amount: Long) {
            if (id !in ids || !belongs(entry, id)) return
            touched += id
            economic[id] = (economic[id] ?: 0L) + amount
            operations += entry.op.id
            if (amount != 0L) events[entry.op.fecha] = (events[entry.op.fecha] ?: 0L) + amount
        }
        fun visit(entry: Entry, sign: Int) {
            val op = entry.op
            val amount = op.economic.minor() * sign
            fun effect(id: String, value: Long) = record(entry, id, if (valued(entry, id)) 0L else value)
            effect(op.producto, if (op.tipo == "compra") amount else -amount)
            if (op.tipo == "traspaso") op.destino?.let { effect(it, amount) }
        }
        changed.forEach { key ->
            before[key]?.let { visit(it, -1) }
            after[key]?.let { visit(it, 1) }
        }
        for (id in indirect.intersect(ids)) {
            val transfer = all.firstOrNull { it.op.destino == id } ?: continue
            if (belongs(transfer, id)) touched += id
        }
        if (touched.isEmpty()) return source
        val scoped = if (name == null) changes else {
            val start = positions(before.values.filter { belongs(it, it.op.producto) })
            val end = positions(after.values.filter { belongs(it, it.op.producto) })
            changes.filterKeys { it in touched }.mapValues { (id, change) ->
                if (id in fixed) change else change.copy(old = start.getValue(id), now = end.getValue(id))
            }
        }
        return source.adjusted(scoped, economic, events, operations.size)
    }

    val result = adjust(original, null)
    if (summary.portfolios.isEmpty()) return result
    val names = summary.portfolios.map { it.name } + changed.flatMap { key ->
        listOfNotNull(before[key], after[key]).flatMap { e ->
            listOfNotNull(e.op.producto, e.op.destino).filter { it in ids }.map { broker(e, it) }
        }
    }
    val portfolios = names.distinctBy { it.lowercase() }.map { name ->
        val source = summary.portfolios.firstOrNull { it.name == name }?.summary ?: PortfolioSummary(
            summary.generated, summary.currency, PortfolioTotal(0, 0, 0, ZERO, null, 0),
            emptyList(), emptyList(), emptyList(), pricesUpdated = summary.pricesUpdated,
            comparison = summary.comparison?.let {
                it.copy(publishedValue = ZERO, comparableValues = it.dates.map { ZERO }, flows = emptyList())
            },
        )
        Portfolio(name, adjust(source, name))
    }
    return result.copy(portfolios = portfolios).balanceBrokers(changes.mapValues { it.value.item.assetClass })
}

private data class ProductChange(
    val item: SyncProductoEntity,
    val old: FifoPosition,
    val now: FifoPosition,
    val price: BigDecimal?,
    val useUnits: Boolean,
    val type: String,
) {
    val realized get() = (now.realizado - old.realizado).minor()
    val sold get() = (now.costeVendido - old.costeVendido).minor()
    /** La rentabilidad comparada solo mide productos: el efectivo no aporta flujos. */
    val flow get() = if (item.cash) ZERO else now.flujos.sumOf { it.second } - old.flujos.sumOf { it.second }

    fun update(original: PortfolioProduct, economic: Long): PortfolioProduct {
        if (item.cash) return original
        val units = (original.units + (now.unidades - old.unidades)).max(ZERO)
        val cost = if (original.hasUnknownContributed && (units > ZERO || !useUnits)) 0L
            else (original.contributedMinor + (now.aportado - old.aportado).minor()).coerceAtLeast(0)
        if (units.compareTo(original.units) == 0 && cost == original.contributedMinor && economic == 0L &&
            (!useUnits || item.market || price == original.price)) return original
        val value = when {
            useUnits && price != null -> (units * price).minor()
            item.market -> 0L
            else -> (original.valueMinor + economic).coerceAtLeast(0)
        }
        val gain = if (cost > 0) value - cost else 0L
        return original.copy(
            units = units, valueMinor = value, contributedMinor = cost,
            gainMinor = gain, returnRate = gain.rate(cost),
            price = if (useUnits) price else original.price,
            priceMinor = if (useUnits) price?.minor() else original.priceMinor,
        )
    }
}

private fun PortfolioSummary.adjusted(
    changes: Map<String, ProductChange>,
    economic: Map<String, Long>,
    events: Map<LocalDate, Long>,
    count: Int,
): PortfolioSummary {
    val items = products.associateBy { it.id }.toMutableMap()
    val groups = classes.associateBy { it.name.lowercase() }.toMutableMap()
    val profiles = detail?.profiles?.toMutableMap()
    var value = total.valueMinor
    var cost = total.contributedMinor
    var gain = total.gainMinor
    for ((id, change) in changes) {
        val item = change.item
        val original = items[id] ?: PortfolioProduct(id, item.nombre, change.type, 0, 0, 0, ZERO, null, ZERO, null, ZERO)
        val updated = change.update(original, economic[id] ?: 0L)
        if (!item.cash || id in items) items[id] = updated
        val delta = updated.valueMinor - original.valueMinor
        value += delta
        cost += updated.contributedMinor - original.contributedMinor
        gain += updated.knownGain - original.knownGain
        if (delta != 0L) {
            val key = item.assetClass.lowercase()
            val group = groups[key] ?: PortfolioClass(item.assetClass, 0, ZERO)
            groups[key] = group.copy(valueMinor = group.valueMinor + delta)
        }
        profiles?.get(id)?.let { profile ->
            profiles[id] = profile.copy(
                realizedMinor = profile.realizedMinor + change.realized,
                soldCostMinor = profile.soldCostMinor + change.sold,
                averagePrice = updated.contributedMinor.euros().per(updated.units),
            )
        }
    }
    val flow = changes.values.sumOf { it.flow }
    val last = comparison?.dates?.lastOrNull()
    return copy(
        products = items.values.map { it.copy(weight = PortfolioSummaryParser.weight(it.valueMinor, value)) },
        classes = groups.values.filter { it.valueMinor != 0L }
            .map { it.copy(weight = PortfolioSummaryParser.weight(it.valueMinor, value)) }
            .sortedByDescending { it.valueMinor },
        total = total.copy(valueMinor = value, contributedMinor = cost, gainMinor = gain, returnRate = gain.rate(cost),
            realizedMinor = total.realizedMinor + changes.values.sumOf { it.realized }),
        comparison = if (last == null || flow.signum() == 0) comparison else
            comparison.copy(flows = comparison.flows + PortfolioFlow(last, flow)),
        detail = detail?.copy(profiles = profiles),
        history = adjustedHistory(events, value),
        pendingOperations = count,
    )
}

private val PortfolioProduct.knownGain get() = if (contributedMinor > 0) gainMinor else 0L

private fun PortfolioSummary.adjustedHistory(events: Map<LocalDate, Long>, value: Long): List<PortfolioHistoryPoint>? {
    if (history == null && products.isNotEmpty()) return null
    val points = history.orEmpty().associate { it.date to it.investmentMinor }
    val dates = (points.keys + events.filterValues { it != 0L }.keys).sorted()
    if (dates.isEmpty()) return history
    var published = 0L
    var delta = 0L
    return dates.map { day ->
        published = points[day] ?: published
        delta += events[day] ?: 0L
        PortfolioHistoryPoint(day, if (day == dates.last()) value else published + delta)
    }
}

// El FIFO global puede consumir otro lote que el FIFO del bróker. El mayor saldo
// absorbe esa diferencia y los céntimos que se pierden al redondear por separado.
internal fun PortfolioSummary.balanceBrokers(assetClasses: Map<String, String>): PortfolioSummary {
    if (pendingOperations == 0 || portfolios.isEmpty()) return this
    val parts = portfolios.toMutableList()
    for (whole in products) {
        val group = assetClasses[whole.id] ?: continue
        val holdings = parts.mapIndexedNotNull { index, part ->
            part.summary.products.firstOrNull { it.id == whole.id }?.let { index to it }
        }
        val (index, product) = holdings.filter { (index, _) -> parts[index].summary.pendingOperations > 0 }.ifEmpty { holdings }.maxByOrNull { it.second.valueMinor } ?: continue
        val value = whole.valueMinor - holdings.sumOf { it.second.valueMinor }
        val cost = whole.contributedMinor - holdings.sumOf { it.second.contributedMinor }
        val gain = whole.knownGain - holdings.sumOf { it.second.knownGain }
        val units = whole.units - holdings.sumOf { it.second.units }
        if (value == 0L && cost == 0L && gain == 0L && units.signum() == 0) continue
        val updated = product.copy(
            valueMinor = product.valueMinor + value, contributedMinor = product.contributedMinor + cost,
            gainMinor = product.gainMinor + gain, units = product.units + units,
            returnRate = (product.gainMinor + gain).rate(product.contributedMinor + cost),
        )
        val part = parts[index]
        val source = part.summary
        val totals = source.total
        val sum = totals.valueMinor + value
        val classes = source.classes.toMutableList()
        if (value != 0L) {
            val existing = classes.find { it.name.equals(group, true) }
            if (existing != null) classes.remove(existing)
            classes += PortfolioClass(existing?.name ?: group, (existing?.valueMinor ?: 0L) + value, ZERO)
        }
        parts[index] = part.copy(summary = source.copy(
            products = source.products.map {
                val row = if (it.id == whole.id) updated else it
                row.copy(weight = PortfolioSummaryParser.weight(row.valueMinor, sum))
            },
            classes = classes.filter { it.valueMinor != 0L }.map {
                it.copy(weight = PortfolioSummaryParser.weight(it.valueMinor, sum))
            }.sortedByDescending { it.valueMinor },
            total = totals.copy(valueMinor = sum, contributedMinor = totals.contributedMinor + cost,
                gainMinor = totals.gainMinor + gain, returnRate = (totals.gainMinor + gain).rate(totals.contributedMinor + cost)),
            history = source.adjustedHistory(emptyMap(), sum),
        ))
    }
    val realized = total.realizedMinor - parts.sumOf { it.summary.total.realizedMinor }
    if (realized != 0L) {
        val index = parts.indexOfFirst { it.summary.pendingOperations > 0 }
        if (index >= 0) {
            val part = parts[index]
            val original = part.summary.total
            parts[index] = part.copy(summary = part.summary.copy(total = original.copy(realizedMinor = original.realizedMinor + realized)))
        }
    }
    return copy(portfolios = parts)
}
