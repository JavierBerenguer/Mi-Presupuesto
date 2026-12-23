package com.mipatrimonio.app.ui.importer

import android.net.Uri
import com.mipatrimonio.app.R
import com.mipatrimonio.app.data.importer.NeverlessError
import com.mipatrimonio.app.data.importer.NeverlessException
import com.mipatrimonio.app.data.importer.NeverlessPlan
import com.mipatrimonio.app.data.importer.NeverlessPreview
import java.time.LocalDate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class NeverlessImportViewModelTest {
    private val csv = """
        Type,Date,Amount received,Asset received,Amount sent,Asset sent,Fee,Asset of the fee,Description,USD price of asset received,USD price of asset sent,ID
        Deposit,2026-01-21,54,EUR,,,,,,,,deposit-1
    """.trimIndent()
    private val plan = NeverlessPlan(
        emptyList(), 0, 0, mapOf(LocalDate.of(2026, 1, 21) to 5400L),
        0, 0, emptySet(), emptyList(), emptyMap(),
    )

    @Before fun setup() { Dispatchers.setMain(UnconfinedTestDispatcher()) }
    @After fun reset() { Dispatchers.resetMain() }

    @Test fun soloSaldosPermiteConfirmarUnaVezYPresentaElResultadoRevisado() = runTest {
        val finish = CompletableDeferred<Unit>()
        var saves = 0
        val updated = plan.copy(balances = emptyMap(), existingBalances = 1)
        val vm = NeverlessImportViewModel(
            read = { csv.toByteArray() },
            prepare = { NeverlessPreview(plan, "Neverless", it, "p", "a") },
            save = {
                saves++
                finish.await()
                updated
            },
        )
        vm.chooseFile(Uri.EMPTY)
        assertTrue(vm.uiState.first { !it.busy }.canConfirm)
        assertEquals(0, saves)
        vm.confirm()
        vm.confirm()
        finish.complete(Unit)
        val state = vm.uiState.first { !it.busy }
        assertEquals(1, saves)
        assertEquals(updated, state.result)
        assertFalse(state.canConfirm)
        assertNull(state.preview)
    }

    @Test fun alCambiarLosDatosDescartaLaVistaPrevia() = runTest {
        val vm = NeverlessImportViewModel(
            read = { csv.toByteArray() },
            prepare = { NeverlessPreview(plan, "Neverless", it, "p", "a") },
            save = { throw NeverlessException(NeverlessError.CHANGED) },
        )
        vm.chooseFile(Uri.EMPTY)
        assertTrue(vm.uiState.first { !it.busy }.canConfirm)
        vm.confirm()
        val state = vm.uiState.first { !it.busy }
        assertEquals(R.string.neverless_changed, state.error)
        assertFalse(state.canConfirm)
        assertNull(state.preview)
    }

    @Test fun datosIlegiblesDeLaNubeTienenUnMensajePropio() = runTest {
        val vm = NeverlessImportViewModel(
            read = { csv.toByteArray() },
            prepare = { throw NeverlessException(NeverlessError.INVALID) },
            save = { error("Guardado inesperado") },
        )
        vm.chooseFile(Uri.EMPTY)
        val state = vm.uiState.first { !it.busy }
        assertEquals(R.string.neverless_error_cloud_data, state.error)
        assertFalse(state.canConfirm)
    }

    @Test fun archivoInvalidoImpideLaConsulta() = runTest {
        val vm = NeverlessImportViewModel(
            read = { byteArrayOf(-1) },
            prepare = { error("Consulta inesperada") },
            save = { error("Guardado inesperado") },
        )
        vm.chooseFile(Uri.EMPTY)
        val state = vm.uiState.first { !it.busy }
        assertEquals(R.string.neverless_error_utf8, state.error)
        assertFalse(state.canConfirm)
    }
}
