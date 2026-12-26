package com.mipatrimonio.app.ui.portfolio

import com.mipatrimonio.app.data.db.SyncMovimientoEntity
import com.mipatrimonio.app.data.db.SyncProductoEntity
import com.mipatrimonio.app.data.sync.PortfolioContribution
import com.mipatrimonio.app.data.sync.PortfolioContributionSeries
import com.mipatrimonio.app.data.sync.PortfolioContributions
import com.mipatrimonio.app.data.sync.SyncRepository
import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.AccountType
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OperationsTest {
    private val products = listOf(product("fondo", "Fondo Mundo", "fondo"), product("piso", "Piso", "inmueble"))
    private val account = Account("cuenta", "Bróker", AccountType.CORRIENTE, "EUR", 0, false, 1)

    @Test
    fun `las operaciones van de la mas reciente a la mas antigua y la venta tras la compra del dia`() {
        val operations = investmentOperations(
            listOf(
                movement("vieja", "fondo", "compra", "2026-01-05"),
                movement("compra", "fondo", "compra", "2026-12-10"),
                movement("venta", "fondo", "venta", "2026-12-10"),
                movement("futura", "fondo", "compra", "2027-01-02"),
            ),
            products, listOf(account),
        )
        assertEquals(listOf("futura", "venta", "compra", "vieja"), operations.map { it.movement.id })
    }

    @Test
    fun `reconoce el alquiler, la cuenta y lo que abre cada operacion`() {
        val (rent, dividend, transfer) = investmentOperations(
            listOf(
                movement("a", "piso", "dividendo", "2026-12-03", account = SyncRepository.accountIdToRemoteId("cuenta")),
                movement("b", "fondo", "dividendo", "2026-12-02"),
                movement("c", "fondo", "traspaso", "2026-12-01", destination = "otro"),
            ),
            products, listOf(account),
        )
        assertEquals(OperationKind.RENT, rent.kind)
        assertEquals("Bróker", rent.accountName)
        assertEquals("a", rent.target)
        assertEquals(OperationKind.DIVIDEND, dividend.kind)
        assertNull(dividend.accountName)
        assertEquals("product:fondo", transfer.target)
        assertNull(transfer.destinationName)
        assertTrue(transfer.involves("otro"))
        assertFalse(transfer.involves("piso"))
    }

    @Test
    fun `un producto eliminado deja la operacion sin nombre y un tipo desconocido no aparece`() {
        val operations = investmentOperations(
            listOf(movement("a", "borrado", "compra", "2026-12-03"), movement("b", "fondo", "otro", "2026-12-03")), products, emptyList(),
        )
        assertEquals(listOf("a"), operations.map { it.movement.id })
        assertNull(operations.single().productName)
    }

    @Test
    fun `los ultimos doce meses incluyen los que no tienen aportaciones`() {
        val period = requireNotNull(contributionPeriod(contributions(), YearMonth.of(2026, 12), all = false))
        assertEquals(12, period.months.size)
        assertEquals(YearMonth.of(2026, 1) to 0L, period.months.first())
        assertEquals(YearMonth.of(2026, 12) to 300L, period.months.last())
        assertEquals(500L, period.totalMinor)
        assertEquals(listOf("b" to 300L, "a" to 200L), period.products)
        assertTrue(period.hasEarlier)
    }

    @Test
    fun `ver todas empieza en la primera aportacion`() {
        val period = requireNotNull(contributionPeriod(contributions(), YearMonth.of(2026, 12), all = true))
        assertEquals(YearMonth.of(2025, 6), period.months.first().first)
        assertEquals(19, period.months.size)
        assertEquals(600L, period.totalMinor)
        assertTrue(period.hasEarlier)
    }

    @Test
    fun `un periodo corto no inventa meses anteriores y sin meses no hay periodo`() {
        val single = PortfolioContributions(listOf(YearMonth.of(2026, 12)), listOf(100L), emptyList(), emptyList())
        val period = requireNotNull(contributionPeriod(single, YearMonth.of(2026, 12), all = false))
        assertEquals(1, period.months.size)
        assertFalse(period.hasEarlier)
        assertNull(contributionPeriod(PortfolioContributions(emptyList(), emptyList(), emptyList(), emptyList()), YearMonth.of(2026, 12), false))
    }

    @Test
    fun `la ganancia de una aportacion falta si no se sabe cuanto vale`() {
        val known = PortfolioContribution(LocalDate.of(2026, 1, 1), "a", 100_00L, 125_00L)
        assertEquals(25_00L, known.gainMinor)
        assertEquals(0, BigDecimal("0.25").compareTo(known.gainRate))
        val unknown = known.copy(valueMinor = null)
        assertNull(unknown.gainMinor)
        assertNull(unknown.gainRate)
    }

    private fun contributions() = PortfolioContributions(
        months = listOf(YearMonth.of(2025, 6), YearMonth.of(2026, 3), YearMonth.of(2026, 12)),
        totalMinor = listOf(100L, 200L, 300L),
        products = listOf(
            PortfolioContributionSeries("a", listOf(100L, 200L, 0L)),
            PortfolioContributionSeries("b", listOf(0L, 0L, 300L)),
        ),
        entries = emptyList(),
    )

    private fun product(id: String, name: String, type: String) =
        SyncProductoEntity(id, "perfil", name, null, type, "EUR", null, null, "2026-01-01T00:00:00Z")

    private fun movement(id: String, product: String, type: String, date: String, account: String? = null, destination: String? = null) =
        SyncMovimientoEntity(
            id, "perfil", product, LocalDate.parse(date).toEpochDay(), type, "1", 100L, null, account, "app", null, null,
            "2026-01-01T00:00:00Z", destinoId = destination,
        )
}
