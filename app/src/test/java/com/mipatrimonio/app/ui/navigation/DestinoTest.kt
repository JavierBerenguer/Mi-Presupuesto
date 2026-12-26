package com.mipatrimonio.app.ui.navigation

import com.mipatrimonio.app.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class DestinoTest {
    @Test
    fun `hay cuatro destinos principales en el orden acordado`() {
        assertEquals(
            listOf(
                Destino.Inicio,
                Destino.Movimientos,
                Destino.Presupuesto,
                Destino.Cartera,
            ),
            Destino.principales,
        )
    }

    @Test
    fun `la ruta inicial es inicio`() {
        assertEquals("inicio", Destino.rutaInicial)
        assertSame(Destino.Inicio, Destino.entries.first { it.ruta == Destino.rutaInicial })
    }

    @Test
    fun `el menu conserva los grupos y el orden de las rutas y titulos`() {
        assertEquals(
            listOf(null, R.string.menu_daily, R.string.nav_cartera, R.string.menu_general),
            menuGroups.map { it.title },
        )
        assertEquals(
            listOf(1, 5, 2, 4),
            menuGroups.map { it.entries.size },
        )
        val entries = menuGroups.flatMap { it.entries }
        assertEquals(
            listOf(
                "inicio", "movimientos", "categorias", "presupuestos", "cuentas", "ordenes-permanentes",
                "inversiones", "cartera/panel-rumbo", "importar", "copias-seguridad", "sincronizacion-rumbo", "ajustes",
            ),
            entries.map { it.route },
        )
        assertEquals(entries.size, entries.map { it.route }.distinct().size)
        assertEquals(
            listOf(
                R.string.nav_inicio, R.string.nav_movimientos, R.string.nav_categorias, R.string.menu_budgets,
                R.string.nav_cuentas, R.string.recurring_title, R.string.menu_portfolio, R.string.rumbo_panel_title,
                R.string.import_menu_title, R.string.backup_nav_title, R.string.sync_title, R.string.nav_ajustes,
            ),
            entries.map { it.title },
        )
    }

    @Test
    fun `ajustes contiene solo la configuracion bancaria y los proveedores`() {
        assertEquals(
            listOf(Rutas.NOTIFICACIONES, Rutas.AUTOMATIZACION_NOTIFICACIONES, Rutas.PROPUESTAS, Rutas.PROVEEDORES),
            SettingsDestination.entries.map { it.route },
        )
    }

}
