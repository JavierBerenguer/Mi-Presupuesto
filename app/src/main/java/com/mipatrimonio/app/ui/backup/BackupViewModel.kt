package com.mipatrimonio.app.ui.backup

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mipatrimonio.app.data.backup.BackupData
import com.mipatrimonio.app.data.backup.BackupException
import com.mipatrimonio.app.data.backup.BackupFileAccess
import com.mipatrimonio.app.data.backup.BackupService
import com.mipatrimonio.app.data.backup.BackupSummary
import com.mipatrimonio.app.data.backup.CloudBackupContainer
import com.mipatrimonio.app.data.sync.CloudAccessException
import com.mipatrimonio.app.data.sync.CloudBackupInfo
import com.mipatrimonio.app.data.export.CsvExportFileAccess
import com.mipatrimonio.app.data.export.CsvExportService
import com.mipatrimonio.app.data.sync.CloudBackupDamagedException
import com.mipatrimonio.app.data.sync.CloudBackupMissingException
import com.mipatrimonio.app.data.sync.CloudBackupNoSessionException
import com.mipatrimonio.app.data.sync.CloudBackupRepository
import com.mipatrimonio.app.data.sync.CloudBackupStatus
import com.mipatrimonio.app.data.sync.CloudBackupStorageException
import com.mipatrimonio.app.data.sync.CloudBackupTooLargeException
import com.mipatrimonio.app.data.sync.SyncConnectionException
import com.mipatrimonio.app.data.sync.SyncSessionExpiredException
import java.time.LocalDate
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class BackupPasswordError { TOO_SHORT, DOES_NOT_MATCH }
enum class BackupNotice { CREATED, RESTORED, CSV_EXPORTED, EXCEL_EXPORTED, NO_INVESTMENTS }
enum class CloudBackupAvailability { LOADING, NO_SESSION, OFFLINE, MISSING, PRESENT, ERROR, LOCKED }
enum class CloudBackupMessage { SESSION_EXPIRED, STORAGE_ERROR, MISSING, DAMAGED, TOO_LARGE, SENT_UNVERIFIED }
enum class CloudBackupOperation { CHECKING, UPLOADING, DOWNLOADING }
enum class BackupOperation { CREATING, RESTORING, EXPORTING }
enum class BackupExportFormat { CSV, EXCEL }

data class CloudBackupUiState(
    val encrypted: Boolean = false,
    val accessReason: Int? = null,
    val availability: CloudBackupAvailability = CloudBackupAvailability.LOADING,
    val uploadedAt: String? = null,
    val busy: Boolean = false,
    val showReplacementConfirmation: Boolean = false,
    val showCreatePassword: Boolean = false,
    val showRestorePassword: Boolean = false,
    val passwordError: BackupPasswordError? = null,
    val message: CloudBackupMessage? = null,
    val storageErrorCode: Int? = null,
    val sentRecordCount: Int? = null,
    val operation: CloudBackupOperation? = null,
) {
    val canUpload: Boolean get() = !busy && availability in setOf(CloudBackupAvailability.MISSING, CloudBackupAvailability.PRESENT)
    val canRestore: Boolean get() = !busy && availability == CloudBackupAvailability.PRESENT
    val canRetry: Boolean get() = !busy && availability in setOf(
        CloudBackupAvailability.OFFLINE, CloudBackupAvailability.ERROR, CloudBackupAvailability.LOCKED,
    )
}

data class BackupUiState(
    val busy: Boolean = false,
    val operation: BackupOperation? = null,
    val showCreatePassword: Boolean = false,
    val restoreUri: Uri? = null,
    val pendingCreate: Boolean = false,
    val restorePreview: BackupSummary? = null,
    val showRestoreConfirmation: Boolean = false,
    val passwordError: BackupPasswordError? = null,
    val notice: BackupNotice? = null,
    val createdRecordCount: Int = 0,
    val error: String? = null,
    val exportWarning: BackupExportFormat? = null,
    val pendingExport: BackupExportFormat? = null,
    val activeExport: BackupExportFormat? = null,
    val csvRowCounts: Map<String, Int> = emptyMap(),
)

