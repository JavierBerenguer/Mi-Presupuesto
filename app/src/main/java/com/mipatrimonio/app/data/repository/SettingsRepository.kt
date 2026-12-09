package com.mipatrimonio.app.data.repository

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.mipatrimonio.app.domain.model.Currencies
import com.mipatrimonio.app.domain.calc.MovementsCalculationMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.first

private val Context.settingsStore by preferencesDataStore(name = "settings")

data class Settings(
    val baseCurrency: String,
    val darkMode: Boolean,
    val hideAmounts: Boolean = false,
    val netWorthIncludeAccounts: Boolean = true,
    val movementsIncludedAccountIds: Set<String> = emptySet(),
    val movementsAllAccounts: Boolean = true,
    val movementsCalculationMode: MovementsCalculationMode = MovementsCalculationMode.SALDO_ACTUAL,
    val movementsDailyBalance: Boolean = true,
    val movementsHideFuture: Boolean = false,
    val movementsIgnoreTransfers: Boolean = false,
    val tradeRepublicAccountId: String? = null,
    val categoryCatalogVersion: Int = 0,
    val pendingAutomationAlertsEnabled: Boolean = true,
    val syncProjectUrl: String = "",
    val syncPublishableKey: String = "",
    val syncProfileId: String? = null,
    val syncLastSuccessAt: Long? = null,
    val syncEmail: String? = null,
    val syncAccountHistorySupported: Boolean = false,
    val syncAccountShareSupported: Boolean = false,
)

class SettingsRepository(private val store: DataStore<Preferences>) {
    constructor(context: Context) : this(context.applicationContext.settingsStore)

    private val baseCurrencyKey = stringPreferencesKey("base_currency")
    private val darkModeKey = booleanPreferencesKey("dark_mode")
    private val hideAmountsKey = booleanPreferencesKey("hide_amounts")
    private val includeAccountsKey = booleanPreferencesKey("net_worth_include_accounts")
    private val movementsIncludedAccountIdsKey = stringSetPreferencesKey("movements_included_account_ids")
    private val movementsAllAccountsKey = booleanPreferencesKey("movements_all_accounts")
    private val movementsCalculationModeKey = stringPreferencesKey("movements_calculation_mode")
    private val movementsDailyBalanceKey = booleanPreferencesKey("movements_daily_balance")
    private val movementsHideFutureKey = booleanPreferencesKey("movements_hide_future")
    private val movementsIgnoreTransfersKey = booleanPreferencesKey("movements_ignore_transfers")
    private val tradeRepublicAccountIdKey = stringPreferencesKey("trade_republic_account_id")
    private val categoryCatalogVersionKey = intPreferencesKey("category_catalog_version")
    private val pendingAutomationAlertsEnabledKey = booleanPreferencesKey("pending_automation_alerts_enabled")
    private val syncProjectUrlKey = stringPreferencesKey("sync_project_url")
    private val syncPublishableKey = stringPreferencesKey("sync_publishable_key")
    private val syncProfileIdKey = stringPreferencesKey("sync_profile_id")
    private val syncLastSuccessAtKey = androidx.datastore.preferences.core.longPreferencesKey("sync_last_success_at")
    private val syncEmailKey = stringPreferencesKey("sync_email")
    private val syncAccountHistorySupportedKey = booleanPreferencesKey("sync_account_history_supported")
    private val syncAccountShareSupportedKey = booleanPreferencesKey("sync_account_share_supported")

    /** Modo oscuro activado por defecto; divisa base EUR por defecto. */
    val settings: Flow<Settings> = store.data.map { p ->
        Settings(
            baseCurrency = p[baseCurrencyKey] ?: Currencies.EUR,
            darkMode = p[darkModeKey] ?: true,
            hideAmounts = p[hideAmountsKey] ?: false,
            netWorthIncludeAccounts = p[includeAccountsKey] ?: true,
            movementsIncludedAccountIds = p[movementsIncludedAccountIdsKey].orEmpty(),
            movementsAllAccounts = p[movementsAllAccountsKey] ?: true,
            movementsCalculationMode = p[movementsCalculationModeKey]
                ?.let { stored -> MovementsCalculationMode.entries.firstOrNull { it.name == stored } }
                ?: MovementsCalculationMode.SALDO_ACTUAL,
            movementsDailyBalance = p[movementsDailyBalanceKey] ?: true,
            movementsHideFuture = p[movementsHideFutureKey] ?: false,
            movementsIgnoreTransfers = p[movementsIgnoreTransfersKey] ?: false,
            tradeRepublicAccountId = p[tradeRepublicAccountIdKey]?.takeIf(String::isNotBlank),
            categoryCatalogVersion = p[categoryCatalogVersionKey] ?: 0,
            pendingAutomationAlertsEnabled = p[pendingAutomationAlertsEnabledKey] ?: true,
            syncProjectUrl = p[syncProjectUrlKey].orEmpty(),
            syncPublishableKey = p[syncPublishableKey].orEmpty(),
            syncProfileId = p[syncProfileIdKey]?.takeIf(String::isNotBlank),
            syncLastSuccessAt = p[syncLastSuccessAtKey],
            syncEmail = p[syncEmailKey]?.takeIf(String::isNotBlank),
            syncAccountHistorySupported = p[syncAccountHistorySupportedKey] ?: false,
            syncAccountShareSupported = p[syncAccountShareSupportedKey] ?: false,
        )
    }

    suspend fun setBaseCurrency(code: String) {
        store.edit { it[baseCurrencyKey] = code }
    }

    suspend fun setDarkMode(enabled: Boolean) {
        store.edit { it[darkModeKey] = enabled }
    }

