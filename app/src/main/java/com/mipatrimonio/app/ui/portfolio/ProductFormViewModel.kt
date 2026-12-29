package com.mipatrimonio.app.ui.portfolio

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mipatrimonio.app.AppContainer
import com.mipatrimonio.app.data.prices.ProductCandidate
import com.mipatrimonio.app.data.prices.ProductSearchResult
import com.mipatrimonio.app.data.sync.LocalProduct
import com.mipatrimonio.app.data.sync.toLocalProduct
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

internal data class ProductFormState(
    val loading: Boolean = false,
    val loadFailed: Boolean = false,
    val product: LocalProduct? = null,
    val brokers: List<String> = emptyList(),
    val classes: List<String> = emptyList(),
    val hideAmounts: Boolean = false,
    val query: String = "",
    val searching: Boolean = false,
    val result: ProductSearchResult? = null,
    val saving: Boolean = false,
    val error: String? = null,
    val saveFailed: Boolean = false,
    val savedId: String? = null,
) {
    val needsValuation: Boolean get() = product?.fuente == "manual" && product.tipo != "private_equity"
}

class ProductFormViewModel internal constructor(
    private val id: String?,
    load: suspend () -> ProductFormState,
    private val searchProducts: suspend (String) -> ProductSearchResult,
    private val saveProduct: suspend (String?, LocalProduct) -> String,
    private val refreshPrices: () -> Unit,
) : ViewModel() {
    internal constructor(id: String?, container: AppContainer) : this(
        id,
        load = {
            val settings = container.settings.settings.first()
            check(settings.canEditPortfolio && id?.startsWith("cuenta_app:") != true)
            val products = container.sync.productos.first()
            val accounts = container.ledger.accounts.first()
            ProductFormState(
                product = id?.let { key -> products.first { it.id == key }.toLocalProduct() },
                brokers = accounts.filterNot { it.archived }.mapNotNull { it.institution }
                    .filter(String::isNotBlank).distinct().sorted(),
                classes = products.mapNotNull { it.clase }.filter(String::isNotBlank).distinct().sorted(),
                hideAmounts = settings.hideAmounts,
            )
        },
        searchProducts = container.productSearch::search,
        saveProduct = container.sync.localInvestments::saveProduct,
        refreshPrices = {
            container.scope.launch {
                try {
                    container.sync.refreshPortfolio(container.prices)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // El producto ya está guardado. Se puede volver a actualizar desde Inversiones.
                }
            }
        },
    )

    private val state = MutableStateFlow(ProductFormState(loading = true))
    internal val uiState = state.asStateFlow()
    private var searchJob: Job? = null

    init {
        viewModelScope.launch {
            state.value = try {
                load()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                ProductFormState(loadFailed = true)
            }
        }
    }

    fun query(text: String) {
        searchJob?.cancel()
        state.value = state.value.copy(query = text, searching = false, result = null)
    }

    fun search() {
        val query = state.value.query.trim()
        if (query.isBlank() || state.value.searching) return
        state.value = state.value.copy(searching = true, result = null)
        searchJob = viewModelScope.launch {
            val result = try {
                searchProducts(query)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                ProductSearchResult(emptyList(), offline = true)
            }
            if (state.value.searching && state.value.query.trim() == query) {
                state.value = state.value.copy(searching = false, result = result)
            }
        }
    }

    fun select(candidate: ProductCandidate?) {
        searchJob?.cancel()
        update(candidate?.toLocalProduct() ?: LocalProduct("", "otro"))
    }

    fun update(input: LocalProduct) {
        if (state.value.saving) return
        val source = if (input.tipo == "private_equity") "manual" else input.fuente
        val product = if (source == "manual" && state.value.product?.fuente != "manual") {
            input.copy(fuente = source, moneda = "EUR")
        } else input.copy(fuente = source)
        state.value = state.value.copy(
            searching = false, product = product, error = null, saveFailed = false,
        )
    }

    fun save() {
        val form = state.value
        val product = form.product ?: return
        if (form.saving || form.savedId != null) return
        state.value = form.copy(saving = true, error = null, saveFailed = false)
        viewModelScope.launch {
            val saved = try {
                saveProduct(id, product)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (invalid: IllegalArgumentException) {
                state.value = form.copy(error = invalid.message, saveFailed = invalid.message.isNullOrBlank())
                return@launch
            } catch (_: Exception) {
                state.value = form.copy(saveFailed = true)
                return@launch
            }
            state.value = form.copy(savedId = saved)
            if (product.fuente != "manual") refreshPrices()
        }
    }
}
