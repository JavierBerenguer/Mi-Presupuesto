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
import com.mipatrimonio.app.data.sync.LOCAL_PROFILE
import com.mipatrimonio.app.domain.model.Currencies
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.first

private val Context.settingsStore by preferencesDataStore(name = "settings")

data class Settings(
    val baseCurrency: String,
    val darkMode: Boolean,
    val hideAmounts: Boolean = false,
    /** Composición: juntar en «Otros» lo que pesa menos del 1 %. */
    val groupSmallExposures: Boolean = false,
    val netWorthIncludeAccounts: Boolean = true,
    val movementsIncludedAccountIds: Set<String> = emptySet(),
    val movementsAllAccounts: Boolean = true,
    val movementsVisibleAllAccounts: Boolean = true,
    val movementsVisibleAccountIds: Set<String> = emptySet(),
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
    /** Si el móvil ya envió el redondeo de la tarjeta de sus cuentas: hasta entonces, el 0 de la nube no dice nada. */
    val syncRoundUpShared: Boolean = false,
    /** Puerta de T-139: apagada por defecto, ni se envían ni se reciben apuntes, transferencias, categorías y presupuestos. */
    val syncLedgerEnabled: Boolean = false,
    val pricesNoticeSeen: Boolean = false,
    val liteMode: Boolean = false,
) {
    /** El correo se guarda al iniciar sesión en Sincronización y se borra al cerrarla. */
    val localOnly: Boolean get() = syncProfileId == null && syncEmail == null
    val canEditPortfolio: Boolean get() = localOnly || !liteMode
    val investmentProfile: String? get() = if (localOnly) LOCAL_PROFILE else syncProfileId
    val signedIn: Boolean get() = syncEmail != null
}

class SettingsRepository(private val store: DataStore<Preferences>) {
    // Impide que aparezcan inversiones entre la comprobación previa y el inicio de sesión.
    internal val investmentModeLock = kotlinx.coroutines.sync.Mutex()

    constructor(context: Context) : this(context.applicationContext.settingsStore)

    private val baseCurrencyKey = stringPreferencesKey("base_currency")
    private val liteModeKey = booleanPreferencesKey("lite_mode")
    private val darkModeKey = booleanPreferencesKey("dark_mode")
    private val hideAmountsKey = booleanPreferencesKey("hide_amounts")
    private val pricesNoticeSeenKey = booleanPreferencesKey("prices_notice_seen")
    private val groupSmallExposuresKey = booleanPreferencesKey("group_small_exposures")
    private val includeAccountsKey = booleanPreferencesKey("net_worth_include_accounts")
    private val movementsIncludedAccountIdsKey = stringSetPreferencesKey("movements_included_account_ids")
    private val movementsAllAccountsKey = booleanPreferencesKey("movements_all_accounts")
    private val movementsVisibleAllAccountsKey = booleanPreferencesKey("movements_visible_all_accounts")
    private val movementsVisibleAccountIdsKey = stringSetPreferencesKey("movements_visible_account_ids")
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
    private val syncRoundUpSharedKey = booleanPreferencesKey("sync_round_up_shared")
    private val syncLedgerEnabledKey = booleanPreferencesKey("sync_ledger_enabled")

    /** Modo oscuro activado por defecto; divisa base EUR por defecto. */
    val settings: Flow<Settings> = store.data.map { p ->
        Settings(
            baseCurrency = p[baseCurrencyKey] ?: Currencies.EUR,
            liteMode = p[liteModeKey] ?: false,
            darkMode = p[darkModeKey] ?: true,
            hideAmounts = p[hideAmountsKey] ?: false,
            pricesNoticeSeen = p[pricesNoticeSeenKey] ?: false,
            groupSmallExposures = p[groupSmallExposuresKey] ?: false,
            netWorthIncludeAccounts = p[includeAccountsKey] ?: true,
            movementsIncludedAccountIds = p[movementsIncludedAccountIdsKey].orEmpty(),
            movementsAllAccounts = p[movementsAllAccountsKey] ?: true,
            movementsVisibleAllAccounts = p[movementsVisibleAllAccountsKey] ?: true,
            movementsVisibleAccountIds = p[movementsVisibleAccountIdsKey].orEmpty(),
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
            syncRoundUpShared = p[syncRoundUpSharedKey] ?: false,
            syncLedgerEnabled = p[syncLedgerEnabledKey] ?: false,
        )
    }

    suspend fun setBaseCurrency(code: String) {
        store.edit { it[baseCurrencyKey] = code }
    }

    suspend fun setLiteMode(enabled: Boolean) {
        store.edit { it[liteModeKey] = enabled }
    }

    suspend fun setDarkMode(enabled: Boolean) {
        store.edit { it[darkModeKey] = enabled }
    }

    suspend fun setHideAmounts(enabled: Boolean) {
        store.edit { it[hideAmountsKey] = enabled }
    }

    suspend fun markPricesNoticeSeen() {
        store.edit { it[pricesNoticeSeenKey] = true }
    }

    suspend fun setGroupSmallExposures(enabled: Boolean) {
        store.edit { it[groupSmallExposuresKey] = enabled }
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

    suspend fun setMovementsVisibleAccounts(allAccounts: Boolean, accountIds: Set<String>) {
        store.edit {
            it[movementsVisibleAllAccountsKey] = allAccounts
            it[movementsVisibleAccountIdsKey] = accountIds
        }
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
                it[syncRoundUpSharedKey] = false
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

    suspend fun setSyncLedgerEnabled(enabled: Boolean) {
        store.edit { it[syncLedgerEnabledKey] = enabled }
    }

    suspend fun setSyncAccountShareSupported(supported: Boolean) {
        store.edit { it[syncAccountShareSupportedKey] = supported }
    }

    suspend fun setSyncRoundUpShared(shared: Boolean) {
        store.edit { it[syncRoundUpSharedKey] = shared }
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
