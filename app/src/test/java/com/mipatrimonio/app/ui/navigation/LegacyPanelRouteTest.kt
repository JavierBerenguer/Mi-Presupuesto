package com.mipatrimonio.app.ui.navigation

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LegacyPanelRouteTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var nav: NavHostController

    @Test
    fun `una pila antigua con el panel sobre Cartera acaba en Cartera`() {
        start()
        go { navigate(Destino.Cartera.ruta) }
        go { navigate(LEGACY_PANEL_ROUTE) }
        go { leaveLegacyPanel() }
        assertRoute(Destino.Cartera)
        go { navigateMain(Destino.Inicio) }
        go { navigateMain(Destino.Cartera) }
        assertRoute(Destino.Cartera)
        go { popBackStack() }
        assertRoute(Destino.Inicio)
    }

    @Test
    fun `el panel guardado al cambiar de pantalla tampoco vuelve`() {
        start()
        go { navigateMain(Destino.Cartera) }
        go { navigate(LEGACY_PANEL_ROUTE) }
        go { navigateMain(Destino.Operaciones) }
        go { navigateMain(Destino.Cartera) }
        compose.runOnIdle { assertEquals(LEGACY_PANEL_ROUTE, nav.currentDestination?.route) }
        go { leaveLegacyPanel() }
        assertRoute(Destino.Cartera)
        go { navigateMain(Destino.Operaciones) }
        go { navigateMain(Destino.Cartera) }
        assertRoute(Destino.Cartera)
    }

    private fun start() = compose.setContent {
        nav = rememberNavController()
        NavHost(nav, Destino.rutaInicial) {
            listOf(Destino.Inicio, Destino.Cartera, Destino.Operaciones).forEach { composable(it.ruta) {} }
            composable(LEGACY_PANEL_ROUTE) {}
        }
    }

    private fun go(step: NavHostController.() -> Unit) {
        compose.runOnIdle { nav.step() }
        compose.waitForIdle()
    }

    private fun assertRoute(expected: Destino) =
        compose.runOnIdle { assertEquals(expected.ruta, nav.currentDestination?.route) }
}
