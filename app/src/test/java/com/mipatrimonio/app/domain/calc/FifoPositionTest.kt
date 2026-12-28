package com.mipatrimonio.app.domain.calc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate

class FifoPositionTest {
    private val date = LocalDate.of(2026, 1, 10)
    private val purchase = PositionMovement(
        "1", "a", date, "compra", BigDecimal("101"), comision = BigDecimal.ONE, origen = "movil",
    )

    @Test fun usaElUltimoCierreValidoSinCambiarLaCompra() {
        val closes = mapOf(
            date.plusDays(1) to BigDecimal.ONE,
            date to BigDecimal.ZERO,
            date.minusDays(5) to BigDecimal("3"),
        )
        for (origin in listOf("movil", "notificacion")) {
            val m = purchase.copy(origen = origin)
            assertEquals(BigDecimal("33.3333333333"), m.completeUnits(true, closes)?.unidades)
            assertEquals(BigDecimal.ZERO, m.unidades)
            assertEquals(BigDecimal("4.0000000000"), m.completeUnits(true, closes + (date to BigDecimal("25")))?.unidades)
            assertNull(m.completeUnits(true, mapOf(date.minusDays(6) to BigDecimal.ONE)))
            assertNull(m.completeUnits(true, emptyMap()))
        }
    }

    @Test fun respetaUnidadesConfirmadasProductosManualesYOtrosOrigenes() {
        assertEquals(purchase, purchase.completeUnits(false, emptyMap()))
        for (m in listOf(
            purchase.copy(unidades = BigDecimal.ONE),
            purchase.copy(origen = "pc"),
            purchase.copy(tipo = "venta"),
        )) assertEquals(m, m.completeUnits(true, emptyMap()))
    }

    @Test fun traspasoParcialSinUnidadesReparteElCoste() {
        val transfer = PositionMovement(
            "2", "a", date, "traspaso", BigDecimal("40"), destino = "b", unidadesDestino = BigDecimal("2"),
        )
        val result = calculatePositions(setOf("a", "b"), listOf(purchase.copy(importe = BigDecimal("100")), transfer))
        assertEquals(0, result.getValue("a").aportado.compareTo(BigDecimal("60")))
        assertEquals(0, result.getValue("b").aportado.compareTo(BigDecimal("40")))
        assertEquals(0, result.getValue("b").unidades.compareTo(BigDecimal("2")))
        assertEquals(BigDecimal.ZERO, result.getValue("a").realizado)
    }

    @Test fun destinoBorradoNoSeRecrea() {
        val transfer = PositionMovement("2", "a", date, "traspaso", BigDecimal.TEN, destino = "b", total = true)
        val result = calculatePositions(setOf("a"), listOf(transfer, purchase))
        assertEquals(setOf("a"), result.keys)
        assertEquals(0, result.getValue("a").aportado.signum())
    }
}
