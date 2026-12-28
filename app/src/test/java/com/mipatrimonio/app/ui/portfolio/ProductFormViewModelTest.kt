package com.mipatrimonio.app.ui.portfolio

import com.mipatrimonio.app.data.prices.ProductCandidate
import com.mipatrimonio.app.data.prices.ProductSearchResult
import com.mipatrimonio.app.data.sync.LocalProduct
import com.mipatrimonio.app.data.sync.toLocalProduct
import java.math.BigDecimal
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ProductFormViewModelTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private val candidate = ProductCandidate(
        "yahoo", "XYZ.MC", "Empresa", "accion", "XYZ", null, "Madrid",
        "EUR", BigDecimal("10.50"), LocalDate.of(2026, 12, 14),
    )
    private var refreshes = 0
    private var saved: Pair<String?, LocalProduct>? = null

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private fun form(
        product: LocalProduct? = null,
        search: suspend (String) -> ProductSearchResult = { ProductSearchResult(emptyList(), false) },
    ) = ProductFormViewModel(
        id = product?.let { "existing" },
        load = { ProductFormState(product = product, hideAmounts = true) },
        searchProducts = search,
        saveProduct = { id, input ->
            require(input.nombre.isNotBlank()) { "Falta el nombre" }
            saved = id to input
            id ?: "new"
        },
        refreshPrices = { refreshes++ },
    )

    @Test fun buscaSeleccionaYActualizaPrecio() = runTest {
        val response = CompletableDeferred<ProductSearchResult>()
        val vm = form { response.await() }
        vm.uiState.first { !it.loading }
        vm.query("XYZ")
        vm.search()
        assertTrue(vm.uiState.first { it.searching }.hideAmounts)
        response.complete(ProductSearchResult(listOf(candidate), false))
        val found = vm.uiState.first { it.result != null }
        vm.select(found.result?.products?.single())
        assertEquals(candidate.toLocalProduct(), vm.uiState.first { it.product != null }.product)
        vm.save()
        assertFalse(vm.uiState.first { it.savedId == "new" }.needsValuation)
        assertEquals(1, refreshes)
    }

    @Test fun distingueSinConexionDeSinResultados() = runTest {
        val vm = form { ProductSearchResult(emptyList(), offline = it == "A") }
        vm.uiState.first { !it.loading }
        vm.query("A")
        vm.search()
        assertTrue(vm.uiState.first { it.result != null }.result?.offline == true)
        vm.query("B")
        vm.search()
        assertTrue(vm.uiState.first { it.result != null }.result?.offline == false)
    }

    @Test fun conservaElFormularioTrasErrorYAbreValorManual() = runTest {
        val vm = form()
        vm.uiState.first { !it.loading }
        vm.select(null)
        val draft = requireNotNull(vm.uiState.first { it.product != null }.product).copy(tipo = "inmueble", clase = "Vivienda")
        vm.update(draft)
        vm.save()
        assertEquals(draft, vm.uiState.first { it.error == "Falta el nombre" }.product)
        vm.update(draft.copy(nombre = "Piso"))
        vm.save()
        assertTrue(vm.uiState.first { it.savedId == "new" }.needsValuation)
        assertEquals(0, refreshes)
    }

    @Test fun privateEquitySiempreManualYAbreOperacion() = runTest {
        val vm = form()
        vm.uiState.first { !it.loading }
        vm.update(candidate.toLocalProduct().copy(tipo = "private_equity"))
        vm.save()
        val state = vm.uiState.first { it.savedId == "new" }
        assertEquals("manual", state.product?.fuente)
        assertFalse(state.needsValuation)
        assertEquals(0, refreshes)
    }

    @Test fun editarConservaLosDatosNoVisibles() = runTest {
        val original = candidate.toLocalProduct().copy(
            ter = BigDecimal("0.12"), riesgo = 2, gestora = "Gestora", respaldo = "ABC", respaldoMoneda = "USD",
        )
        val vm = form(original)
        val draft = requireNotNull(vm.uiState.first { !it.loading }.product)
        vm.update(draft.copy(nombre = "Otro nombre", identificador = null))
        vm.save()
        vm.uiState.first { it.savedId == "existing" }
        assertEquals("existing" to original.copy(nombre = "Otro nombre", identificador = null), saved)
        assertEquals(1, refreshes)
    }

    @Test fun elPrecioDelBuscadorSeEnsenaRedondeado() {
        assertEquals("132.33", shownPrice(java.math.BigDecimal("132.33000183")).toPlainString())
        assertEquals("97543.21", shownPrice(java.math.BigDecimal("97543.2149")).toPlainString())
        assertEquals("0.00001235", shownPrice(java.math.BigDecimal("0.0000123456")).toPlainString())
    }
}
