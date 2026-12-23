package com.mipatrimonio.app.data.importer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NeverlessDocumentTest {
    @Test fun `valida extracto completo con una fila`() {
        assertTrue(validateNeverlessCsv(validCsv().toByteArray()) is NeverlessCsvValidation.Valid)
    }

    @Test fun `acepta BOM UTF8`() {
        assertTrue(validateNeverlessCsv(("\uFEFF" + validCsv()).toByteArray()) is NeverlessCsvValidation.Valid)
    }

    @Test fun `acepta columnas en otro orden`() {
        val headers = requiredHeaders().reversed()
        val csv = "${headers.joinToString(",")}\n${headers.indices.joinToString(",") { "value" }}"

        assertTrue(validateNeverlessCsv(csv.toByteArray()) is NeverlessCsvValidation.Valid)
    }

    @Test fun `rechaza cabecera sin ID`() {
        val csv = requiredHeaders().filterNot { it == "ID" }.joinToString(",") + "\nrow"

        assertEquals(
            NeverlessCsvValidation.Invalid(NeverlessCsvValidation.Reason.NOT_NEVERLESS),
            validateNeverlessCsv(csv.toByteArray()),
        )
    }

    @Test fun `rechaza archivo con solo cabecera`() {
        assertEquals(
            NeverlessCsvValidation.Invalid(NeverlessCsvValidation.Reason.NO_DATA),
            validateNeverlessCsv(requiredHeaders().joinToString(",").toByteArray()),
        )
    }

    @Test fun `rechaza archivo mayor de dos megabytes`() {
        assertEquals(
            NeverlessCsvValidation.Invalid(NeverlessCsvValidation.Reason.TOO_LARGE),
            validateNeverlessCsv(ByteArray(NEVERLESS_MAX_BYTES + 1)),
        )
    }

    @Test fun `rechaza UTF8 mal formado`() {
        assertEquals(
            NeverlessCsvValidation.Invalid(NeverlessCsvValidation.Reason.NOT_UTF8),
            validateNeverlessCsv(byteArrayOf(0xC3.toByte(), 0x28)),
        )
    }

    private fun validCsv(): String = requiredHeaders().joinToString(",") + "\n" +
        requiredHeaders().indices.joinToString(",") { "value" }

    private fun requiredHeaders() = listOf(
        "Type", "Date", "Amount received", "Asset received", "Amount sent", "Asset sent",
        "Fee", "Asset of the fee", "Description", "USD price of asset received",
        "USD price of asset sent", "ID",
    )
}
