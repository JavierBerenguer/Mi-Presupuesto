package com.mipatrimonio.app.ui.importer

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mipatrimonio.app.R
import com.mipatrimonio.app.data.importer.investments.LocalImport
import com.mipatrimonio.app.data.importer.investments.MAX_IMPORT_BYTES
import com.mipatrimonio.app.data.importer.investments.Registro
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Suppress("UNCHECKED_CAST")
internal fun Registro.rows(key: String) = this[key] as? List<Registro> ?: emptyList()

internal data class TransferChoice(val source: String, val dates: List<LocalDate?>) {
    fun answer(): Registro = mapOf(
        "origen" to source,
        "fechas" to dates.map { it?.toString() ?: "estimar" },
    )
}

internal fun Registro.sourceRef(id: String): String {
    val index = rows("productosNuevos").indexOfFirst { it["id"] == id }
    return if (index < 0) id else "nuevo:${index + 1}"
}

internal data class InvestmentReview(
    val text: String = "",
    val preview: Registro? = null,
    val choices: Map<String, TransferChoice> = emptyMap(),
    val dirty: Boolean = false,
    val busy: Boolean = false,
    val saved: Boolean = false,
    val message: String? = null,
) {
    val canConfirm: Boolean get() = preview != null && !dirty && !busy && !saved &&
        preview.rows("errores").isEmpty() && preview.rows("traspasosMyInvestor").all {
            choices[it["ref"]]?.source == "ninguno" || it["hecho"] == true
        } && listOf("añadidos", "saldos", "sustituidos", "cambiados").any {
            (preview[it] as? Number)?.toInt()?.let { n -> n > 0 } == true
        }
}

internal class InvestmentImportModel(
    private val app: Context,
    private val repo: LocalImport,
    private val myInvestor: Boolean,
) : ViewModel() {
    private val state = MutableStateFlow(InvestmentReview())
    val uiState = state.asStateFlow()
    private var files = emptyList<Pair<String, ByteArray>>()

    fun text(value: String) {
        if (!state.value.busy) state.value = InvestmentReview(text = value)
    }

    fun reset() {
        if (state.value.busy) return
        files = emptyList()
        state.value = InvestmentReview(text = state.value.text)
    }

    fun choose(ref: String, choice: TransferChoice) {
        val old = state.value
        if (!old.busy) state.value = old.copy(choices = old.choices + (ref to choice), dirty = true, message = null)
    }

    fun open(uris: List<Uri>) = process {
        files = uris.map(::readFile)
        review(InvestmentReview())
    }

    fun review() = process { old ->
        if (files.isEmpty()) require(old.text.toByteArray().size <= MAX_IMPORT_BYTES) { app.getString(R.string.inv_size) }
        review(old)
    }

    private suspend fun review(old: InvestmentReview): InvestmentReview {
        val text = old.text.takeIf { files.isEmpty() }
        val result = repo.preview(myInvestor, files, text, old.choices.mapValues { it.value.answer() })
        return old.copy(preview = result.previa, busy = false, dirty = false, message = null)
    }

    fun confirm() {
        if (!state.value.canConfirm) return
        process { old ->
            val result = repo.confirm(myInvestor, files, old.text.takeIf { files.isEmpty() },
                old.choices.mapValues { it.value.answer() })
            files = emptyList()
            InvestmentReview(preview = result.previa, saved = true)
        }
    }

    fun saveTemplate(uri: Uri) = process(R.string.inv_save_error) { old ->
        app.resources.openRawResource(R.raw.plantilla_inversiones).use { input ->
            checkNotNull(app.contentResolver.openOutputStream(uri, "wt")).use { input.copyTo(it) }
        }
        old.copy(message = app.getString(R.string.inv_saved_file))
    }

    private fun process(failure: Int = R.string.inv_error, action: suspend (InvestmentReview) -> InvestmentReview) {
        val old = state.value
        if (old.busy) return
        state.value = old.copy(busy = true, message = null)
        viewModelScope.launch {
            state.value = try {
                withContext(Dispatchers.IO) { action(old) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (old.preview == null) files = emptyList()
                old.copy(message = (e as? IllegalArgumentException)?.message ?: app.getString(failure))
            }
        }
    }

    private fun readFile(uri: Uri): Pair<String, ByteArray> {
        val resolver = app.contentResolver
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: uri.lastPathSegment.orEmpty()
        val bytes = ByteArrayOutputStream()
        checkNotNull(resolver.openInputStream(uri)).use { input ->
            val chunk = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val n = input.read(chunk)
                if (n < 0) break
                require(bytes.size() + n <= MAX_IMPORT_BYTES) { app.getString(R.string.inv_size) }
                bytes.write(chunk, 0, n)
            }
        }
        return name to bytes.toByteArray()
    }
}
