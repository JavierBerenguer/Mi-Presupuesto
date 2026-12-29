package com.mipatrimonio.app.data.sync

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mipatrimonio.app.data.db.SyncMovimientoEntity
import com.mipatrimonio.app.data.db.SyncProductoEntity
import com.mipatrimonio.app.ui.portfolio.MovementFields
import com.mipatrimonio.app.ui.portfolio.PortfolioAction
import com.mipatrimonio.app.ui.portfolio.PortfolioOperationViewModel
import com.mipatrimonio.app.ui.theme.MiPatrimonioTheme
import org.junit.Rule
import org.junit.Test

internal class PortfolioTransferLayoutTest : PortfolioSyncTest() {
    @get:Rule val compose = createComposeRule()

    @Test fun traspasoEn320DpConLetraGrande() {
        val product = SyncProductoEntity("a", LOCAL_PROFILE, "Fondo de origen", null,
            "fondo", "EUR", null, null, "", "yahoo")
        val market = PortfolioMarket(listOf(product, product.copy(id = "b", nombre = "Destino")),
            emptyList(), emptyList())
        val purchase = SyncMovimientoEntity("buy", LOCAL_PROFILE, "a", day.minusDays(1).toEpochDay(),
            "compra", "1.12345678", 10000, null, null, "movil", null, null, "")
        val vm = PortfolioOperationViewModel(sync.portfolioEditor)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.3f)) {
                MiPatrimonioTheme {
                    Column(Modifier.width(320.dp).verticalScroll(rememberScrollState()).padding(16.dp)) {
                        MovementFields(PortfolioAction.TRANSFER, "a", null, market, listOf(purchase), vm) {}
                    }
                }
            }
        }
        compose.onNodeWithText("Todas").performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithText("1.12345678").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Unidades que entran").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Guardar traspaso").performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
    }
}
