package com.mipatrimonio.app.data.export

import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.AccountType
import java.io.ByteArrayInputStream
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.zip.ZipInputStream
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountShareCsvExportTest {
    @Test fun `cuentas incluye porcentaje y saldos reales`() {
        val data = CsvExportData(
            accounts = listOf(
                Account("a", "Conjunta", AccountType.CORRIENTE, "EUR", 60_000, false, 1, shareBasisPoints = 5_000),
            ),
            categories = emptyList(), transactions = emptyList(), transfers = emptyList(), budgets = emptyList(),
        )
        val archive = CsvExportService.create(data, LocalDate.of(2026, 1, 1), ZoneOffset.UTC)
        val csv = ZipInputStream(ByteArrayInputStream(archive.bytes)).use { zip ->
            var value: String? = null
            while (value == null) {
                val entry = zip.nextEntry ?: break
                if (entry.name == "cuentas.csv") value = zip.readBytes().toString(Charsets.UTF_8)
            }
            requireNotNull(value)
        }
        assertTrue(csv.contains("porcentaje_patrimonio"))
        assertTrue(csv.contains(";50;600,00;600,00;"))
    }
}
