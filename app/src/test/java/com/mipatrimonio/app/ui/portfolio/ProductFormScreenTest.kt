package com.mipatrimonio.app.ui.portfolio

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mipatrimonio.app.data.sync.LocalProduct
import com.mipatrimonio.app.ui.theme.MiPatrimonioTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h720dp-mdpi")
class ProductFormScreenTest {
    @get:Rule val compose = createComposeRule()

    private fun open(product: LocalProduct) {
        val current = mutableStateOf(product)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.3f)) {
                MiPatrimonioTheme {
                    ProductFormContent(ProductFormState(product = current.value), onUpdate = { current.value = it })
                }
            }
        }
        compose.onNodeWithText("Gestora").assertDoesNotExist()
        compose.onNodeWithText("Más datos").performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithText("Gestora").performScrollTo().assertIsDisplayed()
    }

    @Test fun productoManualPermiteElegirColorSinMostrarRespaldo() {
        open(LocalProduct("Piso", "inmueble"))
        compose.onNodeWithText("Línea de respaldo").assertDoesNotExist()
        compose.onNodeWithText("Divisa de respaldo").assertDoesNotExist()
        fun color() = compose.onNodeWithContentDescription("Color 12")
        color().performScrollTo().assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick()
        color().assertIsSelected()
        compose.onNodeWithText("Más datos").performScrollTo().performClick()
        color().assertDoesNotExist()
        compose.onNodeWithText("Más datos").performScrollTo().performClick()
        color().performScrollTo().assertIsSelected()
    }

    @Test fun productoConCotizacionMuestraRespaldo() {
        open(LocalProduct("Fondo", "fondo", fuente = "yahoo", codigo = "F"))
        compose.onNodeWithText("Línea de respaldo").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Divisa de respaldo").performScrollTo().assertIsDisplayed()
    }
}
