package com.mipatrimonio.app.ui.importer

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.mipatrimonio.app.R
import com.mipatrimonio.app.data.db.SyncProductoEntity
import com.mipatrimonio.app.data.importer.CsvTable
import com.mipatrimonio.app.data.importer.NeverlessIssue
import com.mipatrimonio.app.data.importer.NeverlessPlan
import com.mipatrimonio.app.data.importer.NeverlessPreview
import com.mipatrimonio.app.data.importer.NeverlessWarning
import com.mipatrimonio.app.data.repository.Settings
import com.mipatrimonio.app.data.sync.PortfolioProduct
import com.mipatrimonio.app.data.sync.PortfolioSource
import com.mipatrimonio.app.data.sync.PortfolioSummary
import com.mipatrimonio.app.data.sync.PortfolioTotal
import com.mipatrimonio.app.ui.common.LocalOnly
import com.mipatrimonio.app.ui.common.PortfolioEditable
import com.mipatrimonio.app.ui.portfolio.PortfolioContent
import com.mipatrimonio.app.ui.portfolio.PortfolioStatus
import com.mipatrimonio.app.ui.portfolio.PortfolioUiState
import com.mipatrimonio.app.ui.theme.MiPatrimonioTheme
import java.math.BigDecimal.ONE
import java.math.BigDecimal.ZERO
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h2200dp-mdpi")
class NeverlessImportScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val local = Settings("EUR", true)
    private val connected = local.copy(syncProfileId = "p", syncEmail = "test@example.org")
    private val modes = listOf(local, connected, connected.copy(liteMode = true))
    private var mode by mutableStateOf(local)
    private val date = LocalDate.of(2026, 1, 21)
    private val plan = NeverlessPlan(
        emptyList(), 0, 0, mapOf(date to 5400L), 0, 0, setOf("BTC"),
        listOf(2, 3).map { NeverlessWarning(NeverlessIssue.MISSING_RATE, it, date) },
        emptyMap(), failedRateDates = setOf(date),
    )

    private fun show(content: @Composable () -> Unit) {
        compose.setContent {
            CompositionLocalProvider(LocalOnly provides mode.localOnly, PortfolioEditable provides mode.canEditPortfolio) {
                MiPatrimonioTheme { content() }
            }
        }
    }

    private fun text(id: Int) = compose.onNodeWithText(compose.activity.getString(id))

    @Test fun menuDeImportacionAbreNeverlessEnLosTresModos() {
        var opened = 0
        show { ImportMenuScreen({}, { opened++ }, {}, {}) }
        for (settings in modes) {
            compose.runOnIdle { mode = settings }
            text(R.string.import_menu_neverless).performClick()
        }
        assertEquals(3, opened)
    }

    @Test fun menuDeCarteraAbreNeverlessEnLosTresModos() {
        var opened = 0
        val product = PortfolioProduct("p", "Fondo", "fondo", 100, 100, 0, ZERO, null, ONE, 100, ONE)
        val summary = PortfolioSummary(
            "2026-01-21", "EUR", PortfolioTotal(100, 100, 0, ZERO, null, 0),
            emptyList(), listOf(product), emptyList(), source = PortfolioSource.OWN,
        )
        show {
            val row = SyncProductoEntity(
                product.id, requireNotNull(mode.investmentProfile), product.name, null, product.type,
                "EUR", null, null, summary.generated, fuente = "yahoo",
            )
            PortfolioContent(
                state = PortfolioUiState(
                    loading = false, status = PortfolioStatus.READY, products = listOf(row),
                    summary = summary, localOnly = mode.localOnly, canEditPortfolio = mode.canEditPortfolio,
                ),
                onConnect = {}, onOpenProduct = {}, onRefresh = {}, onSelectPeriod = {}, onBuy = {},
                onSelectPortfolio = {}, onGroupSmall = {}, onImportTradeRepublic = {},
                onImportNeverless = { opened++ }, onExport = {},
            )
        }
        for (settings in modes) {
            compose.runOnIdle { mode = settings }
            compose.onNodeWithContentDescription(compose.activity.getString(R.string.cartera_import)).performClick()
            text(R.string.neverless_title).performClick()
        }
        assertEquals(3, opened)
    }

    @Test fun instruccionesYErroresSegunLaCuenta() {
        var error by mutableStateOf(R.string.neverless_no_account)
        show { NeverlessImportContent(NeverlessImportUiState(error = error)) }
        text(R.string.neverless_intro_local).assertExists()
        text(R.string.neverless_no_account_local).assertExists()
        compose.runOnIdle { error = R.string.neverless_error_cloud_data }
        text(R.string.neverless_error_import).assertExists()
        compose.runOnIdle { mode = connected }
        text(R.string.neverless_error_cloud_data).assertExists()
        text(R.string.neverless_intro).assertExists()
    }

    @Test fun avisosProductosYConfirmacionSegunElModo() {
        val preview = NeverlessPreview(plan, "Neverless", CsvTable(emptyList(), emptyList()), "p", "a")
        var state by mutableStateOf(NeverlessImportUiState(preview = preview))
        show { NeverlessImportContent(state) }
        for (settings in modes) {
            compose.runOnIdle {
                mode = settings
                state = NeverlessImportUiState(preview = preview)
            }
            text(if (settings.liteMode) R.string.neverless_missing else R.string.neverless_missing_editable).assertExists()
            text(R.string.neverless_rate_failed).assertExists()
            compose.onNodeWithText(compose.activity.getString(R.string.neverless_warnings, 1)).assertExists()
            val sync = text(R.string.neverless_confirm_sync)
            if (settings.localOnly) sync.assertDoesNotExist() else sync.assertExists()
            compose.runOnIdle { state = NeverlessImportUiState(result = plan) }
            text(R.string.neverless_rate_failed).assertExists()
            val result = text(R.string.neverless_sync)
            if (settings.localOnly) result.assertDoesNotExist() else result.assertExists()
        }
        compose.runOnIdle { state = NeverlessImportUiState(result = plan.copy(failedRateDates = emptySet())) }
        text(R.string.neverless_rate_failed).assertDoesNotExist()
        compose.onNodeWithText(compose.activity.getString(R.string.neverless_warnings, 2)).assertExists()
    }
}
