package com.mipatrimonio.app.data.sync

import com.mipatrimonio.app.data.db.SyncMovimientoEntity
import com.mipatrimonio.app.data.db.SyncProductoEntity
import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.MoneyMath
import java.math.BigDecimal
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
                saleExceedsMessage(date, product.corto ?: product.nombre, available, units)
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
            .sortedWith(compareBy<SyncMovimientoEntity>({ it.fecha }, { typeOrder[it.tipo] ?: 5 }, { it.id }))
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
