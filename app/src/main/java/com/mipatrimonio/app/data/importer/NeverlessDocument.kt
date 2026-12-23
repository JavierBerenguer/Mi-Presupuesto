package com.mipatrimonio.app.data.importer

import android.content.ContentResolver
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

const val NEVERLESS_MAX_BYTES: Int = 2 * 1024 * 1024

sealed interface NeverlessCsvValidation {
    data class Valid(val table: CsvTable) : NeverlessCsvValidation
    data class Invalid(val reason: Reason) : NeverlessCsvValidation

    enum class Reason { TOO_LARGE, NOT_UTF8, NOT_NEVERLESS, NO_DATA }
}

fun validateNeverlessCsv(bytes: ByteArray): NeverlessCsvValidation {
    if (bytes.size > NEVERLESS_MAX_BYTES) {
        return NeverlessCsvValidation.Invalid(NeverlessCsvValidation.Reason.TOO_LARGE)
    }
    val text = runCatching {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    }.getOrElse {
        return NeverlessCsvValidation.Invalid(NeverlessCsvValidation.Reason.NOT_UTF8)
    }
    val table = CsvParser.parse(text)
    if (!table.headers.containsAll(NEVERLESS_COLUMNS)) {
        return NeverlessCsvValidation.Invalid(NeverlessCsvValidation.Reason.NOT_NEVERLESS)
    }
    if (table.rows.isEmpty()) {
        return NeverlessCsvValidation.Invalid(NeverlessCsvValidation.Reason.NO_DATA)
    }
    return NeverlessCsvValidation.Valid(table)
}

private val NEVERLESS_COLUMNS = listOf(
    "Type",
    "Date",
    "Amount received",
    "Asset received",
    "Amount sent",
    "Asset sent",
    "Fee",
    "Asset of the fee",
    "Description",
    "USD price of asset received",
    "USD price of asset sent",
    "ID",
)

class NeverlessDocumentReader(private val resolver: ContentResolver) {
    suspend fun read(uri: Uri): ByteArray = withContext(Dispatchers.IO) {
        resolver.openInputStream(uri)?.use { it.readLimited(NEVERLESS_MAX_BYTES + 1) }
            ?: throw IllegalArgumentException("No se pudo abrir el archivo seleccionado")
    }

    private fun InputStream.readLimited(limit: Int): ByteArray {
        val output = ByteArrayOutputStream(minOf(limit, 8 * 1024))
        val buffer = ByteArray(8 * 1024)
        while (output.size() < limit) {
            val count = read(buffer, 0, minOf(buffer.size, limit - output.size()))
            if (count <= 0) break
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }
}
