package com.mipatrimonio.app.ui.importer

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.importer.investments.PortfolioImport
import com.mipatrimonio.app.data.importer.investments.MercadoImportacion
import com.mipatrimonio.app.data.importer.investments.Registro
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.data.sync.PortfolioEditor
import com.mipatrimonio.app.data.sync.SyncConnectionException
import com.mipatrimonio.app.data.sync.SyncRepository
import com.mipatrimonio.app.testutil.SettingsStoreRule
import com.mipatrimonio.app.ui.common.PortfolioEditable
import com.mipatrimonio.app.ui.settings.ClearInvestmentsDialog
import com.mipatrimonio.app.ui.theme.MiPatrimonioTheme
import java.time.LocalDate
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-mdpi")
class InvestmentImportScreenTest {
    @get:Rule(order = 0) val settings = SettingsStoreRule()
    @get:Rule(order = 1) val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun soloAparecenSiSePuedeCambiarLaCartera() {
        var editable by mutableStateOf(false)
        var opened = 0
        compose.setContent {
            CompositionLocalProvider(PortfolioEditable provides editable) {
                ImportMenuScreen({}, {}, { opened++ }, { opened++ })
            }
        }
        compose.onNodeWithText("Extracto de MyInvestor").assertDoesNotExist()
        compose.onNodeWithText("Plantilla de inversiones").assertDoesNotExist()
        compose.runOnIdle { editable = true }
        compose.onNodeWithText("Extracto de MyInvestor").performClick()
        compose.onNodeWithText("Plantilla de inversiones").performClick()
        assertEquals(2, opened)
    }

    @Test fun girarConservaLaVistaPreviaYUnaFilaErroneaImpideGuardar() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).allowMainThreadQueries().build()
        try {
            val sync = SyncRepository(db, settings.repository, LedgerRepository(db), { _, _ -> error("Sin red") },
                clock = { 1767355200000L }, today = { LocalDate.of(2026, 1, 2) }, onOutboxEnqueued = { error("Envío") })
            val market = object : MercadoImportacion {
                override suspend fun buscar(identificador: String) = error("No se busca con fecha inválida")
                override suspend fun serie(producto: Registro) = error("Sin serie")
                override suspend fun cambio(moneda: String) = error("Sin cambio")
            }
            val model = InvestmentImportModel(app, PortfolioImport(db, sync.portfolioEditor, { emptyMap() }) { market }, false, flowOf(false))
            val restoration = StateRestorationTester(compose)
            restoration.setContent {
                val state by model.uiState.collectAsStateWithLifecycle()
                MiPatrimonioTheme {
                    InvestmentImportContent(state, false, false, false, {}, {}, model::text, model::review,
                        model::confirm, model::reset, model::choose)
                }
            }
            compose.onNode(hasSetTextAction()).performTextInput(
                "fecha;nombre;tipo;importe\n31/02/2025;Fondo;compra;50"
            )
            compose.onNodeWithText("Vista previa").performClick()
            compose.waitUntil(30_000) { org.robolectric.shadows.ShadowLooper.idleMainLooper(); !model.uiState.value.busy }
            assertEquals(null, model.uiState.value.message)
            compose.onNodeWithText("Confirmar importación").assertIsNotEnabled()
            restoration.emulateSavedInstanceStateRestore()
            compose.onNodeWithText("31/02/2025", substring = true).assertExists()
            compose.onNodeWithText("Confirmar importación").assertIsNotEnabled()
            compose.onNodeWithText("Revisar otros datos").performClick()
            compose.onNodeWithText("Vista previa").assertIsEnabled()
        } finally {
            db.close()
        }
    }

    @Test fun alGuardarDiceSiFaltaPorEnviar() {
        var unsent by mutableStateOf(true)
        val report = mapOf("añadidos" to 1, "filas" to emptyList<Registro>())
        compose.setContent {
            InvestmentImportContent(InvestmentReview(preview = report, saved = true), false, false, unsent, {}, {}, {}, {}, {}, {}, { _, _ -> })
        }
        compose.onNodeWithText("Falta por enviar", substring = true).assertExists()
        compose.runOnIdle { unsent = false }
        compose.onNodeWithText("Importación guardada").assertExists()
        compose.onNodeWithText("Falta por enviar", substring = true).assertDoesNotExist()
    }

    @Test fun sinConexionDiceElMotivo() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).allowMainThreadQueries().build()
        try {
            val sync = SyncRepository(db, settings.repository, LedgerRepository(db), { _, _ -> error("Sin red") })
            val import = PortfolioImport(db, sync.portfolioEditor, { throw SyncConnectionException("No se pudo conectar con Supabase") }) { error("Sin buscador") }
            val model = InvestmentImportModel(app, import, false, flowOf(false))
            model.text("fecha;nombre;tipo;importe\n01/02/2025;Fondo;compra;50")
            model.review()
            compose.waitUntil(30_000) { org.robolectric.shadows.ShadowLooper.idleMainLooper(); !model.uiState.value.busy }
            assertEquals(app.getString(com.mipatrimonio.app.R.string.cloud_offline), model.uiState.value.message)
            assertEquals(null, model.uiState.value.preview)
        } finally {
            db.close()
        }
    }

    @Test fun hayQueConfirmarTrasLeerElEfectoSobreLasCuentas() {
        var confirmed = false
        compose.setContent { ClearInvestmentsDialog(PortfolioEditor.ClearEffect(3, 2), { confirmed = true }, {}) }
        compose.onNodeWithText("cuentas: 3", substring = true).assertExists()
        compose.onNodeWithText("archivarán: 2", substring = true).assertExists()
        compose.onNodeWithText("saldo", substring = true).assertExists()
        assertEquals(false, confirmed)
        compose.onNodeWithText("Borrar mis inversiones").performClick()
        assertEquals(true, confirmed)
    }

    @Test fun traspasoEntreExtractosMantieneLaReferenciaYLaFechaDeCadaLote() {
        val report = mapOf("productosNuevos" to listOf(mapOf("id" to "a"), mapOf("id" to "b")))
        val choice = TransferChoice(report.sourceRef("b"), listOf(null, LocalDate.of(2025, 3, 10)))
        assertEquals("nuevo:2", choice.answer()["origen"])
        assertEquals(listOf("estimar", "2025-03-10"), choice.answer()["fechas"])
        assertEquals("p1", report.sourceRef("p1"))
    }
}