    suspend fun setHideAmounts(enabled: Boolean) {
        store.edit { it[hideAmountsKey] = enabled }
    }

    suspend fun setNetWorthIncludes(accounts: Boolean) {
        store.edit { it[includeAccountsKey] = accounts }
    }

    suspend fun setMovementsIncludedAccountIds(accountIds: Set<String>) {
        store.edit { it[movementsIncludedAccountIdsKey] = accountIds }
    }

    suspend fun setMovementsAllAccounts(enabled: Boolean) {
        store.edit { it[movementsAllAccountsKey] = enabled }
    }

    suspend fun setMovementsCalculationMode(mode: MovementsCalculationMode) {
        store.edit { it[movementsCalculationModeKey] = mode.name }
    }

    suspend fun setMovementsDailyBalance(enabled: Boolean) {
        store.edit { it[movementsDailyBalanceKey] = enabled }
    }

    suspend fun setMovementsHideFuture(enabled: Boolean) {
        store.edit { it[movementsHideFutureKey] = enabled }
    }

    suspend fun setMovementsIgnoreTransfers(enabled: Boolean) {
        store.edit { it[movementsIgnoreTransfersKey] = enabled }
    }

    suspend fun setTradeRepublicAccount(accountId: String) {
        store.edit { it[tradeRepublicAccountIdKey] = accountId }
    }

    suspend fun setCategoryCatalogVersion(version: Int) {
        store.edit { it[categoryCatalogVersionKey] = version }
    }

    suspend fun setPendingAutomationAlertsEnabled(enabled: Boolean) {
        store.edit { it[pendingAutomationAlertsEnabledKey] = enabled }
    }

    suspend fun setSyncConfiguration(projectUrl: String, publishableKey: String) {
        store.edit {
            val normalizedUrl = projectUrl.trim()
            if (it[syncProjectUrlKey].orEmpty() != normalizedUrl) {
                it[syncAccountHistorySupportedKey] = false
                it[syncAccountShareSupportedKey] = false
            }
            it[syncProjectUrlKey] = normalizedUrl
            it[syncPublishableKey] = publishableKey.trim()
        }
    }

    suspend fun setSyncProfile(profileId: String?) {
        store.edit { it[syncProfileIdKey] = profileId.orEmpty() }
    }

    suspend fun setSyncLastSuccessAt(value: Long) { store.edit { it[syncLastSuccessAtKey] = value } }

    suspend fun setSyncEmail(value: String?) { store.edit { it[syncEmailKey] = value.orEmpty() } }

    suspend fun setSyncAccountHistorySupported(supported: Boolean) {
        store.edit { it[syncAccountHistorySupportedKey] = supported }
    }

    suspend fun setSyncAccountShareSupported(supported: Boolean) {
        store.edit { it[syncAccountShareSupportedKey] = supported }
    }

    suspend fun exportForBackup(): Map<String, Any?> {
        val value = settings.first()
        return linkedMapOf(
            "base_currency" to value.baseCurrency,
            "dark_mode" to value.darkMode,
            "hide_amounts" to value.hideAmounts,
            "net_worth_include_accounts" to value.netWorthIncludeAccounts,
            "movements_included_account_ids" to value.movementsIncludedAccountIds.sorted(),
            "movements_all_accounts" to value.movementsAllAccounts,
            "movements_calculation_mode" to value.movementsCalculationMode.name,
            "movements_daily_balance" to value.movementsDailyBalance,
            "movements_hide_future" to value.movementsHideFuture,
            "movements_ignore_transfers" to value.movementsIgnoreTransfers,
            "trade_republic_account_id" to value.tradeRepublicAccountId,
            "category_catalog_version" to value.categoryCatalogVersion,
            "pending_automation_alerts_enabled" to value.pendingAutomationAlertsEnabled,
        ).filterValues { it != null }
    }

    suspend fun applyBackup(values: Map<String, Any?>) {
        store.edit { preferences ->
            (values["base_currency"] as? String)?.let { preferences[baseCurrencyKey] = it }
            (values["dark_mode"] as? Boolean)?.let { preferences[darkModeKey] = it }
            (values["hide_amounts"] as? Boolean)?.let { preferences[hideAmountsKey] = it }
            (values["net_worth_include_accounts"] as? Boolean)?.let { preferences[includeAccountsKey] = it }
            @Suppress("UNCHECKED_CAST")
            (values["movements_included_account_ids"] as? Collection<String>)?.let {
                preferences[movementsIncludedAccountIdsKey] = it.toSet()
            }
            (values["movements_all_accounts"] as? Boolean)?.let { preferences[movementsAllAccountsKey] = it }
            (values["movements_calculation_mode"] as? String)?.let { preferences[movementsCalculationModeKey] = it }
            (values["movements_daily_balance"] as? Boolean)?.let { preferences[movementsDailyBalanceKey] = it }
            (values["movements_hide_future"] as? Boolean)?.let { preferences[movementsHideFutureKey] = it }
            (values["movements_ignore_transfers"] as? Boolean)?.let { preferences[movementsIgnoreTransfersKey] = it }
            if (values.containsKey("trade_republic_account_id")) {
                preferences[tradeRepublicAccountIdKey] = (values["trade_republic_account_id"] as? String).orEmpty()
            }
            preferences[categoryCatalogVersionKey] =
                (values["category_catalog_version"] as? Number)?.toInt() ?: 0
            (values["pending_automation_alerts_enabled"] as? Boolean)?.let {
                preferences[pendingAutomationAlertsEnabledKey] = it
            }
        }
    }
}
