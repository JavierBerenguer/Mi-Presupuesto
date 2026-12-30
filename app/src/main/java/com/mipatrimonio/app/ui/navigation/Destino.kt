package com.mipatrimonio.app.ui.navigation

import android.net.Uri
import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ShowChart
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Tune
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.ImageVector
import com.mipatrimonio.app.R
import com.mipatrimonio.app.domain.model.TransactionType
import java.time.YearMonth

enum class Area { DiaADia, Patrimonio, Inversiones }

/** Inicio no tiene área propia: es común a todas. */
enum class Destino(val ruta: String, @StringRes val titulo: Int, val icono: ImageVector, val area: Area?) {
    Inicio("inicio", R.string.nav_inicio, MenuIcons.inicio, null),
    Movimientos("movimientos", R.string.nav_movimientos, MenuIcons.apuntes, Area.DiaADia),
    Categorias("categorias", R.string.nav_categorias, MenuIcons.categorias, Area.DiaADia),
    Presupuesto("presupuestos", R.string.nav_presupuesto, MenuIcons.presupuestos, Area.DiaADia),
    Mes("patrimonio/mes", R.string.wealth_month, MenuIcons.mes, Area.Patrimonio),
    Fondo("patrimonio/fondo", R.string.wealth_fund_tab, MenuIcons.fondo, Area.Patrimonio),
    Hitos("patrimonio/hitos", R.string.wealth_milestones, MenuIcons.hitos, Area.Patrimonio),
    Cartera("inversiones", R.string.menu_portfolio, MenuIcons.cartera, Area.Inversiones),
    Operaciones("inversiones/operaciones", R.string.ops_title, MenuIcons.operaciones, Area.Inversiones),
    Rendimiento("inversiones/rendimiento", R.string.perf_title, MenuIcons.rendimiento, Area.Inversiones),
    ;

    companion object {
        val principales = entries.toList()
        val rutaInicial = Inicio.ruta
    }
}

internal fun destinosCentrales(area: Area): List<Destino> = when (area) {
    Area.DiaADia -> listOf(Destino.Movimientos, Destino.Categorias, Destino.Presupuesto)
    Area.Patrimonio -> listOf(Destino.Mes, Destino.Fondo, Destino.Hitos)
    Area.Inversiones -> listOf(Destino.Cartera, Destino.Operaciones, Destino.Rendimiento)
}

/** El área de la barra inferior. En Inicio y en las pantallas secundarias se mantiene la última visitada. */
@Composable
internal fun rememberAreaDeBarra(destino: Destino?): Area {
    var ultima by rememberSaveable { mutableStateOf(Area.DiaADia) }
    val area = destino?.area ?: ultima
    SideEffect { ultima = area }
    return area
}

/** Rutas secundarias (con flecha atrás y sin barra inferior). */
object Rutas {
    const val RENTA = "inversiones/renta"
    const val NUEVO = "nuevo"
    const val CUENTAS = "cuentas"
    const val CATEGORIAS_GESTION = "categorias/gestion"
    const val CATEGORIA = "categorias/{id}?mes={mes}&tipo={tipo}"
    const val NOTIFICACIONES = "notificaciones"
    const val PROVEEDORES = "proveedores-de-datos"
    const val PROPUESTAS = "propuestas"
    const val AUTOMATIZACION_NOTIFICACIONES = "automatizacion-notificaciones"
    const val AUTOMATIZACION_NOTIFICACIONES_ROUTE = "$AUTOMATIZACION_NOTIFICACIONES?tab={tab}"
    const val ENSENAR_NOTIFICACION = "automatizacion-notificaciones/ensenar/{id}"
    const val CONFIGURAR_REGLA = "automatizacion-notificaciones/regla/{id}"
    const val ESTRUCTURA = "automatizacion-notificaciones/estructura/{id}"
    const val AJUSTES = "ajustes"
    const val DIAGNOSTICO_NOTIFICACIONES = "diagnostico-notificaciones"
    const val RECURRENTES = "ordenes-permanentes"
    const val COPIAS = "copias-seguridad"
    const val IMPORTAR = "importar"
    const val IMPORTAR_TRADE_REPUBLIC = "importar-trade-republic"
    const val IMPORTAR_NEVERLESS = "importar-neverless"
    const val IMPORTAR_MYINVESTOR = "importar-myinvestor"
    const val IMPORTAR_PLANTILLA = "importar-plantilla"
    const val RECURRENTE = "orden-permanente/{id}"
    const val APUNTE = "apunte/{id}"
    const val SINCRONIZACION = "sincronizacion-rumbo"
    const val NUEVA_OPERACION = "operaciones/nueva"
    const val OPERACION = "operaciones/formulario/{accion}?producto={producto}&operacion={operacion}"
    const val NUEVO_PRODUCTO = "cartera/nuevo"
    const val EDITAR_PRODUCTO = "cartera/editar/{id}"
    const val OBJETIVO_FONDO = "objetivos/fondo"
    const val OBJETIVO_HITOS = "objetivos/hitos"
    const val OBJETIVO_PATRIMONIO = "objetivos/patrimonio"
    const val OBJETIVO_REPARTO = "objetivos/reparto"
    const val REGISTRAR_PRODUCTO = "cartera/registrar/{id}/{accion}"
    const val PRODUCTO_CARTERA = "cartera/producto/{id}"

    fun apunte(id: String?) = "apunte/${id ?: NUEVO}"
    fun categoria(id: String, mes: YearMonth, tipo: TransactionType) =
        "categorias/${Uri.encode(id)}?mes=$mes&tipo=${tipo.name}"
    fun recurrente(id: String?) = "orden-permanente/${id ?: NUEVO}"
    fun ensenarNotificacion(id: String) = "automatizacion-notificaciones/ensenar/$id"
    fun configurarRegla(id: String) = "automatizacion-notificaciones/regla/$id"
    fun estructura(id: String) = "automatizacion-notificaciones/estructura/$id"
    fun operacion(accion: String, producto: String? = null, operacion: String? = null) =
        Uri.parse("operaciones/formulario").buildUpon().appendPath(accion).apply {
            producto?.let { appendQueryParameter("producto", it) }
            operacion?.let { appendQueryParameter("operacion", it) }
        }.build().toString()

    fun productoCartera(id: String) = "cartera/producto/$id"
    fun automatizacionNotificaciones(tab: String) = "$AUTOMATIZACION_NOTIFICACIONES?tab=$tab"
}

internal enum class SettingsDestination(
    val route: String,
    @StringRes val title: Int,
    val icon: ImageVector,
) {
    NOTIFICACIONES(Rutas.NOTIFICACIONES, R.string.aj_bank_notifications, Icons.Filled.Notifications),
    AUTOMATIZACION(Rutas.AUTOMATIZACION_NOTIFICACIONES, R.string.aj_notification_automation, Icons.Filled.Tune),
    PROPUESTAS(Rutas.PROPUESTAS, R.string.aj_pending_proposals, Icons.Filled.Schedule),
    PROVEEDORES(Rutas.PROVEEDORES, R.string.prov_title, Icons.AutoMirrored.Filled.ShowChart),
}
