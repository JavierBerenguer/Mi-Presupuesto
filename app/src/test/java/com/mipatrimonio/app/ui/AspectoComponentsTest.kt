package com.mipatrimonio.app.ui

import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.mipatrimonio.app.ui.components.SegmentedControl
import com.mipatrimonio.app.ui.theme.EsquemaClaro
import com.mipatrimonio.app.ui.theme.EsquemaOscuro
import com.mipatrimonio.app.ui.theme.MiPatrimonioTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AspectoComponentsTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun selectorHasTabRoleAndChangesSelection() {
        val selected = mutableIntStateOf(0)
        compose.setContent {
            MiPatrimonioTheme {
                SegmentedControl(listOf("Mes", "Año"), selected.intValue, { selected.intValue = it })
            }
        }
        val month = compose.onNodeWithText("Mes")
        val year = compose.onNodeWithText("Año")
        month.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).assertIsSelected()
        year.assertIsNotSelected().performClick().assertIsSelected()
        month.assertIsNotSelected()
    }

    @Test
    fun darkAndLightColorSchemeTextContrast() {
        for (scheme in listOf(EsquemaOscuro, EsquemaClaro)) {
            for (background in listOf(scheme.background, scheme.surface, scheme.surfaceVariant)) {
                for (foreground in listOf(scheme.onSurface, scheme.onSurfaceVariant, scheme.primary, scheme.error, scheme.tertiary)) {
                    assertContrast(foreground, background, 4.5)
                }
            }
            assertContrast(scheme.onPrimary, scheme.primary, 4.5)
            assertContrast(scheme.onPrimaryContainer, scheme.primaryContainer, 4.5)
            assertContrast(scheme.onError, scheme.error, 4.5)
            for (background in listOf(scheme.background, scheme.surface)) {
                assertContrast(scheme.error, scheme.error.copy(alpha = 0.15f).compositeOver(background), 4.5)
            }
        }
    }

    private fun assertContrast(foreground: Color, background: Color, minimum: Double) {
        val high = maxOf(foreground.luminance(), background.luminance())
        val low = minOf(foreground.luminance(), background.luminance())
        val ratio = (high + 0.05) / (low + 0.05)
        assertTrue("Contraste de $foreground sobre $background: $ratio", ratio >= minimum)
    }
}
