package com.mipatrimonio.app.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.data.repository.NotificationRepository
import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.notifications.AuthorizationRule
import com.mipatrimonio.app.domain.notifications.AutoConfirmMode
import com.mipatrimonio.app.domain.notifications.NotificationAccountMapping
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class NotificationSettingsUiState(
    val isLoading: Boolean = true,
    val rules: List<AuthorizationRule> = emptyList(),
    val activeAccounts: List<Account> = emptyList(),
    val mappings: List<NotificationAccountMapping> = emptyList(),
    val errorMessage: String? = null,
    val signedIn: Boolean = false,
)

class NotificationSettingsViewModel(
    private val notifications: NotificationRepository,
    ledger: LedgerRepository,
    signedIn: Flow<Boolean> = flowOf(false),
) : ViewModel() {
    private val errorMessage = MutableStateFlow<String?>(null)

    val uiState: StateFlow<NotificationSettingsUiState> = combine(
        notifications.authorizationRules,
        notifications.accountMappings,
        ledger.accounts,
        errorMessage,
        signedIn,
    ) { rules, mappings, accounts, error, session ->
        NotificationSettingsUiState(
            isLoading = false,
            rules = rules,
            activeAccounts = accounts.filter { !it.archived && it.useInApp },
            mappings = mappings,
            errorMessage = error,
            signedIn = session,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = NotificationSettingsUiState(),
    )

    fun setAuthorized(packageName: String, authorized: Boolean) {
        viewModelScope.launch {
            runCatching { notifications.updateAuthorized(packageName, authorized) }
                .onSuccess { errorMessage.value = null }
                .onFailure { errorMessage.value = it.message }
        }
    }

    fun setAccount(packageName: String, accountId: String?) {
        viewModelScope.launch {
            runCatching { notifications.updateAccount(packageName, accountId) }
                .onSuccess { errorMessage.value = null }
                .onFailure { errorMessage.value = it.message }
        }
    }

    fun setAutoConfirmMode(packageName: String, mode: AutoConfirmMode) {
        viewModelScope.launch {
            runCatching { notifications.updateAutoConfirmMode(packageName, mode) }
                .onSuccess { errorMessage.value = null }
                .onFailure { errorMessage.value = it.message }
        }
    }

    fun setMultiAccount(packageName: String, enabled: Boolean) {
        viewModelScope.launch {
            runCatching { notifications.updateMultiAccount(packageName, enabled) }
                .onSuccess { errorMessage.value = null }
                .onFailure { errorMessage.value = it.message }
        }
    }

    fun addAccountMapping(packageName: String, keyText: String, accountId: String) {
        viewModelScope.launch {
            runCatching { notifications.addAccountMapping(packageName, keyText, accountId) }
                .onSuccess { errorMessage.value = null }
                .onFailure { errorMessage.value = it.message }
        }
    }

    fun removeAccountMapping(packageName: String, id: String) {
        viewModelScope.launch {
            runCatching { notifications.removeAccountMapping(packageName, id) }
                .onSuccess { errorMessage.value = null }
                .onFailure { errorMessage.value = it.message }
        }
    }
}
