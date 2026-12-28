package com.mipatrimonio.app.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mipatrimonio.app.data.repository.SettingsRepository
import com.mipatrimonio.app.data.prices.DataProvider
import com.mipatrimonio.app.data.prices.PriceProviderRepository
import com.mipatrimonio.app.data.prices.ProviderError
import com.mipatrimonio.app.data.prices.ProviderSettingsException
import com.mipatrimonio.app.data.prices.ProviderStatus
import com.mipatrimonio.app.data.prices.ProvidersState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Lo que se ve de un proveedor: de la clave, solo si la hay. */
data class ProviderRow(val provider: DataProvider, val active: Boolean, val hasKey: Boolean, val status: ProviderStatus?)

data class PriceProvidersUiState(
    val main: List<ProviderRow> = emptyList(),
    val reserves: List<ProviderRow> = emptyList(),
    val addable: List<DataProvider> = emptyList(),
    val screen: ProviderScreenState = ProviderScreenState(),
)

data class ProviderScreenState(
    val loading: Boolean = true, val busy: DataProvider? = null, val error: ProviderError? = null,
    /** Proveedores entre los que se está poniendo una clave; vacío, sin diálogo. */
    val keyDialog: List<DataProvider> = emptyList(),
)

internal fun buildPriceProvidersState(data: ProvidersState, screen: ProviderScreenState): PriceProvidersUiState {
    val settings = data.settings
    fun row(provider: DataProvider) =
        ProviderRow(provider, settings[provider].active, settings[provider].secret != null, data.statuses[provider])
    return PriceProvidersUiState(
        main = DataProvider.entries.filter { !it.reserve }.map(::row),
        reserves = settings.reserves().filter(settings::available).map(::row),
        addable = DataProvider.entries.filterNot(settings::available),
        screen = screen,
    )
}

class PriceProvidersViewModel(
    private val repository: PriceProviderRepository,
    private val settings: SettingsRepository,
) : ViewModel() {
    val preferences = settings.settings

    fun acknowledgeNotice() {
        viewModelScope.launch { settings.markPricesNoticeSeen() }
    }

    private val screen = MutableStateFlow(ProviderScreenState())
    val uiState: StateFlow<PriceProvidersUiState> = combine(repository.state, screen, ::buildPriceProvidersState)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PriceProvidersUiState())

    init {
        viewModelScope.launch {
            repository.restore()
            screen.update { it.copy(loading = false) }
            repository.load()
        }
    }

    fun setActive(provider: DataProvider, active: Boolean) = run(provider) { repository.setActive(provider, active) }
    fun test(provider: DataProvider) = run(provider) { repository.test(provider) }
    fun removeKey(provider: DataProvider) = run(provider) { repository.removeKey(provider) }

    fun move(provider: DataProvider, step: Int) {
        val order = uiState.value.reserves.map { it.provider }.toMutableList()
        val from = order.indexOf(provider)
        val to = from + step
        if (from < 0 || to !in order.indices) return
        order[from] = order[to].also { order[to] = order[from] }
        run(provider) { repository.setOrder(order) }
    }

    fun openKeyDialog(providers: List<DataProvider>) =
        screen.update { it.copy(keyDialog = providers, error = null) }
    fun closeKeyDialog() = screen.update { it.copy(keyDialog = emptyList(), error = null) }

    fun saveKey(provider: DataProvider, key: String) = run(provider) {
        repository.setKey(provider, key)
        screen.update { it.copy(keyDialog = emptyList()) }
    }

    private fun run(provider: DataProvider, action: suspend () -> Unit) {
        if (screen.value.busy != null) return
        screen.update { it.copy(busy = provider, error = null) }
        viewModelScope.launch {
            try { action() } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: ProviderSettingsException) {
                screen.update { it.copy(error = error.error) }
            } catch (_: Exception) {
                screen.update { it.copy(error = ProviderError.REJECTED) }
            } finally { screen.update { it.copy(busy = null) } }
        }
    }
}
