package com.mipatrimonio.app.ui.backup

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.data.backup.BackupFileStore
import com.mipatrimonio.app.data.backup.BackupRepository
import com.mipatrimonio.app.data.backup.BackupService
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.export.CsvExportFileStore
import com.mipatrimonio.app.data.export.CsvExportRepository
import com.mipatrimonio.app.data.export.CsvExportService
import com.mipatrimonio.app.data.repository.Settings
import com.mipatrimonio.app.testutil.SettingsStoreRule
import com.mipatrimonio.app.ui.common.PortfolioEditable
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-mdpi")
class BackupExportScreenTest {
    @get:Rule(order = 0) val settings = SettingsStoreRule()
    @get:Rule(order = 1) val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun excelApareceSinCuentaYConCuentaSalvoEnLite() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val viewModel = BackupViewModel(
                BackupService(BackupRepository(db, settings.repository, "test")),
                BackupFileStore(context.contentResolver),
                CsvExportService(CsvExportRepository(db)),
                CsvExportFileStore(context.contentResolver),
            )
            val local = Settings(baseCurrency = "EUR", darkMode = true)
            val cloud = local.copy(syncProfileId = "cloud", syncEmail = "test@example.invalid")
            val config = mutableStateOf(cloud.copy(liteMode = true))
            compose.setContent {
                CompositionLocalProvider(PortfolioEditable provides config.value.canEditPortfolio) {
                    BackupScreen(viewModel)
                }
            }
            compose.onNodeWithText("Exportar a Excel").assertDoesNotExist()
            compose.onAllNodesWithText("Exportar a CSV")[0].assertExists()
            for (mode in listOf(local, cloud)) {
                compose.runOnIdle { config.value = mode }
                compose.onNodeWithText("Exportar a Excel").performScrollTo().performClick()
                compose.onNodeWithText("Exportación sin cifrar").assertExists()
                compose.onNodeWithText("Cancelar").performClick()
                compose.onNodeWithText("Exportación sin cifrar").assertDoesNotExist()
            }
        } finally {
            db.close()
        }
    }
}
