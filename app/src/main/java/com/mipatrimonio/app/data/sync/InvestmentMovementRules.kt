package com.mipatrimonio.app.data.sync

import com.mipatrimonio.app.data.db.SyncMovimientoEntity
import com.mipatrimonio.app.data.db.SyncProductoEntity
import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.MoneyMath
import java.math.BigDecimal
import java.math.RoundingMode.HALF_EVEN
import java.time.LocalDate
import java.time.format.DateTimeFormatter

enum class InvestmentMovementType(val wireName: String) {
    PURCHASE("compra"), SALE("venta"), DIVIDEND("dividendo"), FEE("comision");

    companion object {
        fun fromWireName(value: String): InvestmentMovementType = entries.firstOrNull { it.wireName == value }
            ?: throw IllegalArgumentException("El tipo de operación no se puede modificar en el móvil")
    }
}

data class InvestmentMovementValues(
    val type: InvestmentMovementType,
    val product: SyncProductoEntity,
    val date: LocalDate,
    val amountMinor: Long,
    val units: BigDecimal?,
    val commissionMinor: Long?,
    val withholdingMinor: Long?,
    val accountId: String?,
    val note: String?,
)

object InvestmentMovementRules {
    data class TransferUnits(val units: BigDecimal, val destinationUnits: BigDecimal, val total: Boolean)
    data class AdjustmentValues(val units: BigDecimal, val note: String)

    fun canTransfer(product: SyncProductoEntity) = product.deletedAt == null &&
        !product.cash && !isPrivateEquity(product)

    fun canBuyPeriodically(product: SyncProductoEntity) = product.deletedAt == null &&
        !product.cash && (product.market || !isPrivateEquity(product))

    fun canAdjust(product: SyncProductoEntity) = product.deletedAt == null &&
        !product.cash && product.market

    fun canMove(product: SyncProductoEntity, movements: List<SyncMovimientoEntity>) =
        canAdjust(product) && movements.none {
            it.deletedAt == null && it.tipo == "traspaso" && (it.productoId == product.id || it.destinoId == product.id)
        }

    internal fun lastAdjustment(source: String, date: LocalDate, rows: List<SyncMovimientoEntity>) =
        rows.asSequence().filter {
            it.deletedAt == null && it.tipo == "ajuste" && it.productoId == source && it.fecha == date.toEpochDay()
        }.maxWithOrNull(movementOrder)

    private const val AUTOMATIC_NOTE = "Mi Patrimonio calculaba"

    fun adjustmentNote(note: String?) = note.orEmpty().takeUnless { it.startsWith(AUTOMATIC_NOTE) }.orEmpty()

    fun hasImportedLots(productId: String, movements: List<SyncMovimientoEntity>) = movements.any {
        it.deletedAt == null && it.productoId == productId && it.tipo == "compra" &&
            it.nota.orEmpty().contains("MyInvestor · traspaso")
    }

    fun suggestedAmount(units: BigDecimal?, price: BigDecimal?): BigDecimal? {
        if (units == null || price == null || units.signum() <= 0 || price.signum() <= 0) return null
        return (units * price).setScale(2, HALF_EVEN)
    }

    fun suggestedUnits(amount: BigDecimal?, price: BigDecimal?): BigDecimal? {
        if (amount == null || price == null || amount.signum() <= 0 || price.signum() <= 0) return null
        return amount.divide(price, 6, HALF_EVEN).stripTrailingZeros()
    }

    internal fun validateDate(date: LocalDate, today: LocalDate) {
        require(date <= today) { "La fecha ${date.format(SPANISH_DATE)} es futura." }
        require(date.year in 1950..2100) { "La fecha ${date.format(SPANISH_DATE)} parece un error." }
    }

    private fun BigDecimal.roundUnits() = setScale(8, HALF_EVEN).stripTrailingZeros()

    private fun transferUnits(product: SyncProductoEntity, value: BigDecimal?, outgoing: Boolean): BigDecimal {
        require(!isPrivateEquity(product)) { "Private equity no admite traspasos." }
        require(canTransfer(product)) {
            "«${product.label}» es una cuenta o una deuda: no se puede traspasar. " +
                "Un traspaso es entre fondos, planes de pensiones u otros productos de inversión."
        }
        if (!product.market) return BigDecimal.ZERO
        val direction = if (outgoing) "salen" else "entran"
        requireNotNull(value) { "Falta cuántas unidades $direction." }
        require(value.signum() >= 0) { "Cuántas unidades $direction no puede ser menor que 0." }
        require(value.signum() > 0) {
            if (outgoing) "Faltan las unidades que salen. Para traspasarlo todo, pulsa «Todas»."
            else "Faltan las unidades que entran en el destino."
        }
        return value
    }

