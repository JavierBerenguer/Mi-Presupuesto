package com.mipatrimonio.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

@Immutable
data class MiPatrimonioExtraColors(
    val expense: Color,
    val chipBackground: Color,
    val track: Color,
    val chartAccent: Color,
    val chartSecondary: Color,
    val surfaceVariant: Color,
    val productColors: List<Color>,
)

private val DarkExtras = MiPatrimonioExtraColors(
    expense = ExpenseDark,
    chipBackground = DarkChipBackground,
    track = DarkBackground,
    chartAccent = AccentGold,
    chartSecondary = ChartSage,
    surfaceVariant = DarkSurfaceVariant,
    productColors = DarkProductColors,
)

private val LightExtras = MiPatrimonioExtraColors(
    expense = ExpenseLight,
    chipBackground = LightChipBackground,
    track = LightBackground,
    chartAccent = Color(0xFF7D5907),
    chartSecondary = Color(0xFF39715F),
    surfaceVariant = LightSurfaceVariant,
    productColors = LightProductColors,
)

val LocalMiPatrimonioExtraColors = staticCompositionLocalOf { DarkExtras }

val MaterialTheme.extras: MiPatrimonioExtraColors
    @Composable get() = LocalMiPatrimonioExtraColors.current

internal val EsquemaOscuro = darkColorScheme(
    primary = DarkPrimary,
    onPrimary = Color(0xFF0B2A20),
    primaryContainer = DarkPrimaryContainer,
    onPrimaryContainer = DarkPrimary,
    secondary = ChartSage,
    onSecondary = Color(0xFF12372C),
    secondaryContainer = DarkSurfaceVariant,
    onSecondaryContainer = DarkOnSurface,
    tertiary = AccentGold,
    onTertiary = DarkBackground,
    tertiaryContainer = DarkSurfaceVariant,
    onTertiaryContainer = AccentGold,
    background = DarkBackground,
    onBackground = DarkOnSurface,
    surface = DarkSurface,
    onSurface = DarkOnSurface,
    surfaceVariant = DarkSurfaceVariant,
    onSurfaceVariant = DarkOnSurfaceVariant,
    outline = DarkOutline,
    outlineVariant = DarkOutline,
    error = ExpenseDark,
    onError = DarkBackground,
    errorContainer = DarkSurfaceVariant,
    onErrorContainer = ExpenseDark,
    surfaceTint = DarkPrimary,
    inverseSurface = LightSurface,
    inverseOnSurface = LightOnSurface,
    inversePrimary = LightPrimary,
    surfaceBright = DarkSurfaceVariant,
    surfaceDim = DarkBackground,
    surfaceContainerLowest = DarkBackground,
    surfaceContainerLow = DarkSurface,
    surfaceContainer = DarkSurface,
    surfaceContainerHigh = DarkSurfaceVariant,
    surfaceContainerHighest = DarkSurfaceVariant,
)

internal val EsquemaClaro = lightColorScheme(
    primary = LightPrimary,
    onPrimary = Color.White,
    primaryContainer = LightPrimaryContainer,
    onPrimaryContainer = LightPrimary,
    secondary = Color(0xFF39715F),
    onSecondary = Color.White,
    secondaryContainer = LightSurfaceVariant,
    onSecondaryContainer = LightOnSurface,
    tertiary = LightExtras.chartAccent,
    onTertiary = Color.White,
    tertiaryContainer = LightSurfaceVariant,
    onTertiaryContainer = LightExtras.chartAccent,
    background = LightBackground,
    onBackground = LightOnSurface,
    surface = LightSurface,
    onSurface = LightOnSurface,
    surfaceVariant = LightSurfaceVariant,
    onSurfaceVariant = LightOnSurfaceVariant,
    outline = LightOutline,
    outlineVariant = LightOutline,
    error = ExpenseLight,
    onError = Color.White,
    errorContainer = LightSurfaceVariant,
    onErrorContainer = ExpenseLight,
    surfaceTint = LightPrimary,
    inverseSurface = DarkSurface,
    inverseOnSurface = DarkOnSurface,
    inversePrimary = DarkPrimary,
    surfaceBright = LightSurface,
    surfaceDim = LightBackground,
    surfaceContainerLowest = LightSurface,
    surfaceContainerLow = LightBackground,
    surfaceContainer = LightSurface,
    surfaceContainerHigh = LightSurfaceVariant,
    surfaceContainerHighest = LightSurfaceVariant,
)

/** Modo oscuro por defecto; el claro se conserva como opción de ajustes. */
@Composable
fun MiPatrimonioTheme(
    modoOscuro: Boolean = true,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(
        LocalMiPatrimonioExtraColors provides if (modoOscuro) DarkExtras else LightExtras,
    ) {
        MaterialTheme(
            colorScheme = if (modoOscuro) EsquemaOscuro else EsquemaClaro,
            typography = MiPatrimonioTypography,
            shapes = MiPatrimonioShapes,
            content = content,
        )
    }
}
