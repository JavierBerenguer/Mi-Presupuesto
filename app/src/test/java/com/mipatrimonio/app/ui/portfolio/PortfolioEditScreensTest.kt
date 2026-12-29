package com.mipatrimonio.app.ui.portfolio

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.R
import com.mipatrimonio.app.data.db.SyncProductoEntity
import com.mipatrimonio.app.data.repository.Settings
import com.mipatrimonio.app.data.sync.PortfolioProduct
import com.mipatrimonio.app.data.sync.PortfolioSource
import com.mipatrimonio.app.data.sync.PortfolioSummary
import com.mipatrimonio.app.data.sync.PortfolioTotal
import com.mipatrimonio.app.testutil.SettingsStoreRule
import com.mipatrimonio.app.ui.components.WealthAmounts
import com.mipatrimonio.app.ui.components.WealthState
import com.mipatrimonio.app.ui.settings.SettingsScreen
import com.mipatrimonio.app.ui.settings.SettingsViewModel
import com.mipatrimonio.app.ui.theme.MiPatrimonioTheme
import com.mipatrimonio.app.ui.wealth.EmergencyFundContent
import com.mipatrimonio.app.ui.wealth.MilestonesContent
import java.math.BigDecimal.ONE
import java.math.BigDecimal.ZERO
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-mdpi")
class PortfolioEditScreensTest {
    @get:Rule(order = 0) val settingsRule = SettingsStoreRule()
    @get:Rule(order = 1) val compose = createComposeRule()

    private val local = Settings("EUR", true)
    private val connected = local.copy(syncProfileId = "profile", syncEmail = "test@example.org")
    private var settings by mutableStateOf(local)
    private val product = PortfolioProduct("p", "Fondo", "fondo", 100, 100, 0, ZERO, null, ONE, 100, ONE)
    private val summary = PortfolioSummary(
        "2026-12-29", "EUR", PortfolioTotal(100, 100, 0, ZERO, null, 0),
        emptyList(), listOf(product), emptyList(), source = PortfolioSource.OWN,
    )

    private fun expectActions(visible: Boolean, vararg labels: Int) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        for (label in labels) {
            val node = compose.onNodeWithText(context.getString(label))
            if (visible) node.assertExists() else node.assertDoesNotExist()
        }
    }

    private fun checkModes(vararg labels: Int) {
        expectActions(true, *labels)
        compose.runOnIdle { settings = connected }
        expectActions(true, *labels)
        compose.runOnIdle { settings = connected.copy(liteMode = true) }
        expectActions(false, *labels)
    }

    @Test fun `ajustes solo muestra el interruptor con sesión y permite activar y desactivar lite`() = runTest {
        val repository = settingsRule.repository
        val model = SettingsViewModel(repository)
        compose.setContent { MiPatrimonioTheme { SettingsScreen(onNavigate = {}, viewModel = model) } }
        expectActions(true, R.string.aj_dark_mode)
        expectActions(false, R.string.aj_lite_mode)
        repository.setSyncEmail(connected.syncEmail)
        expectActions(true, R.string.aj_lite_mode, R.string.aj_lite_mode_note)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val toggle = compose.onNodeWithText(context.getString(R.string.aj_lite_mode))
        toggle.assertIsOff().performClick()
        toggle.assertIsOn().performClick()
        toggle.assertIsOff()
        repository.setSyncEmail(null)
        expectActions(false, R.string.aj_lite_mode)
    }

    @Test fun `añadir el primer producto sin esperar un resumen del ordenador`() {
        compose.setContent {
            MiPatrimonioTheme {
                PortfolioContent(
                    state = PortfolioUiState(
                        loading = false, status = PortfolioStatus.NO_SUMMARY,
                        localOnly = settings.localOnly, canEditPortfolio = settings.canEditPortfolio,
                    ),
                    onConnect = {}, onOpenProduct = {}, onRefresh = {}, onSelectPeriod = {}, onBuy = {},
                    onSelectPortfolio = {}, onGroupSmall = {}, onImportTradeRepublic = {},
                    onImportNeverless = {}, onExport = {},
                )
            }
        }
        checkModes(R.string.product_form_add)
        expectActions(true, R.string.cartera_no_summary)
    }

    @Test fun `editar producto y valor manual salvo en lite o cuenta presentada como producto`() {
        var id by mutableStateOf(product.id)
        compose.setContent {
            MiPatrimonioTheme {
                val row = SyncProductoEntity(
                    id, requireNotNull(settings.investmentProfile), product.name, null, product.type, "EUR",
                    null, null, "2026-12-29", fuente = "manual",
                )
                ProductDetailContent(id, PortfolioUiState(
                    loading = false, status = PortfolioStatus.READY, products = listOf(row).filter { it.id == product.id },
                    summary = summary.copy(products = listOf(product.copy(id = id))),
                    localOnly = settings.localOnly, canEditPortfolio = settings.canEditPortfolio,
                ))
            }
        }
        checkModes(R.string.common_edit, R.string.common_delete, R.string.valuation_add)
        compose.runOnIdle {
            settings = connected
            id = "cuenta_app:1"
        }
        expectActions(false, R.string.common_edit, R.string.common_delete, R.string.valuation_add)
    }

    @Test fun `editar objetivos aunque aún no haya hitos ni fondo`() {
        compose.setContent {
            MiPatrimonioTheme {
                val amounts = WealthAmounts(WealthState(
                    summary, hidden = false, refreshing = false, failed = false,
                    localOnly = settings.localOnly, canEditPortfolio = settings.canEditPortfolio,
                ), "")
                Column {
                    EmergencyFundContent(summary, amounts, null, "EUR")
                    MilestonesContent(summary, amounts)
                }
            }
        }
        checkModes(R.string.goal_fund_set, R.string.goal_milestones_edit)
    }
}
