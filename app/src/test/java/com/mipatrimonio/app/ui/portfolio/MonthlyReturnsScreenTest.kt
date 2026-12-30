package com.mipatrimonio.app.ui.portfolio

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mipatrimonio.app.data.db.SyncMovimientoEntity
import com.mipatrimonio.app.data.db.SyncProductoEntity
import com.mipatrimonio.app.data.db.SyncValoracionEntity
import com.mipatrimonio.app.ui.theme.MiPatrimonioTheme
import java.time.YearMonth
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h720dp-mdpi")
class MonthlyReturnsScreenTest {
    @get:Rule val compose = createComposeRule()
    private val month = YearMonth.of(2025, 5)
    private var saved: ReturnDraft? = null
    private var deleted: YearMonth? = null

    private fun open(hidden: Boolean, withTotal: Boolean = true) {
        val history = ReturnHistory(
            SyncProductoEntity("p", "local", "Capital", null, "private_equity", "EUR", null, null, ""),
            listOf(SyncMovimientoEntity(
                "c", "local", "p", month.atDay(1).toEpochDay(), "compra", "10", 10000,
                null, null, "manual", null, null, "",
            )),
            if (withTotal) listOf(SyncValoracionEntity("v", "local", "p", "2025-05-31", 123456)) else emptyList(),
            month.plusMonths(1).atDay(1),
        )
        val edit = mutableStateOf(ReturnEdit())
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.3f)) {
                MiPatrimonioTheme {
                    MonthlyReturnsContent(
                        ReturnState(history, edit.value), hidden, { edit.value = ReturnEdit(it) },
                        { saved = it }, { deleted = it },
                    )
                }
            }
        }
    }

    private fun button(label: String): SemanticsNodeInteraction {
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(label))
        return compose.onNodeWithText(label).performScrollTo().assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
    }

    private fun assertTotalIsMasked() {
        val shown = compose.onNode(hasSetTextAction() and hasText("Total opcional (€)"))
            .fetchSemanticsNode().config[SemanticsProperties.EditableText].text
        assertTrue(shown.isNotEmpty() && shown.all { it == '•' })
    }

    @Test fun ocultaElTotalPeroLoConservaAlGuardar() {
        open(hidden = true)
        compose.onNode(hasSetTextAction() and hasText("Porcentaje (%)")).performTextInput("2")
        assertTotalIsMasked()
        compose.onNodeWithText("1 234.56", substring = true).assertDoesNotExist()
        button("Guardar rendimiento").performClick()
        compose.runOnIdle { assertEquals(ReturnDraft(month, "2", "1234.56"), saved) }
    }

    @Test fun conLosImportesOcultosSePuedeEscribirElPrimerTotal() {
        open(hidden = true, withTotal = false)
        compose.onNode(hasSetTextAction() and hasText("Porcentaje (%)")).performTextInput("2")
        compose.onNode(hasSetTextAction() and hasText("Total opcional (€)")).performTextInput("987.65")
        assertTotalIsMasked()
        button("Guardar rendimiento").performClick()
        compose.runOnIdle { assertEquals(ReturnDraft(month, "2", "987.65"), saved) }
    }

    @Test fun avisaAlEscribirSiFaltaElTotal() {
        open(hidden = false, withTotal = false)
        compose.onNode(hasSetTextAction() and hasText("Porcentaje (%)")).performTextInput("1")
        compose.onNodeWithText("Escribe el total que enseña tu bróker.").performScrollTo().assertIsDisplayed()
    }

    @Test fun pideConfirmacionParaBorrarElCierre() {
        open(hidden = false)
        button("Editar").performClick()
        button("Borrar").performClick()
        compose.onNodeWithText("¿Borrar el rendimiento de mayo de 2025 y su valor?").assertIsDisplayed()
        compose.runOnIdle { assertNull(deleted) }
        compose.onNode(hasAnyAncestor(isDialog()) and hasText("Borrar")).performClick()
        compose.runOnIdle { assertEquals(month, deleted) }
    }
}
