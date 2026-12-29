package com.mipatrimonio.app.ui.navigation

import androidx.annotation.StringRes
import androidx.compose.ui.graphics.vector.ImageVector
import com.mipatrimonio.app.R

internal data class MenuEntry(val route: String, @StringRes val title: Int, val icon: ImageVector)

internal data class MenuGroup(@StringRes val title: Int, val entries: List<MenuEntry>)

internal val menuGroups = listOf(
    MenuGroup(R.string.menu_daily, listOf(
        MenuEntry(Destino.Movimientos.ruta, R.string.nav_movimientos, MenuIcons.apuntes),
        MenuEntry(Destino.Categorias.ruta, Destino.Categorias.titulo, Destino.Categorias.icono),
        MenuEntry(Destino.Presupuesto.ruta, R.string.menu_budgets, MenuIcons.presupuestos),
        MenuEntry(Rutas.CUENTAS, R.string.nav_cuentas, MenuIcons.cuentas),
        MenuEntry(Rutas.RECURRENTES, R.string.recurring_title, MenuIcons.ordenes),
    )),
    MenuGroup(R.string.menu_wealth, listOf(
        MenuEntry(Destino.Mes.ruta, Destino.Mes.titulo, Destino.Mes.icono),
        MenuEntry(Destino.Fondo.ruta, R.string.wealth_fund, Destino.Fondo.icono),
        MenuEntry(Destino.Hitos.ruta, R.string.wealth_milestones_projection, Destino.Hitos.icono),
    )),
    MenuGroup(R.string.nav_cartera, listOf(
        MenuEntry(Destino.Cartera.ruta, Destino.Cartera.titulo, Destino.Cartera.icono),
        MenuEntry(Destino.Operaciones.ruta, Destino.Operaciones.titulo, Destino.Operaciones.icono),
        MenuEntry(Destino.Rendimiento.ruta, Destino.Rendimiento.titulo, Destino.Rendimiento.icono),
        MenuEntry(Rutas.RENTA, R.string.tax_title, MenuIcons.renta),
    )),
    MenuGroup(R.string.menu_general, listOf(
        MenuEntry(Rutas.IMPORTAR, R.string.import_menu_title, MenuIcons.importar),
        MenuEntry(Rutas.COPIAS, R.string.backup_nav_title, MenuIcons.copias),
        MenuEntry(Rutas.SINCRONIZACION, R.string.sync_title, MenuIcons.sincronizacion),
        MenuEntry(Rutas.AJUSTES, R.string.nav_ajustes, MenuIcons.ajustes),
    )),
)

/** Pantallas desde las que se abre el menú deslizando: las suyas e Inicio, que solo está en la barra. */
internal fun isMenuRoute(route: String?): Boolean =
    route == Destino.Inicio.ruta || menuGroups.any { group -> group.entries.any { it.route == route } }
