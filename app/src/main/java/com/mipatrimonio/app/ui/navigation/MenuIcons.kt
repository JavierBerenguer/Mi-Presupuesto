package com.mipatrimonio.app.ui.navigation

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

internal object MenuIcons {
    val inicio = icon("Inicio", "M4 11l8-7 8 7v9h-5v-6H9v6H4z")
    val apuntes = icon("Apuntes", "M7 8h11l-3-3M17 16H6l3 3")
    val categorias = icon("Categorías", "M4 4h7v7H4zM13 4h7v7h-7zM4 13h7v7H4zM13 13h7v7h-7z")
    val presupuestos = icon("Presupuestos", "M12 3v9h9A9 9 0 1 1 12 3zM15 3.5A9 9 0 0 1 20.5 9H15z")
    val cuentas = icon("Cuentas", "M4 7h14a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2zM4 7a2 2 0 0 1 2-2h10M16 13h1")
    val ordenes = icon("Órdenes permanentes", "M12 4a8 8 0 1 0 0 16 8 8 0 0 0 0-16zM12 8v4l3 2")
    val cartera = icon("Cartera", "M4 18l5-6 4 3 7-9M15 6h5v5")
    val mes = icon("El mes", "M5 6h14v14H5zM5 10h14M9 3v4M15 3v4")
    val fondo = icon("Fondo", "M12 3l7 3v6c0 4-3 7-7 9-4-2-7-5-7-9V6z")
    val hitos = icon("Hitos", "M6 21V4h11l-2 4 2 4H6")
    val operaciones = icon("Operaciones", "M6 4h12v16l-3-2-3 2-3-2-3 2zM9 9h6M9 13h6")
    val rendimiento = icon("Rendimiento", "M5 20V11M10 20V5M15 20v-6M20 20V8")
    val renta = icon("Renta", "M5 3h9l5 5v13H5zM14 3v5h5M9 12h6M9 16h4")
    val importar = icon("Importar", "M12 4v11M8 11l4 4 4-4M5 19h14")
    val copias = icon("Copias y exportar", "M12 15V4M8 8l4-4 4 4M5 19h14")
    val sincronizacion = icon("Sincronización", "M5 12a7 7 0 0 1 12-5l2 2M19 5v4h-4M19 12a7 7 0 0 1-12 5l-2-2M5 19v-4h4")
    val ajustes = icon("Ajustes", "M4 7h9M17 7h3M4 17h3M11 17h9M15 5a2 2 0 1 0 0 4 2 2 0 0 0 0-4zM9 15a2 2 0 1 0 0 4 2 2 0 0 0 0-4z")
    val menu = icon("Menú", "M4 7h16M4 12h16M4 17h16")

    private fun icon(name: String, path: String): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
            .addPath(
                pathData = PathParser().parsePathString(path).toNodes(),
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
            .build()
}
