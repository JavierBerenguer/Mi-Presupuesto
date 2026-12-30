package com.mipatrimonio.app.ui.backup

import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.data.backup.BackupFileAccess
import com.mipatrimonio.app.data.backup.BackupRepository
import com.mipatrimonio.app.data.backup.BackupService
import com.mipatrimonio.app.data.backup.BackupException
import com.mipatrimonio.app.data.backup.CloudBackupContainer
import com.mipatrimonio.app.data.db.AccountEntity
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.export.CsvExportFileAccess
import com.mipatrimonio.app.data.export.CsvExportRepository
import com.mipatrimonio.app.data.export.CsvExportService
import com.mipatrimonio.app.data.sync.CloudBackupRepository
import com.mipatrimonio.app.data.sync.CloudAccessException
import com.mipatrimonio.app.data.sync.RemoteStorageSession
import com.mipatrimonio.app.data.sync.SyncConnectionException
import com.mipatrimonio.app.data.sync.SyncHttpRequest
import com.mipatrimonio.app.data.sync.SyncHttpResponse
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.AccountType
import com.mipatrimonio.app.domain.model.Transaction
import com.mipatrimonio.app.domain.model.TransactionSource
import com.mipatrimonio.app.domain.model.TransactionType
import java.time.LocalDate
import com.mipatrimonio.app.testutil.SettingsStoreRule
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import java.util.Base64
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupViewModelTest {
    @get:Rule val settingsRule = SettingsStoreRule()
    private lateinit var db: AppDatabase
    private val dispatcher = UnconfinedTestDispatcher()

    @Before fun setUp() {
        Dispatchers.setMain(dispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
    }

    @After fun tearDown() {
        db.close()
        Dispatchers.resetMain()
    }

    @Test
    fun `valida minimo y confirmacion de contraseña`() {
        assertEquals(BackupPasswordError.TOO_SHORT, BackupViewModel.validatePassword("corta", "corta"))
        assertEquals(BackupPasswordError.DOES_NOT_MATCH, BackupViewModel.validatePassword("12345678", "87654321"))
        assertNull(BackupViewModel.validatePassword("12345678", "12345678"))
    }

    @Test
    fun `restauracion muestra resumen y no toca datos hasta confirmar`() = runTest {
        val original = AccountEntity("a", "Original", "CORRIENTE", "EUR", 100, false, 1, 1)
        db.accountDao().insertAllForRestore(listOf(original))
        val files = MemoryFiles()
        var postRestoreCalled = false
        val service = BackupService(
            BackupRepository(db, settingsRule.repository, "test", { 1 }),
            afterRestore = { postRestoreCalled = true },
        )
        val viewModel = BackupViewModel(
            service, files, CsvExportService(CsvExportRepository(db)), files,
        )
        val uri = Uri.parse("content://test/copia")

        viewModel.openCreatePassword()
        viewModel.prepareCreate("12345678", "12345678")
        viewModel.uiState.first { it.pendingCreate }
        viewModel.createPickerOpened()
        viewModel.writeAndVerify(uri, "12345678")
        viewModel.uiState.first { it.notice == BackupNotice.CREATED }

        db.accountDao().deleteAllForRestore()
        db.accountDao().insertAllForRestore(listOf(original.copy(name = "Actual")))
        viewModel.clearMessage()
        viewModel.chooseRestore(uri)
        viewModel.inspectRestore("12345678")
        val preview = viewModel.uiState.first { it.showRestoreConfirmation }
        assertEquals(1, preview.restorePreview?.counts?.get("account"))
        assertEquals("Actual", db.accountDao().getAllForBackup().single().name)
        assertFalse(postRestoreCalled)

        viewModel.confirmRestore()
        viewModel.uiState.first { it.notice == BackupNotice.RESTORED }
        assertEquals(original, db.accountDao().getAllForBackup().single())
        assertTrue(postRestoreCalled)
    }

    @Test
    fun `exportacion CSV avisa escribe zip y muestra filas`() = runTest {
        db.accountDao().insertAllForRestore(
            listOf(AccountEntity("a", "Cuenta", "CORRIENTE", "EUR", 100, false, 1, 1)),
        )
        val files = MemoryFiles()
        val viewModel = BackupViewModel(
            BackupService(BackupRepository(db, settingsRule.repository, "test", { 1 })),
            files,
            CsvExportService(CsvExportRepository(db)),
            files,
        )
        val uri = Uri.parse("content://test/exportacion")

        viewModel.openExportWarning(BackupExportFormat.CSV)
        viewModel.uiState.first { it.exportWarning == BackupExportFormat.CSV }
        viewModel.prepareExport()
        viewModel.uiState.first { it.pendingExport == BackupExportFormat.CSV }
        viewModel.exportPickerOpened()
        viewModel.writeExport(uri)
        val final = viewModel.uiState.first { it.notice == BackupNotice.CSV_EXPORTED }

        assertEquals(1, final.csvRowCounts["cuentas.csv"])
        assertEquals(0, final.csvRowCounts["movimientos.csv"])
        assertTrue(files.read(uri).copyOfRange(0, 2).contentEquals(byteArrayOf('P'.code.toByte(), 'K'.code.toByte())))
    }

    @Test
    fun excelVacioNoAbreSelector() = runTest {
        val viewModel = excelViewModel(MemoryFiles()) { null }
        viewModel.openExportWarning(BackupExportFormat.EXCEL)
        viewModel.prepareExport()
        val state = viewModel.uiState.first { it.notice == BackupNotice.NO_INVESTMENTS }
        assertNull(state.pendingExport)
        assertFalse(state.busy)
    }

    @Test
    fun cancelarSelectorDeExcelDescartaElArchivo() = runTest {
        val files = MemoryFiles()
        val bytes = byteArrayOf(1, 2, 3)
        val viewModel = excelViewModel(files) { bytes }
        viewModel.openExportWarning(BackupExportFormat.EXCEL)
        viewModel.prepareExport()
        viewModel.uiState.first { it.pendingExport == BackupExportFormat.EXCEL }
        viewModel.exportPickerOpened()
        viewModel.cancelExport()
        val uri = Uri.parse("content://test/cancelado.xlsx")
        viewModel.writeExport(uri)
        assertFalse(files.contains(uri))
        assertTrue(bytes.all { it == 0.toByte() })
        assertFalse(viewModel.uiState.first().busy)
    }

    @Test
    fun otraOperacionConElSelectorAbiertoNoPierdeElArchivo() = runTest {
        val files = MemoryFiles()
        val viewModel = excelViewModel(files) { byteArrayOf(1, 2, 3) }
        viewModel.openExportWarning(BackupExportFormat.EXCEL)
        viewModel.prepareExport()
        viewModel.uiState.first { it.pendingExport == BackupExportFormat.EXCEL }
        viewModel.exportPickerOpened()
        viewModel.cancelPendingCreate()
        val uri = Uri.parse("content://test/exportacion.xlsx")
        viewModel.writeExport(uri)
        viewModel.uiState.first { it.notice == BackupNotice.EXCEL_EXPORTED }
        assertTrue(files.read(uri).contentEquals(byteArrayOf(1, 2, 3)))
    }

    @Test
    fun falloDeEscrituraDeExcelPermiteReintentar() = runTest {
        val files = MemoryFiles()
        var fail = true
        val viewModel = excelViewModel(files, CsvExportFileAccess { uri, bytes ->
            if (fail) throw java.io.IOException()
            files.write(uri, bytes)
        }) { byteArrayOf(1, 2, 3) }
        val uri = Uri.parse("content://test/exportacion.xlsx")
        suspend fun export() {
            viewModel.openExportWarning(BackupExportFormat.EXCEL)
            viewModel.prepareExport()
            viewModel.uiState.first { it.pendingExport == BackupExportFormat.EXCEL }
            viewModel.exportPickerOpened()
            viewModel.writeExport(uri)
        }
        export()
        assertFalse(viewModel.uiState.first { it.error != null }.busy)
        assertFalse(files.contains(uri))
        fail = false
        export()
        assertFalse(viewModel.uiState.first { it.notice == BackupNotice.EXCEL_EXPORTED }.busy)
        assertTrue(files.read(uri).contentEquals(byteArrayOf(1, 2, 3)))
        assertEquals("mi_patrimonio_datos_2025-01-02.xlsx", BackupViewModel.suggestedExcelFileName(java.time.LocalDate.of(2025, 1, 2)))
    }

    private fun excelViewModel(
        files: MemoryFiles,
        output: CsvExportFileAccess = files,
        create: suspend () -> ByteArray?,
    ) = BackupViewModel(
        BackupService(BackupRepository(db, settingsRule.repository, "test", { 1 })),
        files, CsvExportService(CsvExportRepository(db)), output, createExcel = create,
    )

    @Test
    fun `copia previa exige confirmar y cancelar no sube`() = runTest {
        var uploads = 0
        val cloud = cloudRepository { request ->
            if (request.pathAndQuery.contains("/list/")) {
                SyncHttpResponse(200, """[{"name":"copia-movil.mipatrimonio.b64","updated_at":"2026-12-18T10:00:00Z"}]""")
            } else {
                uploads++
                SyncHttpResponse(200, "{}")
            }
        }
        val viewModel = viewModel(cloud)
        viewModel.cloudState.first { !it.busy && it.availability == CloudBackupAvailability.PRESENT }

        viewModel.requestCloudUpload()
        viewModel.cloudState.first { it.showReplacementConfirmation }
        assertEquals(0, uploads)

        viewModel.dismissCloudDialog()
        assertFalse(viewModel.cloudState.value.showReplacementConfirmation)
        assertEquals(0, uploads)
    }

    @Test
    fun `descarga distinta no anuncia exito`() = runTest {
        var uploaded = false
        val cloud = cloudRepository { request ->
            when {
                request.pathAndQuery.contains("/list/") -> SyncHttpResponse(200, "[]")
                request.method == "POST" -> {
                    uploaded = true
                    SyncHttpResponse(200, "{}")
                }
                else -> SyncHttpResponse(200, Base64.getEncoder().encodeToString(byteArrayOf(9, 8, 7)))
            }
        }
        val viewModel = viewModel(cloud)
        viewModel.cloudState.first { !it.busy && it.availability == CloudBackupAvailability.MISSING }

        viewModel.requestCloudUpload()
        viewModel.cloudState.first { it.showCreatePassword }
        viewModel.prepareCloudUpload("12345678", "12345678")
        val final = viewModel.cloudState.first { !it.busy && it.message == CloudBackupMessage.SENT_UNVERIFIED }

        assertTrue(uploaded)
        assertNull(final.sentRecordCount)
    }

    @Test
    fun `envio sin verificar no conserva la fecha de la copia anterior`() = runTest {
        val cloud = cloudRepository { request ->
            when {
                request.pathAndQuery.contains("/list/") -> SyncHttpResponse(
                    200,
                    """[{"name":"copia-movil.mipatrimonio.b64","updated_at":"2026-12-01T10:00:00Z"}]""",
                )
                request.method == "POST" -> SyncHttpResponse(200, "{}")
                else -> throw SyncConnectionException("sin red")
            }
        }
        val viewModel = viewModel(cloud)
        viewModel.cloudState.first { !it.busy && it.uploadedAt == "2026-12-01T10:00:00Z" }

        viewModel.requestCloudUpload()
        viewModel.cloudState.first { it.showReplacementConfirmation }
        viewModel.confirmCloudReplacement()
        viewModel.prepareCloudUpload("12345678", "12345678")
        val final = viewModel.cloudState.first { !it.busy && it.message == CloudBackupMessage.SENT_UNVERIFIED }

        assertEquals(CloudBackupAvailability.PRESENT, final.availability)
        assertNull(final.uploadedAt)
        assertNull(final.sentRecordCount)
    }

    @Test
    fun `copia demasiado grande no sube y permite volver a intentarlo`() = runTest {
        var uploads = 0
        val cloud = cloudRepository { request ->
            if (!request.pathAndQuery.contains("/list/")) uploads++
            SyncHttpResponse(200, "[]")
        }
        val service = backupService()
        val files = MemoryFiles()
        val viewModel = BackupViewModel(
            service, files, CsvExportService(CsvExportRepository(db)), files, cloud,
            createCloudBackup = { password -> ByteArray(2 * 1024 * 1024) to service.create(password).second },
            verifyCloudBackup = { _, _, expected -> expected },
        )
        viewModel.cloudState.first { !it.busy && it.availability == CloudBackupAvailability.MISSING }

        viewModel.requestCloudUpload()
        viewModel.cloudState.first { it.showCreatePassword }
        viewModel.prepareCloudUpload("12345678", "12345678")
        val final = viewModel.cloudState.first { !it.busy && it.message == CloudBackupMessage.TOO_LARGE }

        assertEquals(0, uploads)
        assertEquals(CloudBackupAvailability.MISSING, final.availability)
        assertTrue(final.canUpload)
    }

    @Test
    fun `copia remota danada avisa y permite sustituirla`() = runTest {
        val cloud = cloudRepository { request ->
            if (request.pathAndQuery.contains("/list/")) {
                SyncHttpResponse(200, """[{"name":"copia-movil.mipatrimonio.b64","updated_at":"2026-12-18T10:00:00Z"}]""")
            } else {
                SyncHttpResponse(200, "%%%")
            }
        }
        val viewModel = viewModel(cloud)
        viewModel.cloudState.first { !it.busy && it.availability == CloudBackupAvailability.PRESENT }

        viewModel.requestCloudRestore()
        val final = viewModel.cloudState.first { !it.busy && it.message == CloudBackupMessage.DAMAGED }

        assertEquals(CloudBackupAvailability.PRESENT, final.availability)
        assertTrue(final.canUpload)
        assertFalse(final.showRestorePassword)
    }

    @Test
    fun `subida verificada anuncia exito y actualiza estado`() = runTest {
        val ledger = LedgerRepository(db)
        ledger.saveAccount(Account("a", "Cuenta", AccountType.CORRIENTE, "EUR", 0, false, 1))
        ledger.saveTransaction(transaction("p", TransactionType.INGRESO))
        ledger.saveTransaction(transaction("c", TransactionType.GASTO))
        ledger.groupTransactions("p", listOf("c"))
        var uploadedBody: String? = null
        var statusCalls = 0
        val cloud = cloudRepository { request ->
            when {
                request.pathAndQuery.contains("/list/") -> {
                    statusCalls++
                    if (statusCalls < 3) SyncHttpResponse(200, "[]")
                    else SyncHttpResponse(
                        200,
                        """[{"name":"copia-movil.mipatrimonio.b64","updated_at":"2026-12-18T12:00:00Z"}]""",
                    )
                }
                request.method == "POST" -> {
                    uploadedBody = request.body
                    SyncHttpResponse(200, "{}")
                }
                else -> SyncHttpResponse(200, requireNotNull(uploadedBody))
            }
        }
        val viewModel = viewModel(cloud)
        viewModel.cloudState.first { !it.busy && it.availability == CloudBackupAvailability.MISSING }

        viewModel.requestCloudUpload()
        viewModel.cloudState.first { it.showCreatePassword }
        viewModel.prepareCloudUpload("12345678", "12345678")
        val final = viewModel.cloudState.first { !it.busy && it.sentRecordCount != null }

        assertEquals(CloudBackupAvailability.PRESENT, final.availability)
        assertEquals("2026-12-18T12:00:00Z", final.uploadedAt)
        assertNull(final.message)
    }

    @Test
    fun `fallo inicial no abre aviso pero fallo de accion se muestra y se limpia con codigo`() = runTest {
        val cloud = cloudRepository { SyncHttpResponse(403, "detalle sensible") }
        val viewModel = viewModel(cloud)

        val initial = viewModel.cloudState.first { !it.busy && it.availability != CloudBackupAvailability.LOADING }
        assertEquals(CloudBackupAvailability.ERROR, initial.availability)
        assertNull(initial.message)

        viewModel.requestCloudUpload()
        val action = viewModel.cloudState.first { !it.busy && it.message != null }
        assertEquals(CloudBackupMessage.STORAGE_ERROR, action.message)
        assertEquals(403, action.storageErrorCode)

        viewModel.clearCloudMessage()
        assertNull(viewModel.cloudState.value.message)
        assertNull(viewModel.cloudState.value.storageErrorCode)
    }

    @Test
    fun `fallo de creacion o verificacion local no sube`() = runTest {
        var uploads = 0
        val cloud = cloudRepository { request ->
            if (request.pathAndQuery.contains("/list/")) SyncHttpResponse(200, "[]")
            else {
                uploads++
                SyncHttpResponse(200, "{}")
            }
        }
        val service = backupService()
        val files = MemoryFiles()
        val creationFailure = BackupViewModel(
            service, files, CsvExportService(CsvExportRepository(db)), files, cloud,
            createCloudBackup = { throw BackupException.InvalidData("fallo") },
        )
        creationFailure.cloudState.first { !it.busy && it.availability == CloudBackupAvailability.MISSING }
        creationFailure.requestCloudUpload()
        creationFailure.cloudState.first { it.showCreatePassword }
        creationFailure.prepareCloudUpload("12345678", "12345678")
        creationFailure.uiState.first { it.error != null }
        creationFailure.clearMessage()
        assertNull(creationFailure.uiState.value.error)
        assertEquals(0, uploads)

        val verificationFailure = BackupViewModel(
            service, files, CsvExportService(CsvExportRepository(db)), files, cloud,
            verifyCloudBackup = { _, password, _ ->
                password.fill('\u0000')
                throw BackupException.InvalidData("fallo")
            },
        )
        verificationFailure.cloudState.first { !it.busy && it.availability == CloudBackupAvailability.MISSING }
        verificationFailure.requestCloudUpload()
        verificationFailure.cloudState.first { it.showCreatePassword }
        verificationFailure.prepareCloudUpload("12345678", "12345678")
        verificationFailure.uiState.first { it.error != null }
        assertEquals(0, uploads)
    }

    @Test
    fun `restaurar nube muestra vista previa y no toca datos hasta confirmar`() = runTest {
        val original = AccountEntity("a", "Original", "CORRIENTE", "EUR", 100, false, 1, 1)
        db.accountDao().insertAllForRestore(listOf(original))
        val service = backupService()
        val encrypted = service.create("12345678".toCharArray()).first
        db.accountDao().deleteAllForRestore()
        db.accountDao().insertAllForRestore(listOf(original.copy(name = "Actual")))
        val cloud = downloadableRepository(encrypted)
        val viewModel = viewModel(cloud, service)
        viewModel.cloudState.first { !it.busy && it.availability == CloudBackupAvailability.PRESENT }

        viewModel.requestCloudRestore()
        viewModel.cloudState.first { it.showRestorePassword }
        viewModel.inspectCloudRestore("12345678")
        val preview = viewModel.uiState.first { it.showRestoreConfirmation }

        assertEquals(1, preview.restorePreview?.counts?.get("account"))
        assertEquals("Actual", db.accountDao().getAllForBackup().single().name)
        viewModel.confirmRestore()
        viewModel.uiState.first { it.notice == BackupNotice.RESTORED }
        assertEquals("Original", db.accountDao().getAllForBackup().single().name)
    }

    @Test
    fun `contrasena incorrecta en nube deja los datos intactos`() = runTest {
        val original = AccountEntity("a", "Original", "CORRIENTE", "EUR", 100, false, 1, 1)
        db.accountDao().insertAllForRestore(listOf(original))
        val service = backupService()
        val encrypted = service.create("12345678".toCharArray()).first
        db.accountDao().deleteAllForRestore()
        db.accountDao().insertAllForRestore(listOf(original.copy(name = "Actual")))
        val viewModel = viewModel(downloadableRepository(encrypted), service)
        viewModel.cloudState.first { !it.busy && it.availability == CloudBackupAvailability.PRESENT }

        viewModel.requestCloudRestore()
        viewModel.cloudState.first { it.showRestorePassword }
        viewModel.inspectCloudRestore("incorrecta")
        viewModel.uiState.first { it.error != null }

        assertEquals("Actual", db.accountDao().getAllForBackup().single().name)
        assertFalse(viewModel.uiState.value.showRestoreConfirmation)
    }

    @Test
    fun `sin acceso a la clave no llega a listar ni a descargar o subir`() = runTest {
        var storageCalls = 0
        val cloud = CloudBackupRepository(sessionProvider = {
            RemoteStorageSession("user-1", execute = {
                storageCalls++
                SyncHttpResponse(200, "[]")
            }, backupKey = { throw CloudAccessException() })
        })
        val vm = viewModel(cloud)
        val locked = vm.cloudState.first { !it.busy && it.availability == CloudBackupAvailability.LOCKED }
        assertFalse(locked.canUpload)
        assertFalse(locked.canRestore)
        assertTrue(locked.canRetry)
        assertTrue(runCatching { cloud.download() }.exceptionOrNull() is CloudAccessException)
        assertTrue(runCatching { cloud.upload(byteArrayOf(1)) }.exceptionOrNull() is CloudAccessException)
        assertEquals(0, storageCalls)
    }

    @Test
    fun `dos moviles autorizados comparten copia sin pedir contraseña y siguen leyendo copias antiguas`() = runTest {
        val original = AccountEntity("a", "Nombre privado", "CORRIENTE", "EUR", 100, false, 1, 1)
        db.accountDao().insertAllForRestore(listOf(original))
        val service = backupService()
        val old = service.create("12345678".toCharArray()).first
        var stored: String? = null
        var checked = false
        var key = ByteArray(32) { it.toByte() }
        fun mobile() = CloudBackupRepository(sessionProvider = {
            RemoteStorageSession("user-1", execute = { request ->
                check(checked)
                checked = false
                when {
                    request.pathAndQuery.contains("/list/") -> SyncHttpResponse(
                        200, if (stored == null) "[]" else """[{"name":"copia-movil.mipatrimonio.b64"}]""",
                    )
                    request.method == "POST" -> {
                        stored = request.body
                        SyncHttpResponse(200, "{}")
                    }
                    else -> SyncHttpResponse(200, requireNotNull(stored))
                }
            }, backupKey = {
                checked = true
                key.copyOf()
            })
        })
        val sender = viewModel(mobile())
        sender.cloudState.first { it.canUpload }
        sender.requestCloudUpload()
        val sent = sender.cloudState.first { !it.busy && (it.sentRecordCount != null || it.message != null || it.showCreatePassword) }
        assertFalse(sent.showCreatePassword)
        assertNull(sent.message)
        val cloud = Base64.getDecoder().decode(requireNotNull(stored))
        assertTrue(CloudBackupContainer.matches(cloud))
        assertFalse(cloud.decodeToString().contains(original.name))
        db.accountDao().deleteAllForRestore()
        val receiver = viewModel(mobile())
        receiver.cloudState.first { it.canRestore }
        receiver.requestCloudRestore()
        receiver.uiState.first { it.showRestoreConfirmation }
        assertFalse(receiver.cloudState.value.showRestorePassword)
        assertTrue(db.accountDao().getAllForBackup().isEmpty())
        receiver.confirmRestore()
        receiver.uiState.first { it.notice == BackupNotice.RESTORED }
        assertEquals(original.name, db.accountDao().getAllForBackup().single().name)

        key = ByteArray(32)
        receiver.requestCloudRestore()
        receiver.cloudState.first { it.message == CloudBackupMessage.DAMAGED }
        assertFalse(receiver.uiState.value.showRestoreConfirmation)
        stored = Base64.getEncoder().encodeToString(old)
        receiver.requestCloudRestore()
        receiver.cloudState.first { it.showRestorePassword }
        receiver.inspectCloudRestore("12345678")
        receiver.uiState.first { it.showRestoreConfirmation }
    }

    @Test
    fun `sin red la copia local sigue funcionando`() = runTest {
        val cloud = cloudRepository { throw SyncConnectionException("sin red") }
        val files = MemoryFiles()
        val viewModel = viewModel(cloud, files = files)
        viewModel.cloudState.first { it.availability == CloudBackupAvailability.OFFLINE }
        val uri = Uri.parse("content://test/local")

        viewModel.openCreatePassword()
        viewModel.prepareCreate("12345678", "12345678")
        viewModel.uiState.first { it.pendingCreate }
        viewModel.createPickerOpened()
        viewModel.writeAndVerify(uri, "12345678")

        assertEquals(BackupNotice.CREATED, viewModel.uiState.first { it.notice != null }.notice)
    }

    private fun backupService() = BackupService(BackupRepository(db, settingsRule.repository, "test", { 1 }))

    private fun transaction(id: String, type: TransactionType) = Transaction(
        id, type, 100, "EUR", LocalDate.of(2026, 12, 18), "a", null, id, "", "",
        TransactionSource.MANUAL, 1, 1,
    )

    private fun viewModel(
        cloud: CloudBackupRepository,
        service: BackupService = backupService(),
        files: MemoryFiles = MemoryFiles(),
    ) = BackupViewModel(service, files, CsvExportService(CsvExportRepository(db)), files, cloud)

    private fun downloadableRepository(bytes: ByteArray) = cloudRepository { request ->
        if (request.pathAndQuery.contains("/list/")) {
            SyncHttpResponse(200, """[{"name":"copia-movil.mipatrimonio.b64"}]""")
        } else {
            SyncHttpResponse(200, Base64.getEncoder().encodeToString(bytes))
        }
    }

    private fun cloudRepository(remote: suspend (SyncHttpRequest) -> SyncHttpResponse) =
        CloudBackupRepository(sessionProvider = { RemoteStorageSession("user-1", remote) })

    private class MemoryFiles : BackupFileAccess, CsvExportFileAccess {
        private val values = mutableMapOf<Uri, ByteArray>()
        fun contains(uri: Uri) = uri in values
        override suspend fun write(uri: Uri, bytes: ByteArray) { values[uri] = bytes.copyOf() }
        override suspend fun read(uri: Uri): ByteArray = requireNotNull(values[uri]).copyOf()
    }
}
