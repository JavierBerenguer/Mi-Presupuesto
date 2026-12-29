package com.mipatrimonio.app.ui.common

import androidx.compose.runtime.compositionLocalOf

internal val LocalOnly = compositionLocalOf { false }

/** Si la cartera se puede cambiar desde el móvil: siempre sin cuenta y, con ella, salvo en la versión lite. */
internal val PortfolioEditable = compositionLocalOf { false }