class BackupViewModel(
    private val service: BackupService,
    private val files: BackupFileAccess,
    private val csvService: CsvExportService,
    private val csvFiles: CsvExportFileAccess,
    private val cloudRepository: CloudBackupRepository? = null,
    private val createCloudBackup: suspend (CharArray) -> Pair<ByteArray, BackupSummary> = service::create,
    private val verifyCloudBackup: suspend (ByteArray, CharArray, BackupSummary) -> BackupSummary = service::verify,
    private val createExcel: suspend () -> ByteArray? = { null },
) : ViewModel() {
    private val mutableState = MutableStateFlow(BackupUiState())
    val uiState: StateFlow<BackupUiState> = mutableState.asStateFlow()
    private val mutableCloudState = MutableStateFlow(CloudBackupUiState())
    val cloudState: StateFlow<CloudBackupUiState> = mutableCloudState.asStateFlow()
    private var createdBytes: ByteArray? = null
    private var createdSummary: BackupSummary? = null
    private var restoreData: BackupData? = null
    private data class PreparedExport(val bytes: ByteArray, val csvRowCounts: Map<String, Int> = emptyMap())

    private var preparedExport: PreparedExport? = null
    private var cloudRestoreBytes: ByteArray? = null
    private var cloudUserId: String? = null

    init {
        if (cloudRepository == null) {
            mutableCloudState.value = CloudBackupUiState(availability = CloudBackupAvailability.NO_SESSION)
        } else {
            refreshCloudStatus(showFailure = false)
        }
    }

    fun openCreatePassword() {
        mutableState.value = BackupUiState(showCreatePassword = true)
    }

    fun dismissDialog() {
        mutableState.value = mutableState.value.copy(
            showCreatePassword = false,
            restoreUri = null,
            restorePreview = null,
            showRestoreConfirmation = false,
            passwordError = null,
            error = null,
        )
        restoreData = null
    }

    fun refreshCloudStatus() = refreshCloudStatus(showFailure = true)

    private fun refreshCloudStatus(showFailure: Boolean) {
        val repository = cloudRepository ?: return
        viewModelScope.launch {
            mutableCloudState.value = mutableCloudState.value.copy(
                busy = true, message = null, storageErrorCode = null, operation = CloudBackupOperation.CHECKING,
            )
            runCatching { repository.info() }
                .onSuccess(::applyCloudStatus)
                .onFailure { showCloudError(it, showMessage = showFailure) }
        }
    }

    fun requestCloudUpload() {
        val repository = cloudRepository ?: return
        viewModelScope.launch {
            mutableCloudState.value = mutableCloudState.value.copy(
                busy = true, message = null, storageErrorCode = null, sentRecordCount = null,
                operation = CloudBackupOperation.CHECKING,
            )
            runCatching { repository.info() }
                .onSuccess { info ->
                    applyCloudStatus(info)
                    mutableCloudState.value = mutableCloudState.value.copy(
                        showReplacementConfirmation = info.status is CloudBackupStatus.Present,
                    )
                    if (info.status == CloudBackupStatus.Missing) confirmCloudReplacement()
                }
                .onFailure(::showCloudError)
        }
    }

    fun confirmCloudReplacement() {
        val encrypted = mutableCloudState.value.encrypted
        mutableCloudState.value = mutableCloudState.value.copy(
            showReplacementConfirmation = false,
            showCreatePassword = !encrypted,
        )
        if (encrypted) uploadCloud(null)
    }

    fun dismissCloudDialog() {
        cloudRestoreBytes?.fill(0)
        cloudRestoreBytes = null
        mutableCloudState.value = mutableCloudState.value.copy(
            showReplacementConfirmation = false,
            showCreatePassword = false,
            showRestorePassword = false,
            passwordError = null,
        )
    }

    fun prepareCloudUpload(password: String, confirmation: String) {
        val validation = validatePassword(password, confirmation)
        if (validation != null) {
            mutableCloudState.value = mutableCloudState.value.copy(passwordError = validation)
            return
        }
        uploadCloud(password.toCharArray())
    }

    private fun uploadCloud(password: CharArray?) {
        val repository = cloudRepository ?: return
        val owner = cloudUserId
        viewModelScope.launch {
            mutableCloudState.value = mutableCloudState.value.copy(
                busy = true,
                operation = CloudBackupOperation.UPLOADING,
                showCreatePassword = false,
                passwordError = null,
                message = null,
            )
            var bytes: ByteArray? = null
            var uploaded = false
            runCatching {
                lateinit var summary: BackupSummary
                repository.uploadPrepared(owner) { key ->
                    val created = when {
                        key != null -> service.createCloud(key)
                        password != null -> {
                            val copy = password.copyOf()
                            try {
                                createCloudBackup(copy)
                            } finally {
                                copy.fill('\u0000')
                            }
                        }
                        else -> throw CloudBackupNoSessionException()
                    }
                    bytes = created.first
                    summary = created.second
                    if (key != null) {
                        val data = service.inspectCloud(created.first, key)
                        if (BackupSummary(data.createdAt, data.visibleCounts(), data.counts()) != summary) {
                            throw CloudBackupDamagedException()
                        }
                    } else {
                        verifyCloudBackup(created.first, requireNotNull(password), summary)
                    }
                    created.first
                }
                uploaded = true
                repository.downloadWithKey(owner) { downloaded, _ ->
                    try {
                        check(downloaded.contentEquals(requireNotNull(bytes)))
                    } finally {
                        downloaded.fill(0)
                    }
                }
                summary
            }.onSuccess { summary ->
                val refreshed = runCatching { repository.status() }.getOrNull()
                val uploadedAt = (refreshed as? CloudBackupStatus.Present)?.uploadedAt
                    ?: Instant.now().toString()
                mutableCloudState.value = mutableCloudState.value.copy(
                    availability = CloudBackupAvailability.PRESENT,
                    uploadedAt = uploadedAt,
                    busy = false,
                    operation = null,
                    sentRecordCount = summary.counts.values.sum(),
                    message = null,
                )
            }.onFailure { error ->
                if (uploaded) {
                    mutableCloudState.value = mutableCloudState.value.copy(
                        availability = CloudBackupAvailability.PRESENT,
                        // La fecha anterior ya no corresponde: el envío ha sustituido a esa copia.
                        uploadedAt = null,
                        busy = false,
                        operation = null,
                        message = CloudBackupMessage.SENT_UNVERIFIED,
                    )
                } else if (error is BackupException) {
                    showError(error)
                    mutableCloudState.value = mutableCloudState.value.copy(busy = false, operation = null)
                } else {
                    showCloudError(error)
                }
            }
            password?.fill('\u0000')
            bytes?.fill(0)
        }
    }

    fun requestCloudRestore() {
        val repository = cloudRepository ?: return
        viewModelScope.launch {
            mutableCloudState.value = mutableCloudState.value.copy(
                busy = true, message = null, storageErrorCode = null, operation = CloudBackupOperation.DOWNLOADING,
            )
            runCatching {
                repository.downloadWithKey(cloudUserId) { bytes, key ->
                    cloudRestoreBytes?.fill(0)
                    cloudRestoreBytes = null
                    if (CloudBackupContainer.matches(bytes)) {
                        try {
                            val data = service.inspectCloud(bytes, key ?: throw CloudBackupDamagedException())
                            previewCloudRestore(data)
                        } finally {
                            bytes.fill(0)
                        }
                    } else {
                        if (key != null && !CloudBackupContainer.usesPassword(bytes)) {
                            bytes.fill(0)
                            throw CloudBackupDamagedException()
                        }
                        cloudRestoreBytes = bytes
                        mutableCloudState.value = mutableCloudState.value.copy(
                            busy = false, operation = null, showRestorePassword = true,
                        )
                    }
                }
            }.onFailure(::showCloudError)
        }
    }

    private fun previewCloudRestore(data: BackupData) {
        restoreData = data
        mutableState.value = BackupUiState(
            restorePreview = BackupSummary(data.createdAt, data.visibleCounts(), data.counts()),
            showRestoreConfirmation = true,
        )
        mutableCloudState.value = mutableCloudState.value.copy(busy = false, operation = null)
    }

    fun inspectCloudRestore(password: String) {
        val bytes = cloudRestoreBytes ?: return
        if (password.length < MIN_PASSWORD_LENGTH) {
            mutableCloudState.value = mutableCloudState.value.copy(passwordError = BackupPasswordError.TOO_SHORT)
            return
        }
        val passwordChars = password.toCharArray()
        viewModelScope.launch {
            mutableCloudState.value = mutableCloudState.value.copy(
                busy = true,
                operation = CloudBackupOperation.DOWNLOADING,
                showRestorePassword = false,
                passwordError = null,
            )
            runCatching { service.inspect(bytes, passwordChars) }
                .onSuccess(::previewCloudRestore)
                .onFailure { error ->
                    showError(error)
                    mutableCloudState.value = mutableCloudState.value.copy(busy = false, operation = null)
                }
            passwordChars.fill('\u0000')
            cloudRestoreBytes?.fill(0)
            cloudRestoreBytes = null
        }
    }

    fun prepareCreate(password: String, confirmation: String) {
        val validation = validatePassword(password, confirmation)
        if (validation != null) {
            mutableState.value = mutableState.value.copy(passwordError = validation)
            return
        }
        viewModelScope.launch {
            mutableState.value = BackupUiState(busy = true, operation = BackupOperation.CREATING)
            runCatching { service.create(password.toCharArray()) }
                .onSuccess { (bytes, summary) ->
                    createdBytes = bytes
                    createdSummary = summary
                    mutableState.value = BackupUiState(pendingCreate = true)
                }
                .onFailure(::showError)
        }
    }

    fun createPickerOpened() {
        mutableState.value = mutableState.value.copy(pendingCreate = false)
    }

    fun cancelPendingCreate() {
        createdBytes?.fill(0)
        createdBytes = null
        createdSummary = null
        mutableState.value = BackupUiState()
    }

    fun writeAndVerify(uri: Uri, password: String) {
        val bytes = createdBytes ?: return
        val expected = createdSummary ?: return
        viewModelScope.launch {
            mutableState.value = BackupUiState(busy = true, operation = BackupOperation.CREATING)
            runCatching {
                files.write(uri, bytes)
                val written = files.read(uri)
                service.verify(written, password.toCharArray(), expected)
            }.onSuccess { summary ->
                createdBytes?.fill(0)
                createdBytes = null
                createdSummary = null
                mutableState.value = BackupUiState(
                    notice = BackupNotice.CREATED,
                    createdRecordCount = summary.counts.values.sum(),
                )
            }.onFailure { error ->
                createdBytes?.fill(0)
                createdBytes = null
                createdSummary = null
                showError(error)
            }
        }
    }

    fun chooseRestore(uri: Uri) {
        mutableState.value = BackupUiState(restoreUri = uri)
    }

    fun inspectRestore(password: String) {
        val uri = mutableState.value.restoreUri ?: return
        if (password.length < MIN_PASSWORD_LENGTH) {
            mutableState.value = mutableState.value.copy(passwordError = BackupPasswordError.TOO_SHORT)
            return
        }
        viewModelScope.launch {
            mutableState.value = BackupUiState(busy = true, operation = BackupOperation.RESTORING)
            runCatching {
                service.inspect(files.read(uri), password.toCharArray())
            }.onSuccess { data ->
                restoreData = data
                mutableState.value = BackupUiState(
                    restorePreview = BackupSummary(data.createdAt, data.visibleCounts(), data.counts()),
                    showRestoreConfirmation = true,
                )
            }.onFailure(::showError)
        }
    }

    fun confirmRestore() {
        val data = restoreData ?: return
        viewModelScope.launch {
            mutableState.value = BackupUiState(busy = true, operation = BackupOperation.RESTORING)
            runCatching { service.restore(data) }
                .onSuccess {
                    restoreData = null
                    mutableState.value = BackupUiState(notice = BackupNotice.RESTORED)
                }
                .onFailure(::showError)
        }
    }

    fun clearMessage() {
        mutableState.value = mutableState.value.copy(notice = null, error = null)
    }

    fun clearCloudMessage() {
        mutableCloudState.value = mutableCloudState.value.copy(
            message = null, storageErrorCode = null, sentRecordCount = null,
        )
    }

    fun openExportWarning(format: BackupExportFormat) {
        if (mutableState.value.busy) return
        mutableState.value = mutableState.value.copy(exportWarning = format, error = null)
    }

    fun dismissExportWarning() {
        mutableState.value = mutableState.value.copy(exportWarning = null)
    }

    fun prepareExport() {
        val format = mutableState.value.exportWarning ?: return
        mutableState.value = BackupUiState(busy = true, operation = BackupOperation.EXPORTING, activeExport = format)
        viewModelScope.launch {
            try {
                preparedExport = when (format) {
                    BackupExportFormat.CSV -> csvService.create().let { PreparedExport(it.bytes, it.rowCounts) }
                    BackupExportFormat.EXCEL -> createExcel()?.let { PreparedExport(it) }
                }
                mutableState.value = if (preparedExport == null) {
                    BackupUiState(notice = BackupNotice.NO_INVESTMENTS)
                } else {
                    BackupUiState(busy = true, pendingExport = format, activeExport = format)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                showExportError(format, error)
            }
        }
    }

    fun exportPickerOpened() {
        mutableState.value = mutableState.value.copy(pendingExport = null)
    }

    fun cancelExport() {
        val archive = preparedExport ?: return
        preparedExport = null
        archive.bytes.fill(0)
        mutableState.value = BackupUiState()
    }

    fun writeExport(uri: Uri) {
        val format = mutableState.value.activeExport ?: return
        val archive = preparedExport ?: return
        preparedExport = null
        mutableState.value = BackupUiState(busy = true, operation = BackupOperation.EXPORTING, activeExport = format)
        viewModelScope.launch {
            try {
                csvFiles.write(uri, archive.bytes)
                mutableState.value = BackupUiState(
                    notice = when (format) {
                        BackupExportFormat.CSV -> BackupNotice.CSV_EXPORTED
                        BackupExportFormat.EXCEL -> BackupNotice.EXCEL_EXPORTED
                    },
                    csvRowCounts = archive.csvRowCounts,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                showExportError(format, error)
            } finally {
                archive.bytes.fill(0)
            }
        }
    }

    override fun onCleared() {
        preparedExport?.bytes?.fill(0)
        super.onCleared()
    }

    private fun showExportError(format: BackupExportFormat, error: Exception) {
        if (format == BackupExportFormat.CSV) showError(error)
        else mutableState.value = BackupUiState(error = "")
    }

    private fun showError(error: Throwable) {
        mutableState.value = BackupUiState(error = (error as? BackupException)?.message ?: error.message.orEmpty())
    }

    private fun applyCloudStatus(info: CloudBackupInfo) {
        val status = info.status
        cloudUserId = info.userId
        mutableCloudState.value = mutableCloudState.value.copy(
            encrypted = info.encrypted,
            accessReason = null,
            availability = when (status) {
                is CloudBackupStatus.Present -> CloudBackupAvailability.PRESENT
                CloudBackupStatus.Missing -> CloudBackupAvailability.MISSING
                CloudBackupStatus.NoSession -> CloudBackupAvailability.NO_SESSION
            },
            uploadedAt = (status as? CloudBackupStatus.Present)?.uploadedAt,
            busy = false,
            operation = null,
            message = null,
            storageErrorCode = null,
        )
    }

    private fun showCloudError(error: Throwable, showMessage: Boolean = true) {
        mutableCloudState.value = mutableCloudState.value.copy(
            accessReason = (error as? CloudAccessException)?.reason,
            availability = when (error) {
                is CloudAccessException -> CloudBackupAvailability.LOCKED
                is SyncConnectionException -> CloudBackupAvailability.OFFLINE
                is SyncSessionExpiredException, is CloudBackupNoSessionException -> CloudBackupAvailability.NO_SESSION
                is CloudBackupMissingException -> CloudBackupAvailability.MISSING
                // El problema es de la copia, no de la conexión: se puede volver a enviar sin reintentar la consulta.
                is CloudBackupTooLargeException, is CloudBackupDamagedException -> mutableCloudState.value.availability
                else -> CloudBackupAvailability.ERROR
            },
            busy = false,
            operation = null,
            storageErrorCode = (error as? CloudBackupStorageException)?.statusCode,
            message = if (!showMessage || error is CloudAccessException) null else when (error) {
                is SyncSessionExpiredException -> CloudBackupMessage.SESSION_EXPIRED
                is CloudBackupMissingException -> CloudBackupMessage.MISSING
                is CloudBackupDamagedException -> CloudBackupMessage.DAMAGED
                is CloudBackupTooLargeException -> CloudBackupMessage.TOO_LARGE
                else -> CloudBackupMessage.STORAGE_ERROR
            },
        )
    }

    companion object {
        const val MIN_PASSWORD_LENGTH = 8
        fun suggestedFileName(today: LocalDate = LocalDate.now()) = "mi-patrimonio-$today.mipatrimonio"
        fun suggestedCsvFileName(today: LocalDate = LocalDate.now()) = "mi-patrimonio-csv-$today.zip"
        fun suggestedExcelFileName(today: LocalDate = LocalDate.now()) = "mi_patrimonio_datos_$today.xlsx"
        fun validatePassword(password: String, confirmation: String): BackupPasswordError? = when {
            password.length < MIN_PASSWORD_LENGTH -> BackupPasswordError.TOO_SHORT
            password != confirmation -> BackupPasswordError.DOES_NOT_MATCH
            else -> null
        }
    }
}
