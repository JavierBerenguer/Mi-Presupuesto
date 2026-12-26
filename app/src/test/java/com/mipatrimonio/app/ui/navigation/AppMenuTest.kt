package com.mipatrimonio.app.ui.navigation

import androidx.compose.material3.DrawerValue
import androidx.compose.material3.rememberDrawerState
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.mipatrimonio.app.ui.theme.MiPatrimonioTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "es-rES-w390dp-h844dp-mdpi")
class AppMenuTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun seleccionaDestinoUnaVezYLoNotificaConElPanelCerrado() {
        val visited = mutableListOf<String>()
        compose.setContent {
            MiPatrimonioTheme {
                val drawer = rememberDrawerState(DrawerValue.Open)
                AppMenu(drawer, Destino.Inicio.ruta, syncStatus = null, onNavigate = { route ->
                    assertTrue(drawer.isClosed)
                    visited += route
                }) {}
            }
        }

        compose.onNodeWithText("Inicio").assertIsSelected()
        compose.onNodeWithText("Apuntes").assertIsNotSelected().performClick()
        compose.runOnIdle { assertEquals(listOf("movimientos"), visited) }
    }
}
