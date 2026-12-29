package com.mipatrimonio.app.domain.calc.motor

import java.math.BigDecimal
import org.junit.Assert.*
import org.junit.Test

class FiscalTest {
    private val fondo = Producto("a", "Fondo", "fondo")
    private val destino = Producto("b", "Otro", "fondo")
    private fun op(fecha: String, tipo: String, unidades: Int, importe: Int) =
        Movimiento("a", dia(fecha), tipo, unidades.toDouble(), importe.toDouble())
    private fun entrada(vararg ops: Movimiento, producto: Producto = fondo) =
        MotorEntrada(dia("2026-04-01"), listOf(producto, destino), ops.toList())

    @Test fun ventasMismoDiaConYsinUnidades() {
        val venta = op("2025-03-01", "venta", 0, 7)
        val datos = entrada(op("2023-01-01", "compra", 1, 100), venta,
            venta.copy(unidades = 2.0, retencion = BigDecimal.ZERO))
        val informe = informeRenta(datos)
        assertNull(informe.ventas.first().adquisicion)
        assertNull(informe.ventas.first().unidades)
        assertTrue(informe.ventas.last().avisos.single().startsWith("Vendes más"))
        assertEquals(listOf(true, false), informe.retenciones.map { it.falta })
        assertEquals(listOf(null, BigDecimal.ZERO), informe.retenciones.map { it.retencion })
        assertEquals(0, informe.totales.saldo.compareTo(BigDecimal("-86")))
    }

    @Test fun traspasoMantieneFechasYCoste() {
        val datos = entrada(op("2020-01-02", "compra", 2, 60), op("2021-01-02", "compra", 2, 90),
            op("2022-01-02", "traspaso", 4, 200).copy(destino = "b", unidadesDestino = 8.0),
            op("2025-01-01", "venta", 6, 125).copy(producto = "b"))
        val venta = informeRenta(datos).ventas.single()
        assertEquals(listOf("2020-01-02", "2021-01-02"), venta.compras.map { it.fecha })
        assertEquals(0, venta.ganancia.compareTo(BigDecimal("20")))
    }

    @Test fun recompraHastaFinDeMesIncluido() {
        fun avisos(tipo: String, fecha: String, compra: String) = informeRenta(entrada(
            op("2018-01-01", "compra", 1, 200), op(fecha, "venta", 1, 100),
            op(compra, "compra", 1, 110), producto = fondo.copy(tipo = tipo),
        )).ventas.single().avisos
        assertTrue(avisos("accion", "2023-12-31", "2024-02-29").single().contains("dos meses"))
        assertTrue(avisos("etf", "2023-12-31", "2024-03-01").isEmpty())
        assertTrue(avisos("fondo", "2024-02-29", "2025-02-28").single().contains("doce meses"))
        assertTrue(avisos("fondo", "2024-02-29", "2025-03-01").isEmpty())
    }

    @Test fun pensionYAnosSinDatos() {
        val datos = entrada(op("2025-03-01", "venta", 0, 50), op("2026-02-01", "dividendo", 0, 1),
            producto = fondo.copy(tipo = "pension", nombre = "Plan; \"A\""))
        val informe = informeRenta(datos)
        assertEquals("2025", informe.ano)
        assertTrue(informe.ventas.isEmpty())
        assertEquals(0, informe.totales.rescates.compareTo(BigDecimal("50")))
        assertTrue(csvTexto(informe).contains("\"Plan; \"\"A\"\"\";01/03/2025;50,00\r\n"))
        assertTrue(informeRenta(datos, "1999").avisos.isEmpty())
        assertEquals("2026", informeRenta(entrada()).ano)
    }
}