    fun validateTransfer(
        product: SyncProductoEntity?,
        destination: SyncProductoEntity?,
        date: LocalDate,
        amountMinor: Long,
        units: BigDecimal?,
        destinationUnits: BigDecimal?,
        total: Boolean,
        movements: List<SyncMovimientoEntity>,
        today: LocalDate,
        editingId: String? = null,
    ): TransferUnits {
        require(product != null && product.deletedAt == null) { "Elige de qué producto sale el dinero." }
        require(destination != null && destination.deletedAt == null) { "Elige a qué producto va." }
        require(product.id != destination.id) { "El origen y el destino son el mismo producto." }
        val requested = transferUnits(product, units, outgoing = true)
        val incoming = transferUnits(destination, destinationUnits, outgoing = false).roundUnits()
        validateDate(date, today)
        require(amountMinor > 0) { "El importe traspasado tiene que ser mayor que 0." }
        if (!product.market) return TransferUnits(BigDecimal.ZERO, incoming, total)
        val available = unitsAt(product.id, date, movements, editingId)
        val outgoing = clampSaleUnits(requested, available)
        require(outgoing <= available && outgoing.signum() >= 0) {
            "El ${date.format(SPANISH_DATE)} solo tenías ${MoneyMath.formatQuantity(available)} unidades de " +
                "«${product.label}» y estás traspasando ${MoneyMath.formatQuantity(requested)}."
        }
        return TransferUnits(outgoing.roundUnits(), incoming, (outgoing - available).abs() <= BigDecimal("0.000000001"))
    }

    fun validateAdjustment(
        product: SyncProductoEntity?,
        date: LocalDate,
        units: BigDecimal?,
        note: String?,
        movements: List<SyncMovimientoEntity>,
        today: LocalDate,
        editingId: String? = null,
    ): AdjustmentValues {
        require(product != null && product.deletedAt == null) { "Elige el producto." }
        require(canAdjust(product)) { "«${product.label}» se valora a mano: no tiene unidades que cuadrar." }
        validateDate(date, today)
        requireNotNull(units) { "Falta cuántas unidades tienes según tu banco." }
        require(units.signum() >= 0) { "Cuántas unidades tienes según tu banco no puede ser menor que 0." }
        return AdjustmentValues(units.roundUnits(), note.orEmpty().trim().ifBlank {
            val calculated = unitsAt(product.id, date, movements, editingId)
            "$AUTOMATIC_NOTE ${MoneyMath.formatQuantity(calculated)}"
        })
    }

    internal val typeOrder = mapOf(
        "compra" to 0, "comision" to 1, "dividendo" to 2,
        "venta" to 3, "traspaso" to 4, "ajuste" to 6,
    )

    fun validate(
        type: InvestmentMovementType,
        product: SyncProductoEntity?,
        date: LocalDate,
        amountMinor: Long,
        units: BigDecimal?,
        commissionMinor: Long?,
        accountId: String?,
        account: Account?,
        movements: List<SyncMovimientoEntity>,
        today: LocalDate,
        editingId: String? = null,
        requireAccount: Boolean = false,
        allowMissingPurchaseUnits: Boolean = false,
        note: String? = null,
        withholdingMinor: Long? = null,
    ): InvestmentMovementValues {
        require(product != null) { "Selecciona un producto" }
        require(product.deletedAt == null) { "El producto ya no está disponible" }
        validateProductType(type, product.tipo)
        require(!date.isAfter(today)) { "La fecha no puede ser futura" }
        require(date.year >= 1950) { "La fecha parece un error: revisa el año" }
        require(amountMinor > 0) { "El importe debe ser mayor que cero" }
        if (type == InvestmentMovementType.PURCHASE || type == InvestmentMovementType.SALE) {
            require(commissionMinor == null || commissionMinor >= 0) { "La comisión no puede ser negativa" }
            require(commissionMinor == null || commissionMinor < amountMinor) { "La comisión debe ser menor que el importe" }
            validateUnits(type, product, units, allowMissingPurchaseUnits)
        } else {
            require(units == null || units.compareTo(BigDecimal.ZERO) == 0) { "Esta operación no admite unidades" }
            require(commissionMinor == null) { "Esta operación no admite comisión incluida" }
        }
        require(withholdingMinor == null || withholdingMinor >= 0) { "La retención no puede ser negativa" }
        require(withholdingMinor == null || type == InvestmentMovementType.DIVIDEND || type == InvestmentMovementType.SALE) {
            "Esta operación no admite retención"
        }
        if (requireAccount) require(accountId != null) { "Selecciona una cuenta de liquidez" }
        if (accountId != null) {
            require(account != null) { "La cuenta no existe" }
            require(account.currency == "EUR") { "La cuenta de liquidez debe estar en EUR" }
            require(!account.archived) { "La cuenta de liquidez está archivada" }
        }
        var validatedUnits = units
        if (type == InvestmentMovementType.SALE && units != null) {
            val available = unitsAt(product.id, date, movements, editingId)
            val tolerance = maxOf(BigDecimal("0.0001"), available.abs().multiply(BigDecimal("0.000001")))
            require(units <= available.add(tolerance)) {
                saleExceedsMessage(date, product.label, available, units)
            }
            validatedUnits = clampSaleUnits(units, available)
        }
        return InvestmentMovementValues(
            type, product, date, amountMinor,
            if (type == InvestmentMovementType.DIVIDEND || type == InvestmentMovementType.FEE) BigDecimal.ZERO else validatedUnits,
            commissionMinor, withholdingMinor, accountId, note?.trim()?.takeIf(String::isNotEmpty),
        )
    }

