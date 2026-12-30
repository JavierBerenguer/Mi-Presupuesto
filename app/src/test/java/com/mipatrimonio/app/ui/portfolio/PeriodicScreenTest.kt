package com.mipatrimonio.app.ui.portfolio

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mipatrimonio.app.data.db.SyncProductoEntity
import androidx.lifecycle.SavedStateHandle
import com.mipatrimonio.app.data.db.SyncCierreEntity
import com.mipatrimonio.app.data.sync.PortfolioMarket
import com.mipatrimonio.app.data.sync.periodicPlan
import com.mipatrimonio.app.data.sync.PeriodicStatus
import com.mipatrimonio.app.ui.theme.MiPatrimonioTheme
import java.time.LocalDate
import kotlinx.coroutines.flow.flowOf
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h720dp-mdpi")
class PeriodicScreenTest {
    @get:Rule val compose = createComposeRule()
    private val date = LocalDate.of(2026, 12, 1)
    private val product = SyncProductoEntity("p", "profile", "Fondo", null,
        "fondo", "EUR", null, null, "", fuente = "yahoo")

    private fun open(status: PeriodicStatus) {
        val close = if (status == PeriodicStatus.NO_PRICE) date.minusDays(8) else date
        val market = PortfolioMarket(listOf(product), emptyList(), listOf(SyncCierreEntity("p", close.toString(), "10")))
        val handle = SavedStateHandle()
        val vm = PeriodicViewModel(null, date, flowOf(listOf(product)), flowOf(emptyList()), handle,
            review = { periodicPlan(it, product, emptyList(), market, date) }, create = {
                val arrived = periodicPlan(it, product, emptyList(), market, date).newMovements("profile", "")
                periodicPlan(it, product, arrived, market, date)
            })
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.3f)) {
                MiPatrimonioTheme { PeriodicScreen(null, {}, handle, vm) }
            }
        }
        compose.onNodeWithText("Fondo").assertExists()
        compose.onNodeWithText("Importe mensual").performScrollTo().performTextInput("1234.56")
        compose.onNodeWithText("Sin cuenta").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Revisar compras").performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithText("1\u00A0234.56 € al mes, el día 1").assertIsDisplayed()
    }

    @Test fun revisaEn320DpConLetraGrandeYAvisaSiLlegaLaCompraAlGuardar() {
        open(PeriodicStatus.NEW)
        compose.onNodeWithText("Añadir 1 compra").assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithText("No hay ninguna aportación nueva", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Ya la tienes").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Añadir 1 compra").assertDoesNotExist()
    }

    @Test fun sinPrecioNoSePuedeGuardarYCambiarDatosConservaElImporte() {
        open(PeriodicStatus.NO_PRICE)
        compose.onNodeWithText("Nada que añadir").assertIsDisplayed()
        compose.onNodeWithText("Sin precio ese día").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Añadir 1 compra").assertDoesNotExist()
        compose.onNodeWithText("Cambiar datos").performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithText("1234.56").performScrollTo().assertIsDisplayed()
    }
}
