package com.mipatrimonio.app.data.sync

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mipatrimonio.app.data.db.SyncAjustesEntity
import com.mipatrimonio.app.data.db.SyncMovimientoEntity
import com.mipatrimonio.app.data.db.SyncProductoEntity
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.AccountType
import com.mipatrimonio.app.ui.common.formatDate
import com.mipatrimonio.app.ui.portfolio.AdjustFields
import com.mipatrimonio.app.ui.portfolio.MoveFields
import com.mipatrimonio.app.ui.portfolio.NewOperation
import com.mipatrimonio.app.ui.portfolio.OperationScreen
import com.mipatrimonio.app.ui.portfolio.PortfolioAction
import com.mipatrimonio.app.ui.portfolio.PortfolioOperationViewModel
import com.mipatrimonio.app.ui.portfolio.TransferFields
import com.mipatrimonio.app.ui.theme.MiPatrimonioTheme
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

internal class PortfolioTransferLayoutTest : PortfolioSyncTest() {
    @get:Rule val compose = createComposeRule()

    private val product = SyncProductoEntity("a", LOCAL_PROFILE, "Fondo de origen", null,
        "fondo", "EUR", null, null, "", "yahoo")
    private val market = PortfolioMarket(listOf(product, product.copy(id = "b", nombre = "Destino")),
        emptyList(), emptyList())
    private val purchase = SyncMovimientoEntity("buy", LOCAL_PROFILE, "a", day.minusDays(1).toEpochDay(),
        "compra", "1.12345678", 10000, null, null, "movil", null, null, "")

    private fun smallScreen(content: @Composable () -> Unit) {
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.3f)) {
                MiPatrimonioTheme { Column(Modifier.width(320.dp)) { content() } }
            }
        }
    }

    private fun fields(content: @Composable () -> Unit) = smallScreen {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) { content() }
    }

    @Test fun traspasoEn320DpConLetraGrande() {
        val vm = PortfolioOperationViewModel(sync.portfolioEditor)
        fields { TransferFields("a", null, market, listOf(purchase), vm) }
        compose.onNodeWithText("Todas").performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithText("1.12345678").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Unidades que entran").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Guardar traspaso").performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
    }

    @Test fun cuadrarEn320DpConLetraGrandeSinRepetirLaNotaAutomatica() {
        val vm = PortfolioOperationViewModel(sync.portfolioEditor)
        val adjustment = purchase.copy(id = "adjust", tipo = "ajuste", importeMinor = 0,
            fecha = day.toEpochDay(), unidades = "0", nota = "Mi Patrimonio calculaba 7")
        fields { AdjustFields("a", adjustment, market, listOf(purchase, adjustment), vm) }
        compose.onNodeWithText("Mi Patrimonio calculaba 7").assertDoesNotExist()
        compose.onNodeWithText("Unidades según tu banco").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Con tu cifra, −1.123457.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Guardar").performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
    }

    @Test fun nuevaOperacionEn320DpConLetraGrande() {
        val selected = mutableListOf<PortfolioAction>()
        smallScreen { NewOperation(onDismiss = {}) { selected.add(it) } }
        for (text in listOf("Traspaso", "Cuadrar unidades", "Compras periódicas")) {
            compose.onNodeWithText(text).performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp).performClick()
        }
        compose.runOnIdle {
            assertEquals(listOf(PortfolioAction.TRANSFER, PortfolioAction.ADJUST, PortfolioAction.PERIODIC), selected)
        }
    }

    private fun awaitText(text: String) {
        compose.waitUntil(5000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun conservaLaNotaSiDesapareceElAjusteMientrasSeEdita() = runTest {
        val editor = sync.portfolioEditor
        dao.upsertProducto(product)
        val id = editor.saveAdjustment(product.id, day, java.math.BigDecimal.ONE, "")
        val vm = PortfolioOperationViewModel(editor)
        var closed = false
        smallScreen { OperationScreen(PortfolioAction.ADJUST, product.id, id, vm) { closed = true } }
        awaitText("Nota")
        compose.onNodeWithText("Nota").performScrollTo().performTextInput("Mi cambio")
        editor.deleteMovement(id)
        compose.onNodeWithText("Guardar").performScrollTo().performClick()
        awaitText("Esa operación ya no existe.")
        compose.onNodeWithText("Mi cambio").performScrollTo().assertIsDisplayed()
        compose.runOnIdle { assertEquals(false, closed) }
    }

    @Test fun moverEn320DpRecibeCambiosDeRoomSinReabrir() = runTest {
        val editor = sync.portfolioEditor
        val id = editor.saveProduct(product = LocalProduct("Fondo", "fondo", fuente = "yahoo", codigo = "ABC"))
        for (name in listOf("Banco", "Destino")) {
            LedgerRepository(db) { 1000L }.saveAccount(Account(name, name, AccountType.OTRA, "EUR", 50000,
                false, 1, institution = name))
        }
        val vm = PortfolioOperationViewModel(editor)
        fields { MoveFields(product.copy(id = id), vm) }
        awaitText("Guardar traspaso")
        compose.onNodeWithText("Guardar traspaso").performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        val data = """{"traspasosCartera":[{"id":"m","producto":"$id","fecha":"$day","unidades":1,"desde":"a","hasta":"b"}]}"""
        dao.upsertAjustes(SyncAjustesEntity(LOCAL_PROFILE, data, "2026-01-02T10:00:00Z"))
        awaitText("Traspasos anotados")
        compose.onNodeWithContentDescription("Borrar traspaso del ${formatDate(day)}")
            .performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithText("¿Borrar este traspaso entre carteras?").assertIsDisplayed()
    }

    @Test fun alRecrearElFormularioConservaElOriginalYCierraSiYaGuardo() {
        val vm = PortfolioOperationViewModel(sync.portfolioEditor)
        val original = purchase.copy(tipo = "ajuste")
        assertEquals(original, vm.original(original.id, listOf(original)))
        assertEquals(original, vm.original(original.id, listOf(original.copy(nota = "Web"))))
        assertEquals(original, vm.original(original.id, emptyList()))
        var closed = 0
        vm.save {}
        compose.waitUntil(5000) { vm.saved.value }
        smallScreen { OperationScreen(PortfolioAction.ADJUST, "a", original.id, vm) { closed++ } }
        compose.runOnIdle { assertEquals(1, closed) }
    }
}
