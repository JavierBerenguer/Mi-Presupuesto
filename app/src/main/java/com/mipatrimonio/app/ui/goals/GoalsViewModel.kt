package com.mipatrimonio.app.ui.goals

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mipatrimonio.app.data.sync.Goals
import com.mipatrimonio.app.data.sync.LocalGoals
import com.mipatrimonio.app.domain.calc.motor.CandidatoReparto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal data class GoalsState(
    val goals: Goals? = null,
    /** Lo que se puede repartir; solo lo pide el editor del reparto. */
    val candidates: List<CandidatoReparto> = emptyList(),
    val loadFailed: Boolean = false,
    val saving: Boolean = false,
    /** Vacío si el fallo no tiene explicación para el usuario. */
    val error: String? = null,
    val saved: Boolean = false,
)

/** Los objetivos de quien usa solo la app: fondo de emergencia, reparto e hitos. */
internal class GoalsViewModel(
    private val goals: LocalGoals,
    candidates: suspend () -> List<CandidatoReparto> = { emptyList() },
) : ViewModel() {
    private val state = MutableStateFlow(GoalsState())
    val uiState: StateFlow<GoalsState> = state.asStateFlow()

    init {
        viewModelScope.launch {
            state.value = try {
                GoalsState(goals.load(), candidates())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                GoalsState(loadFailed = true)
            }
        }
    }

    fun save(action: suspend LocalGoals.() -> Unit) {
        if (state.value.saving || state.value.saved) return
        state.value = state.value.copy(saving = true, error = null)
        viewModelScope.launch {
            state.value = try {
                goals.action()
                state.value.copy(saving = false, saved = true)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (invalid: IllegalArgumentException) {
                state.value.copy(saving = false, error = invalid.message.orEmpty())
            } catch (_: Exception) {
                state.value.copy(saving = false, error = "")
            }
        }
    }
}
