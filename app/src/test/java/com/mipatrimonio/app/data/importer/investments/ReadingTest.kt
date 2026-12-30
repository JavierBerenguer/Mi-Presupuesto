package com.mipatrimonio.app.data.importer.investments

import java.time.LocalDate
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ReadingTest {
    @Test fun reimportarMyInvestorConservaLaPerdidaComoComision() = runTest {
        val csv = "Fecha;Coste;Valor;Resultado\n10/03/2025;0;0;-12,34"
        val files = listOf("IE00BYX5NX33.csv" to csv.toByteArray())
        val market = ImportCases().market
        var portfolio = CarteraImportacion(emptyList(), emptyList(), emptyList())
        repeat(2) {
            val result = importarInversiones(portfolio, market, null, true, files, null, hoy = LocalDate.of(2026, 1, 1))
            assertEquals(emptyList<Any>(), result.previa["errores"])
            portfolio = result.cartera
            val loss = portfolio.movimientos.single()
            assertEquals("comision", loss["tipo"])
            assertEquals(0, loss.num("importe").compareTo("12.34".toBigDecimal()))
            assertEquals(0, loss.num("unidades").signum())
            assertEquals("Pérdida de un reembolso (MyInvestor no da la fecha de venta)", loss["nota"])
        }
    }

    @Test fun numerosYFechas() = ReadingCases.numbersAndDates()
    @Test fun separadoresYCodificaciones() = ReadingCases.text()
    @Test fun seleccionDeHojaTiposYFilasVacias() = ReadingCases.excel()
    @Test fun limitesDeTamanoExcelDanadoYDoctype() = ReadingCases.invalid()
}
