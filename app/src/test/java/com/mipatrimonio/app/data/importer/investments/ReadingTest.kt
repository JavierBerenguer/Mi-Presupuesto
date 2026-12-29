package com.mipatrimonio.app.data.importer.investments

import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ReadingTest {
    @Test fun numerosYFechas() = ReadingCases.numbersAndDates()
    @Test fun separadoresYCodificaciones() = ReadingCases.text()
    @Test fun seleccionDeHojaTiposYFilasVacias() = ReadingCases.excel()
    @Test fun limitesDeTamanoExcelDanadoYDoctype() = ReadingCases.invalid()
}
