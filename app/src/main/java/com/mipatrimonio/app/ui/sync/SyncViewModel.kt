package com.mipatrimonio.app.ui.sync

import com.mipatrimonio.app.R
import com.mipatrimonio.app.data.sync.CloudAccessException
import com.mipatrimonio.app.data.sync.DevicePrompt
import com.mipatrimonio.app.data.sync.SyncConnectionException
import com.mipatrimonio.app.data.sync.SyncSessionExpiredException
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mipatrimonio.app.data.db.SyncOutboxEntity
import com.mipatrimonio.app.data.db.SyncPerfilEntity
import com.mipatrimonio.app.data.repository.SettingsRepository
import com.mipatrimonio.app.data.sync.PortfolioReferenceException
import com.mipatrimonio.app.data.sync.LocalPortfolioOffer
import com.mipatrimonio.app.data.sync.PortfolioAccountsPendingException
import com.mipatrimonio.app.data.sync.LedgerProgress
import com.mipatrimonio.app.data.sync.SyncRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class SyncUiState(
    val loading: Boolean = true, val connected: Boolean = false, val email: String? = null,
    val projectUrl: String = "", val publishableKey: String = "", val profiles: List<SyncPerfilEntity> = emptyList(),
    val selectedProfileId: String? = null, val lastSyncAt: Long? = null, val pending: List<SyncOutboxEntity> = emptyList(),
    val prompt: DevicePrompt? = null, val errorResource: Int? = null, val encrypted: Boolean = false,
    val otherAccount: Boolean = false,
    val localPortfolio: LocalPortfolioOffer? = null,
    val busy: Boolean = false, val error: String? = null, val ledger: LedgerProgress = LedgerProgress(), val ledgerEnabled: Boolean = false,
)

internal fun SyncUiState.withLocalPortfolio(portfolio: LocalPortfolioOffer?) = copy(
    localPortfolio = portfolio?.takeIf {
        connected && prompt == null && !otherAccount && lastSyncAt != null &&
            !busy && errorResource == null && error == null && it.count > 0
    },
)

class SyncViewModel(private val repository: SyncRepository, settings: SettingsRepository) : ViewModel() {
    private val local = MutableStateFlow(SyncUiState())
    val uiState = combine(local, settings.settings, repository.perfiles, repository.outbox, repository.ledgerProgress) { own, config, profiles, outbox, ledger ->
        own.copy(loading = false, email = own.email ?: config.syncEmail, projectUrl = config.syncProjectUrl, publishableKey = config.syncPublishableKey,
            profiles = profiles, selectedProfileId = config.syncProfileId, lastSyncAt = config.syncLastSuccessAt, pending = outbox, ledger = ledger, ledgerEnabled = config.syncLedgerEnabled)
    }.combine(repository.localPortfolioOffer) { state, portfolio ->
        state.withLocalPortfolio(portfolio)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SyncUiState())

    init { refreshDevice() }

    fun refreshDevice() = runAction { updateDevice(true) }

    private suspend fun updateDevice(force: Boolean) {
        val client = repository.authenticatedClient()
        val prompt = client?.devicePrompt(force)
        val encrypted = prompt != null || client?.isEncrypted() == true
        local.value = local.value.copy(connected = client != null, prompt = prompt, encrypted = encrypted, otherAccount = false)
    }

    fun requestDevice() = runAction {
        repository.requestDevice(android.os.Build.MODEL)
        updateDevice(false)
    }

    fun acceptCloudRemoval() = runAction {
        repository.acceptCloudRemoval()
        updateDevice(false)
    }

    fun unlock(password: String) = runAction {
        repository.unlockDevice(password)
        updateDevice(false)
    }

    fun signIn(
        url: String,
        key: String,
        email: String,
        password: String,
    ) = runAction {
        val session = repository.signIn(url, key, email, password)
        local.value = local.value.copy(email = session.email)
        updateDevice(false)
    }

    fun uploadLocalPortfolio() = runAction(uploading = true) {
        if (!repository.uploadLocalPortfolio()) {
            local.value = local.value.copy(errorResource = R.string.sync_upload_account_changed)
        }
    }

    fun synchronize() = runAction { repository.synchronize(); updateDevice(false) }

    fun setLedgerEnabled(enabled: Boolean) = runAction {
        repository.setLedgerEnabled(enabled)
        if (enabled) repository.synchronize()
    }

    fun selectProfile(id: String) { viewModelScope.launch { repository.selectProfile(id) } }
    fun signOut() = runAction { repository.signOut(); local.value = SyncUiState() }
    fun clearError() { local.value = local.value.copy(error = null, errorResource = null) }

    private fun runAction(uploading: Boolean = false, block: suspend () -> Unit) {
        viewModelScope.launch {
            if (local.value.busy) return@launch
            local.value = local.value.copy(busy = true, error = null, errorResource = null)
            try {
                block()
            } catch (error: kotlin.coroutines.cancellation.CancellationException) {
                throw error
            } catch (_: SyncSessionExpiredException) {
                local.value = local.value.copy(connected = false, prompt = null, errorResource = R.string.cloud_session_expired)
            } catch (_: PortfolioReferenceException) {
                local.value = local.value.copy(connected = repository.hasSession(), errorResource = R.string.sync_upload_reference)
            } catch (_: PortfolioAccountsPendingException) {
                local.value = local.value.copy(errorResource = R.string.sync_upload_accounts)
            } catch (error: CloudAccessException) {
                if (error.reason == R.string.cloud_other_account) {
                    local.value = local.value.copy(otherAccount = true, encrypted = true, errorResource = error.reason)
                    return@launch
                }
                val prompt = try { repository.devicePrompt(false) } catch (_: Exception) { local.value.prompt }
                local.value = local.value.copy(connected = repository.hasSession(), prompt = prompt,
                    encrypted = prompt != null || local.value.encrypted,
                    errorResource = error.reason.takeUnless { prompt != null && it == R.string.cloud_locked })
            } catch (_: SyncConnectionException) {
                local.value = local.value.copy(connected = repository.hasSession(), errorResource = if (uploading) R.string.sync_upload_pending else R.string.cloud_offline)
            } catch (error: Exception) {
                local.value = if (uploading) local.value.copy(errorResource = R.string.sync_upload_pending)
                else if (local.value.encrypted || error !is IllegalArgumentException || error.message == null)
                    local.value.copy(errorResource = R.string.cloud_check_failed)
                else local.value.copy(error = error.message)
            } finally { local.value = local.value.copy(busy = false) }
        }
    }
}
