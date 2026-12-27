package com.mipatrimonio.app.ui.navigation

import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.DrawerState
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeRight
import com.mipatrimonio.app.R
import com.mipatrimonio.app.ui.components.BottomNavBar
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
                AppMenu(drawer, Destino.Presupuesto.ruta, syncStatus = null, onNavigate = { route ->
                    assertTrue(drawer.isClosed)
                    visited += route
                }) {}
            }
        }

        compose.onNodeWithText("Inicio").assertDoesNotExist()
        compose.onNodeWithText("Presupuestos").assertIsSelected()
        compose.onNodeWithText("Apuntes").assertIsNotSelected().performClick()
        compose.runOnIdle { assertEquals(listOf("movimientos"), visited) }
    }

    @Test
    fun categoriasApareceSeleccionadaEnElMenu() {
        compose.setContent {
            MiPatrimonioTheme {
                AppMenu(rememberDrawerState(DrawerValue.Open), Destino.Categorias.ruta, null, onNavigate = {}) {}
            }
        }
        compose.onNodeWithText("Categorías").assertIsSelected()
    }

    @Test
    fun categoriasApareceSeleccionadaEnLaBarraDelDiaADia() {
        compose.setContent {
            MiPatrimonioTheme { BottomNavBar(Destino.Categorias, Area.DiaADia, {}, {}) }
        }
        compose.onNodeWithText("Categorías").assertIsSelected()
        compose.onNodeWithText("Inversiones").assertDoesNotExist()
    }

    @Test
    fun inicioConservaLosBotonesDelAreaDeLaQueVienes() {
        var destino by mutableStateOf<Destino?>(Destino.Inicio)
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            MiPatrimonioTheme {
                val area = rememberAreaDeBarra(destino)
                destino?.let { BottomNavBar(it, area, { pulsado -> destino = pulsado }, {}) }
            }
        }
        fun assertBar(selected: String, vararg others: String) {
            compose.onNodeWithText(selected).assertIsSelected()
            others.forEach { compose.onNodeWithText(it).assertIsNotSelected() }
            compose.onAllNodes(isSelectable()).assertCountEquals(5)
        }

        assertBar("Inicio", "Apuntes", "Categorías", "Presupuesto")

        compose.runOnIdle { destino = Destino.Fondo }
        assertBar("Fondo", "Inicio", "El mes", "Hitos")
        compose.onNodeWithText("Inicio").performClick()
        assertBar("Inicio", "El mes", "Fondo", "Hitos")

        // Cuentas y las demás pantallas secundarias no tienen barra.
        compose.runOnIdle { destino = null }
        compose.runOnIdle { destino = Destino.Inicio }
        assertBar("Inicio", "El mes", "Fondo", "Hitos")

        restoration.emulateSavedInstanceStateRestore()
        assertBar("Inicio", "El mes", "Fondo", "Hitos")

        compose.runOnIdle { destino = Destino.Cartera }
        compose.onNodeWithText("Inicio").performClick()
        assertBar("Inicio", "Cartera", "Operaciones", "Rendimiento")
    }

    @Test
    fun elEstadoDeSincronizacionNoDesplazaLasEntradasAlLlegar() {
        var status by mutableStateOf<MenuSyncStatus?>(null)
        compose.setContent {
            MiPatrimonioTheme { AppMenuContent(Destino.Inicio.ruta, status, onSelect = {}) }
        }

        val firstEntry = compose.onNodeWithText("Apuntes")
        val position = firstEntry.fetchSemanticsNode().boundsInRoot.top
        compose.runOnIdle { status = MenuSyncStatus(R.string.menu_sync_date, listOf("12/12/2026", "22:35")) }
        compose.onNodeWithText("Sincronizado el 12/12/2026 a las 22:35").assertExists()
        assertEquals(position, firstEntry.fetchSemanticsNode().boundsInRoot.top, 0f)
    }

    @Test
    fun elPanelSolicitaElEstadoAlIniciarElDeslizamientoDesdeElCentro() {
        lateinit var drawer: DrawerState
        var refreshCount = 0
        compose.setContent {
            MiPatrimonioTheme {
                drawer = rememberDrawerState(DrawerValue.Closed)
                AppMenu(drawer, Rutas.CUENTAS, null, onNavigate = {}, onOpening = { refreshCount++ }) {
                    Box(Modifier.fillMaxSize().testTag("content"))
                }
            }
        }

        val surface = compose.onNodeWithTag("content")
        surface.performTouchInput {
            down(center)
            moveTo(center + Offset(32f, 0f))
        }
        compose.runOnIdle {
            assertEquals(1, refreshCount)
            assertEquals(DrawerValue.Closed, drawer.targetValue)
        }
        surface.performTouchInput {
            moveTo(center + Offset(180f, 0f))
            up()
        }
        compose.runOnIdle {
            assertTrue(drawer.isOpen)
            assertEquals(1, refreshCount)
        }
    }

    @Test
    fun atrasCierraElMenuSinCambiarDePantalla() {
        lateinit var drawer: DrawerState
        lateinit var back: OnBackPressedDispatcher
        var screenBacks = 0
        compose.setContent {
            MiPatrimonioTheme {
                back = requireNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
                drawer = rememberDrawerState(DrawerValue.Closed)
                AppMenu(drawer, Destino.Movimientos.ruta, null, onNavigate = {}) {
                    BackHandler { screenBacks++ }
                    Box(Modifier.fillMaxSize().testTag("content"))
                }
            }
        }

        compose.onNodeWithTag("content").performTouchInput { swipeRight() }
        compose.runOnIdle {
            assertTrue(drawer.isOpen)
            back.onBackPressed()
        }
        compose.runOnIdle {
            assertTrue(drawer.isClosed)
            assertEquals(0, screenBacks)
            back.onBackPressed()
            assertEquals(1, screenBacks)
        }
    }

    @Test
    fun elDeslizamientoHorizontalDelContenidoTienePrioridad() {
        lateinit var drawer: DrawerState
        var dragDistance = 0f
        compose.setContent {
            MiPatrimonioTheme {
                drawer = rememberDrawerState(DrawerValue.Closed)
                AppMenu(drawer, Destino.Inicio.ruta, null, onNavigate = {}) {
                    Box(Modifier.fillMaxSize().testTag("content").pointerInput(Unit) {
                        detectHorizontalDragGestures { change, distance ->
                            change.consume()
                            dragDistance += distance
                        }
                    })
                }
            }
        }

        compose.onNodeWithTag("content").performTouchInput {
            swipe(start = center, end = center + Offset(180f, 0f))
        }
        compose.runOnIdle {
            assertTrue(dragDistance > 0f)
            assertTrue(drawer.isClosed)
        }
    }

    @Test
    fun noAbreElMenuAlDeslizarEnUnDetalle() {
        lateinit var drawer: DrawerState
        compose.setContent {
            MiPatrimonioTheme {
                drawer = rememberDrawerState(DrawerValue.Closed)
                AppMenu(drawer, Rutas.CATEGORIA, null, onNavigate = {}) {
                    Box(Modifier.fillMaxSize().testTag("content"))
                }
            }
        }

        compose.onNodeWithTag("content").performTouchInput {
            swipe(start = center, end = center + Offset(180f, 0f))
        }
        compose.runOnIdle { assertTrue(drawer.isClosed) }
    }
}
