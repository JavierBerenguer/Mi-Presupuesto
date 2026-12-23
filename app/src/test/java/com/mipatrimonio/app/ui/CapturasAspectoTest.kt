package com.mipatrimonio.app.ui

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Density
import com.mipatrimonio.app.data.sync.PortfolioClass
import com.mipatrimonio.app.data.sync.PortfolioHistoryPoint
import com.mipatrimonio.app.data.sync.PortfolioProduct
import com.mipatrimonio.app.data.sync.PortfolioSummary
import com.mipatrimonio.app.data.sync.PortfolioTotal
import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.AccountType
import com.mipatrimonio.app.domain.model.Transaction
import com.mipatrimonio.app.domain.model.TransactionSource
import com.mipatrimonio.app.domain.model.TransactionType
import com.mipatrimonio.app.domain.usecase.Period
import com.mipatrimonio.app.ui.components.BottomNavBar
import com.mipatrimonio.app.ui.home.HomeContent
import com.mipatrimonio.app.ui.home.buildHomeState
import com.mipatrimonio.app.ui.navigation.Destino
import com.mipatrimonio.app.ui.portfolio.PortfolioContent
import com.mipatrimonio.app.ui.portfolio.PortfolioStatus
import com.mipatrimonio.app.ui.portfolio.PortfolioUiState
import com.mipatrimonio.app.ui.portfolio.buildPortfolioEvolution
import com.mipatrimonio.app.ui.theme.MiPatrimonioTheme
import java.io.File
import java.math.BigDecimal
import java.time.LocalDate
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-mdpi")
class CapturasAspectoTest {
    @get:Rule val compose = createComposeRule()
    private val today = LocalDate.of(2026, 12, 23)

    @Test fun inicioOscuro() = captureHome("Inicio_oscuro")
    @Test fun inicioClaro() = captureHome("Inicio_claro", dark = false)

    @Test
    @Config(qualifiers = "w360dp-h844dp-mdpi")
    fun inicioLetraGrande() = captureHome("Inicio_letra_grande", fontScale = 1.3f)

    @Test fun inicioOculto() = captureHome("Inicio_oculto", hidden = true)
    @Test fun inicioPerdidas() = captureHome("Inicio_perdidas", loss = true)
    @Test fun inicioSinInversiones() = captureHome("Inicio_sin_inversiones", withInvestments = false)

    @Test
    @Config(qualifiers = "w390dp-h1560dp-mdpi")
    fun inversionesOscuro() = capturePortfolio("Inversiones_oscuro")

    @Test
    @Config(qualifiers = "w390dp-h1560dp-mdpi")
    fun inversionesClaro() = capturePortfolio("Inversiones_claro", dark = false)

    @Test
    @Config(qualifiers = "w360dp-h1560dp-mdpi")
    fun inversionesLetraGrande() = capturePortfolio("Inversiones_letra_grande", fontScale = 1.3f)

    @Test
    @Config(qualifiers = "w390dp-h1560dp-mdpi")
    fun inversionesPerdidas() = capturePortfolio("Inversiones_perdidas", loss = true)

    @Test fun inversionesSinDatos() = capturePortfolio("Inversiones_sin_datos", withInvestments = false)

    private fun captureHome(
        name: String,
        dark: Boolean = true,
        fontScale: Float = 1f,
        hidden: Boolean = false,
        loss: Boolean = false,
        withInvestments: Boolean = true,
    ) {
        val state = buildHomeState(
            baseCurrency = "EUR",
            accounts = listOf(Account("a", "Cuenta corriente", AccountType.CORRIENTE, "EUR", 1_133_640L, false, 0L)),
            transactions = listOf(
                transaction("i", TransactionType.INGRESO, 245_000L),
                transaction("g", TransactionType.GASTO, 138_640L),
            ),
            transfers = emptyList(),
            categories = emptyList(),
            budgets = emptyList(),
            today = today,
            period = Period.ANIO,
            hideAmounts = hidden,
            portfolioSummary = if (withInvestments) summary(loss) else null,
        )
        capture(name, dark, fontScale, Destino.Inicio) { HomeContent(state, emptyList()) }
    }

    private fun capturePortfolio(
        name: String,
        dark: Boolean = true,
        fontScale: Float = 1f,
        loss: Boolean = false,
        withInvestments: Boolean = true,
    ) {
        val summary = if (withInvestments) summary(loss) else null
        val state = PortfolioUiState(
            loading = false,
            status = if (summary == null) PortfolioStatus.NO_SUMMARY else PortfolioStatus.READY,
            summary = summary,
            period = Period.ANIO,
            evolution = buildPortfolioEvolution(summary?.history, Period.ANIO, today),
        )
        capture(name, dark, fontScale, Destino.Cartera) {
            PortfolioContent(state, {}, {}, {}, {}, {}, {})
        }
    }

    private fun capture(
        name: String,
        dark: Boolean,
        fontScale: Float,
        destination: Destino,
        content: @Composable () -> Unit,
    ) {
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                MiPatrimonioTheme(modoOscuro = dark) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        Column(Modifier.fillMaxSize()) {
                            Box(Modifier.weight(1f)) { content() }
                            BottomNavBar(destination, {})
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        val module = if (File("src/main").isDirectory) File(".") else File("app")
        val file = File(module, "build/capturas/$name.png")
        file.parentFile?.mkdirs()
        file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        assertTrue(file.isFile && file.length() > 0)
    }

    private fun transaction(id: String, type: TransactionType, amount: Long) = Transaction(
        id, type, amount, "EUR", today.minusDays(2), "a", null, "", "", "",
        TransactionSource.MANUAL, 0L, 0L,
    )

    private fun summary(loss: Boolean): PortfolioSummary {
        val contributed = if (loss) 4_000_000L else 3_320_000L
        val value = 3_865_000L
        val gain = value - contributed
        val rate = if (loss) BigDecimal("-0.03375") else BigDecimal("0.1642")
        val products = listOf(
            PortfolioProduct("p1", "Fondo Mundo", "Fondo", 3_092_000L, contributed - 800_000L,
                gain + 27_000L, rate, null, BigDecimal("412.3"), null, BigDecimal("0.8")),
            PortfolioProduct("p2", "Fondo Europa", "Fondo", 773_000L, 800_000L,
                -27_000L, BigDecimal("-0.03375"), null, BigDecimal("205.1"), null, BigDecimal("0.2")),
        )
        val history = (11 downTo 0).map { offset ->
            PortfolioHistoryPoint(today.minusMonths(offset.toLong()), value + (if (loss) 1 else -1) * offset * 40_000L)
        }
        return PortfolioSummary(
            today.toString(), "EUR", PortfolioTotal(value, contributed, gain, rate, rate, 30_000L),
            listOf(PortfolioClass("Fondo", value, BigDecimal.ONE)), products, emptyList(), history,
        )
    }
}
