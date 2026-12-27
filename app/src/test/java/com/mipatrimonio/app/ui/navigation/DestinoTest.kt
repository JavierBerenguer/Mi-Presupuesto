package com.mipatrimonio.app.ui.navigation

import com.mipatrimonio.app.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DestinoTest {
    @Test
    fun `los destinos de las areas son principales`() {
        assertEquals(
            listOf(
                Destino.Inicio,
                Destino.Movimientos,
                Destino.Categorias,
                Destino.Presupuesto,
                Destino.Mes,
                Destino.Fondo,
                Destino.Hitos,
                Destino.Cartera,
                Destino.Operaciones,
                Destino.Rendimiento,
            ),
            Destino.principales,
        )
    }

    @Test
    fun `los tres destinos centrales corresponden al area de la pantalla`() {
        val generales = listOf(Destino.Movimientos, Destino.Presupuesto, Destino.Cartera)
        val diarios = listOf(Destino.Movimientos, Destino.Categorias, Destino.Presupuesto)
        val patrimonio = listOf(Destino.Mes, Destino.Fondo, Destino.Hitos)
        val inversiones = listOf(Destino.Cartera, Destino.Operaciones, Destino.Rendimiento)
        val expected = mapOf(
            Destino.Inicio to generales,
            Destino.Movimientos to diarios,
            Destino.Categorias to diarios,
            Destino.Presupuesto to diarios,
            Destino.Mes to patrimonio,
            Destino.Fondo to patrimonio,
            Destino.Hitos to patrimonio,
            Destino.Cartera to inversiones,
            Destino.Operaciones to inversiones,
            Destino.Rendimiento to inversiones,
        )
        assertEquals(expected, Destino.entries.associateWith { destinosCentrales(it.area) })
    }

    @Test
    fun `cartera se llama inversiones desde fuera de su area`() {
        assertEquals(R.string.nav_cartera, tituloEnBarra(Destino.Cartera, Area.Inicio))
        assertEquals(R.string.menu_portfolio, tituloEnBarra(Destino.Cartera, Area.Inversiones))
        assertEquals(R.string.nav_movimientos, tituloEnBarra(Destino.Movimientos, Area.Inicio))
    }

    @Test
    fun `el deslizamiento solo se habilita en las entradas del menu`() {
        Destino.entries.forEach { assertTrue(isMenuRoute(it.ruta)) }
        assertTrue(isMenuRoute(Rutas.CUENTAS))
        assertFalse(isMenuRoute(Rutas.APUNTE))
        assertFalse(isMenuRoute(Rutas.CATEGORIA))
        assertFalse(isMenuRoute(Rutas.CATEGORIAS_GESTION))
        assertFalse(isMenuRoute(null))
    }

    @Test
    fun `la ruta inicial es inicio`() {
        assertEquals("inicio", Destino.rutaInicial)
        assertSame(Destino.Inicio, Destino.entries.first { it.ruta == Destino.rutaInicial })
    }

    @Test
    fun `el menu conserva los grupos y el orden de las rutas y titulos`() {
        assertEquals(
            listOf(null, R.string.menu_daily, R.string.menu_wealth, R.string.nav_cartera, R.string.menu_general),
            menuGroups.map { it.title },
        )
        assertEquals(
            listOf(1, 5, 3, 3, 4),
            menuGroups.map { it.entries.size },
        )
        val entries = menuGroups.flatMap { it.entries }
        assertEquals(
            listOf(
                "inicio", "movimientos", "categorias", "presupuestos", "cuentas", "ordenes-permanentes",
                "patrimonio/mes", "patrimonio/fondo", "patrimonio/hitos",
                "inversiones", "inversiones/operaciones", "inversiones/rendimiento",
                "importar", "copias-seguridad", "sincronizacion-rumbo", "ajustes",
            ),
            entries.map { it.route },
        )
        assertEquals(entries.size, entries.map { it.route }.distinct().size)
        assertEquals(
            listOf(
                R.string.nav_inicio, R.string.nav_movimientos, R.string.nav_categorias, R.string.menu_budgets,
                R.string.nav_cuentas, R.string.recurring_title,
                R.string.wealth_month, R.string.wealth_fund, R.string.wealth_milestones_projection,
                R.string.menu_portfolio, R.string.ops_title, R.string.perf_title,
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


    /** Las pilas guardadas por versiones anteriores llevan este patrón: si cambia, la app no puede restaurarlas. */
    @Test
    fun `la ruta del detalle de categoría no cambia de patrón`() {
        assertEquals("categorias/{id}?mes={mes}&tipo={tipo}", Rutas.CATEGORIA)
    }
}