    fun unitsAt(
        productId: String,
        date: LocalDate,
        movements: List<SyncMovimientoEntity>,
        excludingId: String? = null,
    ): BigDecimal {
        var total = BigDecimal.ZERO
        movements.asSequence()
            .filter { it.id != excludingId && it.deletedAt == null && it.fecha <= date.toEpochDay() }
            .filter { it.productoId == productId || it.destinoId == productId }
            .sortedWith(compareBy<SyncMovimientoEntity>({ it.fecha }, { typeOrder[it.tipo] ?: 9 }).then(movementOrder))
            .forEach { movement ->
                val units = movement.unidades.toDecimalOrZero()
                if (movement.productoId == productId) {
                    total = when (movement.tipo) {
                        "compra" -> total.add(units)
                        "venta", "traspaso" -> total.subtract(units)
                        "ajuste" -> units
                        else -> total
                    }
                }
                if (movement.tipo == "traspaso" && movement.destinoId == productId) {
                    total = total.add(movement.unidadesDestino.toDecimalOrZero())
                }
            }
        return total.stripTrailingZeros()
    }

    fun clampSaleUnits(requested: BigDecimal, available: BigDecimal): BigDecimal {
        val tolerance = maxOf(BigDecimal("0.0001"), available.abs().multiply(BigDecimal("0.000001")))
        return if (requested > available && requested <= available.add(tolerance)) available else requested
    }

    internal fun supportsMovement(type: InvestmentMovementType, productType: String) =
        productType != "deuda" && (productType != "efectivo" || type == InvestmentMovementType.DIVIDEND)

    private fun validateProductType(type: InvestmentMovementType, productType: String) {
        require(supportsMovement(type, productType)) {
            if (productType == "deuda") "Los productos de deuda no admiten esta operación"
            else "Los productos de efectivo solo admiten dividendos"
        }
    }

    /** Su valor sale de unidades por precio, aunque el precio lo anotes tú. */
    fun isPrivateEquity(product: SyncProductoEntity?): Boolean = product?.tipo == "private_equity"

    private fun validateUnits(
        type: InvestmentMovementType,
        product: SyncProductoEntity,
        units: BigDecimal?,
        allowMissingPurchaseUnits: Boolean,
    ) {
        val quoted = product.fuente != "manual"
        val privateEquity = isPrivateEquity(product)
        if ((quoted || privateEquity) && !(allowMissingPurchaseUnits && type == InvestmentMovementType.PURCHASE)) {
            require(units != null) { "Indica las unidades" }
            require(!privateEquity || units.signum() > 0 || allowMissingPurchaseUnits) {
                "Las unidades deben ser mayores que cero"
            }
        }
        if (units != null) {
            if (type == InvestmentMovementType.PURCHASE && quoted) {
                require(units > BigDecimal.ZERO) { "Las unidades deben ser mayores que cero" }
            } else if (type == InvestmentMovementType.SALE) {
                require(units >= BigDecimal.ZERO) { "Las unidades no pueden ser negativas" }
            }
        }
    }

    private fun saleExceedsMessage(date: LocalDate, product: String, available: BigDecimal, requested: BigDecimal): String =
        "El ${date.format(SPANISH_DATE)} solo tenías ${MoneyMath.formatQuantity(available)} unidades de «$product» y estás vendiendo " +
            "${MoneyMath.formatQuantity(requested)}. Para venderlo todo, pulsa «Todas»."

    private val SPANISH_DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("dd/MM/yyyy")
}

private fun String?.toDecimalOrZero(): BigDecimal = this?.let { runCatching { BigDecimal(it) }.getOrNull() } ?: BigDecimal.ZERO
