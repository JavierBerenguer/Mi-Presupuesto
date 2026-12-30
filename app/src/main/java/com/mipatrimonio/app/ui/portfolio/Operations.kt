package com.mipatrimonio.app.ui.portfolio

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mipatrimonio.app.data.db.SyncMovimientoEntity
import com.mipatrimonio.app.data.db.SyncProductoEntity
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.data.sync.InvestmentMovementRules
import com.mipatrimonio.app.data.sync.PortfolioContribution
import com.mipatrimonio.app.data.sync.PortfolioContributions
import com.mipatrimonio.app.data.sync.SyncRepository
import com.mipatrimonio.app.data.sync.label
import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.ui.movements.isPropertyRent
import java.math.BigDecimal
import java.math.MathContext
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/** Los tipos de operación, en el orden en que se ofrecen en el filtro. */
internal enum class OperationKind(val sign: Int) {
    PURCHASE(-1), SALE(1), DIVIDEND(1), RENT(1), FEE(-1), TRANSFER(0), ADJUSTMENT(0);

    companion object {
        fun of(movementType: String, productType: String?): OperationKind? = when (movementType) {
            "compra" -> PURCHASE
            "venta" -> SALE
            "dividendo" -> if (isPropertyRent(movementType, productType)) RENT else DIVIDEND
            "comision" -> FEE
            "traspaso" -> TRANSFER
            "ajuste" -> ADJUSTMENT
            else -> null
        }
    }
}

internal data class InvestmentOperation(
    val movement: SyncMovimientoEntity,
    val kind: OperationKind,
    /** Nulo si el producto ya no existe. */
    val productName: String?,
    val destinationName: String?,
    val accountName: String?,
) {
    val date: LocalDate = LocalDate.ofEpochDay(movement.fecha)
    val units: BigDecimal? = movement.unidades.toBigDecimalOrNull()?.takeIf { it.signum() != 0 }

    /** Lo mismo que abre Apuntes: la operación si se puede editar y, si no, su producto. */
    val target: String = if (isMovementEditable(movement)) movement.id else "product:${movement.productoId}"

    fun involves(productId: String) = movement.productoId == productId || movement.destinoId == productId
}

/** De la más reciente a la más antigua y, en el mismo día, lo último que cuenta el motor primero. */
internal fun investmentOperations(
    movements: List<SyncMovimientoEntity>, products: List<SyncProductoEntity>, accounts: List<Account>,
): List<InvestmentOperation> {
    val productsById = products.associateBy(SyncProductoEntity::id)
    val accountsByRemoteId = accounts.associateBy { SyncRepository.accountIdToRemoteId(it.id) }
    fun name(id: String?) = productsById[id]?.label
    return movements.mapNotNull { movement ->
        OperationKind.of(movement.tipo, productsById[movement.productoId]?.tipo)?.let { kind ->
            InvestmentOperation(
                movement, kind, name(movement.productoId), name(movement.destinoId), accountsByRemoteId[movement.cuentaId]?.name,
            )
        }
    }.sortedWith(
        compareByDescending<InvestmentOperation> { it.movement.fecha }
            .thenByDescending { InvestmentMovementRules.typeOrder[it.movement.tipo] ?: 0 }
            .thenBy { it.movement.id },
    )
}

internal class OperationsViewModel(sync: SyncRepository, ledger: LedgerRepository) : ViewModel() {
    val operations: StateFlow<List<InvestmentOperation>?> =
        combine(sync.movimientos, sync.productos, ledger.accounts, ::investmentOperations)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
}

/** Lo aportado en cada mes del periodo, incluidos los meses sin aportar, y el total de cada producto. */
internal data class ContributionPeriod(
    val months: List<Pair<YearMonth, Long>>,
    val totalMinor: Long,
    val products: List<Pair<String, Long>>,
    val hasEarlier: Boolean,
)

internal fun contributionPeriod(data: PortfolioContributions, today: YearMonth, all: Boolean): ContributionPeriod? {
    val byMonth = data.months.zip(data.totalMinor).toMap()
    val first = data.months.minOrNull() ?: return null
    val last = maxOf(today, data.months.max())
    val recent = maxOf(first, last.minusMonths(RECENT_MONTHS - 1L))
    val start = if (all) first else recent
    val months = generateSequence(start) { it.plusMonths(1) }.takeWhile { it <= last }.map { it to (byMonth[it] ?: 0L) }.toList()
    val products = data.products.map { series ->
        series.id to data.months.zip(series.amountsMinor).filter { it.first >= start }.sumOf { it.second }
    }.filter { it.second != 0L }.sortedByDescending { it.second }
    return ContributionPeriod(months, months.sumOf { it.second }, products, hasEarlier = first < recent)
}

private const val RECENT_MONTHS = 12

internal val PortfolioContribution.gainMinor: Long? get() = valueMinor?.let { Math.subtractExact(it, amountMinor) }

internal val PortfolioContribution.gainRate: BigDecimal?
    get() = gainMinor?.takeIf { amountMinor != 0L }?.toBigDecimal()?.divide(amountMinor.toBigDecimal(), MathContext.DECIMAL64)
