package com.mipatrimonio.app.ui.wealth

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import com.mipatrimonio.app.data.sync.PortfolioDetail
import com.mipatrimonio.app.data.sync.PortfolioSummary
import com.mipatrimonio.app.data.sync.PortfolioTotal
import com.mipatrimonio.app.data.sync.WealthTarget
import com.mipatrimonio.app.ui.components.WealthAmounts
import com.mipatrimonio.app.ui.components.WealthState
import com.mipatrimonio.app.ui.theme.MiPatrimonioTheme
import java.math.BigDecimal.ZERO
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h720dp-mdpi")
class WealthTargetCardTest {
    @get:Rule val compose = createComposeRule()

    @Test fun objetivoConNombreEImporte() {
        showTarget(editable = true)
        compose.onNodeWithText("Cambiar mi objetivo").assertIsDisplayed()
    }

    @Test fun enLiteSeVeElObjetivoSinPoderCambiarlo() {
        showTarget(editable = false)
        compose.onNodeWithText("Cambiar mi objetivo").assertDoesNotExist()
    }

    private fun showTarget(editable: Boolean) {
        val summary = PortfolioSummary(
            "2026-12-29", "EUR", PortfolioTotal(61728, 61728, 0, ZERO, null, 0),
            emptyList(), emptyList(), emptyList(),
            detail = PortfolioDetail(
                date = null, names = emptyMap(), netWorthMinor = 61728, months = null, fund = null,
                milestones = null, projection = null, contributions = null, annualReturns = null,
                indexComparison = null, dividends = null, fees = null, allocation = null,
            ),
        )
        val state = WealthState(summary, hidden = false, refreshing = false, failed = false, canEditPortfolio = editable)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 1.3f)) {
                MiPatrimonioTheme {
                    Column {
                        MilestonesContent(summary, WealthAmounts(state, ""), target = WealthTarget(true, 123456L, "Entrada"))
                    }
                }
            }
        }
        compose.onNodeWithText("Entrada").assertIsDisplayed()
        compose.onNodeWithText("50 % de 1\u00A0234.56 €").assertIsDisplayed()
        compose.onNodeWithText("Faltan 617.28 €").assertIsDisplayed()
        compose.onNode(SemanticsMatcher.expectValue(
            SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo(0.5f, 0f..1f),
        )).assertIsDisplayed()
    }
}
