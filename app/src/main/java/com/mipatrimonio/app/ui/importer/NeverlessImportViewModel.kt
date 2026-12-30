package com.mipatrimonio.app.ui.importer

import android.net.Uri
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mipatrimonio.app.R
import com.mipatrimonio.app.data.importer.NeverlessCsvValidation
import com.mipatrimonio.app.data.importer.NeverlessError
import com.mipatrimonio.app.data.importer.NeverlessException
import com.mipatrimonio.app.data.importer.NeverlessPlan
import com.mipatrimonio.app.data.importer.NeverlessPreview
import com.mipatrimonio.app.data.importer.CsvTable
import com.mipatrimonio.app.data.importer.validateNeverlessCsv
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class NeverlessImportUiState(
    val preview: NeverlessPreview? = null,
    val result: NeverlessPlan? = null,
    val busy: Boolean = false,
    @StringRes val error: Int? = null,
) {
    val canConfirm: Boolean
        get() = !busy && preview != null &&
            (preview.plan.operations.isNotEmpty() || preview.plan.balances.isNotEmpty())

    @StringRes
    internal fun errorForMode(localOnly: Boolean): Int? {
        if (!localOnly) return error
        return when (error) {
            R.string.neverless_no_account -> R.string.neverless_no_account_local
            R.string.neverless_error_cloud_data, R.string.neverless_offline,
            R.string.neverless_no_session, R.string.neverless_no_profile -> R.string.neverless_error_import
            else -> error
        }
    }
}

class NeverlessImportViewModel(
    private val read: suspend (Uri) -> ByteArray,
    private val prepare: suspend (CsvTable) -> NeverlessPreview,
    private val save: suspend (NeverlessPreview) -> NeverlessPlan,
) : ViewModel() {
    private val state = MutableStateFlow(NeverlessImportUiState())
    val uiState = state.asStateFlow()

    fun chooseFile(uri: Uri) {
        if (state.value.busy) return
        state.value = NeverlessImportUiState(busy = true)
        viewModelScope.launch {
            val validation = try {
                withContext(Dispatchers.IO) { validateNeverlessCsv(read(uri)) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                state.value = NeverlessImportUiState(error = R.string.neverless_error_read)
                return@launch
            }
            when (validation) {
                is NeverlessCsvValidation.Invalid -> state.value = NeverlessImportUiState(
                    error = when (validation.reason) {
                        NeverlessCsvValidation.Reason.TOO_LARGE -> R.string.neverless_error_size
                        NeverlessCsvValidation.Reason.NOT_UTF8 -> R.string.neverless_error_utf8
                        NeverlessCsvValidation.Reason.NOT_NEVERLESS -> R.string.neverless_error_format
                        NeverlessCsvValidation.Reason.NO_DATA -> R.string.neverless_error_no_data
                    },
                )
                is NeverlessCsvValidation.Valid -> runImport {
                    NeverlessImportUiState(preview = prepare(validation.table))
                }
            }
        }
    }

    fun confirm() {
        val current = state.value
        if (!current.canConfirm) return
        val preview = current.preview ?: return
        state.value = current.copy(busy = true, error = null)
        viewModelScope.launch {
            runImport { NeverlessImportUiState(result = save(preview)) }
        }
    }

    private suspend fun runImport(action: suspend () -> NeverlessImportUiState) {
        state.value = try {
            withContext(Dispatchers.IO) { action() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val reason = (e as? NeverlessException)?.reason
            val error = when (reason) {
                NeverlessError.SESSION -> R.string.neverless_no_session
                NeverlessError.PROFILE -> R.string.neverless_no_profile
                NeverlessError.CONNECTION -> R.string.neverless_offline
                NeverlessError.NO_ACCOUNT -> R.string.neverless_no_account
                NeverlessError.MULTIPLE_ACCOUNTS -> R.string.neverless_multiple_accounts
                NeverlessError.CHANGED -> R.string.neverless_changed
                NeverlessError.INVALID -> R.string.neverless_error_cloud_data
                NeverlessError.SAVE, null -> R.string.neverless_error_import
            }
            NeverlessImportUiState(error = error)
        }
    }
}
