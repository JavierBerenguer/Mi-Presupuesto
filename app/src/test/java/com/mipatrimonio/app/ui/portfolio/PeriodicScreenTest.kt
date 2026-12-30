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
import com.mipatrimonio.app.data.sync.PeriodicLine
import com.mipatrimonio.app.data.sync.PeriodicPlan
import com.mipatrimonio.app.data.sync.PeriodicRequest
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

    private fun plan(request: PeriodicRequest, status: PeriodicStatus) = PeriodicPlan(
        request, product.nombre, false, 123456L, 1,
        listOf(
            if (status == PeriodicStatus.NO_PRICE) PeriodicLine(date, null, null, null, status)
            else PeriodicLine(date, "10.000000".toBigDecimal(), date, "123.456".toBigDecimal(), status),
        ),
    )

    private fun open(status: PeriodicStatus) {
        val vm = PeriodicViewModel(null, date, flowOf(listOf(product)), flowOf(emptyList()),
            review = { plan(it, status) }, create = {
                plan(it, PeriodicStatus.DUPLICATE).also { updated -> updated.newMovements("profile", "") }
            })
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.3f)) {
                MiPatrimonioTheme { PeriodicScreen(null, {}, vm) }
            }
        }
        compose.onNodeWithText("Fondo").assertExists()
        compose.onNodeWithText("Importe mensual").performScrollTo().performTextInput("1234.56")
        compose.onNodeWithText("Sin cuenta").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Revisar compras").performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithText("1 234.56 € al mes, el día 1").assertIsDisplayed()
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
