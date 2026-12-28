package com.mipatrimonio.app.data.prices

import com.mipatrimonio.app.data.sync.CloudAccessException
import com.mipatrimonio.app.data.sync.SyncAuthClient
import com.mipatrimonio.app.data.sync.SyncConnectionException
import com.mipatrimonio.app.data.sync.SyncHttpRequest
import com.mipatrimonio.app.data.sync.SyncSessionExpiredException
import com.mipatrimonio.app.data.sync.TextStore
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

enum class ProviderError { SESSION, CONNECTION, CHANGED_ELSEWHERE, REJECTED, INVALID_KEY }
class ProviderSettingsException(val error: ProviderError) : Exception("No se pudieron guardar los proveedores: $error")

/** Sin fallo, funciona; lo que no se ha comprobado no tiene estado. */
data class ProviderStatus(val failure: ProviderFailure?)
data class ProvidersState(
    val settings: ProviderSettings = ProviderSettings(),
    val statuses: Map<DataProvider, ProviderStatus> = emptyMap(),
)

/** Ajustes de `proveedores_datos`, que comparte la web: gana la edición más reciente. */
class PriceProviderRepository(
    private val authProvider: suspend () -> SyncAuthClient?,
    /** Cifrado: lleva las claves. */
    private val store: TextStore,
    private val reserves: ReservePrices,
    private val market: MarketHttp = RestrictedMarketHttp(),
    internal val localOnly: suspend () -> Boolean = { false },
    private val now: () -> Instant = Instant::now,
) {
    private val mutex = Mutex()   // lecturas y cambios en la nube, de uno en uno
    private val lock = Any()      // lo guardado en el móvil; con él nunca se espera a la red
    private var generation = 0
    private var restored = false
    private val mutableState = MutableStateFlow(ProvidersState())
    val state: StateFlow<ProvidersState> = mutableState.asStateFlow()

    /** Los últimos ajustes conocidos, sin salir a la red. */
    suspend fun restore() = withContext(Dispatchers.IO) { readStored() }

    /** Sin conexión, sin sesión o sin la tabla valen los últimos conocidos y, si no hay, los de fábrica. */
    suspend fun load(): ProviderSettings = mutex.withLock { read() }

    private suspend fun read(): ProviderSettings {
        restore()
        if (localOnly()) return state.value.settings
        val started = currentGeneration()
        try {
            val client = authProvider()
            val response = client?.authorized(SyncHttpRequest("GET", "$TABLE?select=proveedor,activo,clave,orden&deleted_at=is.null"))
            if (response != null && response.status in 200..299) accept(ProviderSettings.fromJson(response.body), started)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) { /* sigue lo último conocido */ }
        return state.value.settings
    }

    private fun currentGeneration() = synchronized(lock) { generation }

    private fun readStored() = synchronized(lock) {
        if (restored) return@synchronized
        restored = true
        runCatching { store.read()?.let(ProviderSettings::fromJson) }.getOrNull()?.let(::apply)
    }

    private fun apply(settings: ProviderSettings) = mutableState.update { it.copy(settings = settings) }

    /** Lo pedido antes de cerrar sesión se descarta: es de la cuenta que se fue. */
    private fun accept(settings: ProviderSettings, started: Int) = synchronized(lock) {
        if (started != generation) return@synchronized
        apply(settings)
        runCatching { store.write(settings.toJson()) }
    }

    fun report(provider: DataProvider, failure: ProviderFailure?) =
        mutableState.update { it.copy(statuses = it.statuses + (provider to ProviderStatus(failure))) }

    suspend fun setActive(provider: DataProvider, active: Boolean) =
        save { mapOf(provider to it[provider].copy(active = active)) }

    suspend fun setOrder(providers: List<DataProvider>) =
        save { settings -> providers.withIndex().associate { (index, provider) -> provider to settings[provider].copy(order = index) } }

    /** Comprueba la clave antes de guardarla; si no se puede comprobar ahora, la guarda igual. */
    suspend fun setKey(provider: DataProvider, text: String) {
        val secret = ProviderSecret(text.trim())
        if (provider.key == ProviderKey.NONE || !KEY.matches(secret.value)) throw ProviderSettingsException(ProviderError.INVALID_KEY)
        val local = localOnly()
        if (!local && authProvider() == null) throw ProviderSettingsException(ProviderError.SESSION)
        val failure = check(provider, secret)
        if (failure == ProviderFailure.KEY) throw ProviderSettingsException(ProviderError.INVALID_KEY)
        save(withKey = true, expectedLocal = local) { mapOf(provider to it[provider].copy(active = true, secret = secret)) }
        report(provider, failure)
    }

    suspend fun removeKey(provider: DataProvider) {
        save(withKey = true) { settings ->
            val active = provider.key != ProviderKey.REQUIRED && settings[provider].active
            mapOf(provider to settings[provider].copy(active = active, secret = null))
        }
        mutableState.update { it.copy(statuses = it.statuses - provider) }
    }

    suspend fun test(provider: DataProvider) = report(provider, check(provider, state.value.settings[provider].secret))

    private suspend fun check(provider: DataProvider, secret: ProviderSecret?): ProviderFailure? = try {
        val instant = now()
        val reserve = ReserveSource.of(provider)
        if (reserve != null) reserves.test(reserve, secret, instant.atZone(ZoneOffset.UTC).toLocalDate())
        else PriceSource.entries.first { it.provider == provider }.let { market.series(it, TEST_CODES.getValue(it), instant, TEST_DAYS, secret) }
        null
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: ProviderException) { error.failure } catch (_: Exception) { ProviderFailure.NETWORK }

    private suspend fun save(
        withKey: Boolean = false, expectedLocal: Boolean? = null,
        changes: (ProviderSettings) -> Map<DataProvider, ProviderSetting>,
    ) = mutex.withLock {
        val started = currentGeneration()
        val local = localOnly()
        if (expectedLocal != null && local != expectedLocal) throw ProviderSettingsException(ProviderError.SESSION)
        if (local) {
            restore()
            val current = state.value.settings
            val updated = current.with(changes(current))
            withContext(Dispatchers.IO) {
                if (!localOnly()) throw ProviderSettingsException(ProviderError.SESSION)
                synchronized(lock) {
                    if (generation != started) throw ProviderSettingsException(ProviderError.SESSION)
                    try {
                        store.write(updated.toJson())
                    } catch (_: Exception) {
                        throw ProviderSettingsException(ProviderError.REJECTED)
                    }
                    apply(updated)
                }
            }
            return@withLock
        }
        val client = authProvider() ?: throw ProviderSettingsException(ProviderError.SESSION)
        val changed = changes(read())   // lo que no cambia se envía como esté ahora, también si lo tocó la web
        val timestamp = now().atOffset(ZoneOffset.UTC).toString()
        val rows = changed.map { (provider, setting) ->
            JSONObject().put("proveedor", provider.id).put("activo", setting.active).put("orden", setting.order)
                .put("deleted_at", JSONObject.NULL).put("editado_en", timestamp).put("editado_por", "movil")
                .also { if (withKey) it.put("clave", setting.secret?.value ?: JSONObject.NULL) }
        }
        val response = try {
            client.authorized(SyncHttpRequest(
                "POST", "$TABLE?on_conflict=user_id,proveedor&select=proveedor", body = JSONArray(rows).toString(),
                headers = mapOf("Prefer" to "resolution=merge-duplicates,return=representation"),
            ))
        } catch (_: SyncConnectionException) {
            throw ProviderSettingsException(ProviderError.CONNECTION)
        } catch (_: SyncSessionExpiredException) { throw ProviderSettingsException(ProviderError.SESSION) }
        catch (_: CloudAccessException) { throw ProviderSettingsException(ProviderError.SESSION) }
        if (response.status >= 500) throw ProviderSettingsException(ProviderError.CONNECTION)
        if (response.status !in 200..299) throw ProviderSettingsException(ProviderError.REJECTED)
        val saved = runCatching { JSONArray(response.body).length() }.getOrDefault(0)
        if (saved != rows.size) {   // la base descarta en silencio lo más antiguo
            read()
            throw ProviderSettingsException(ProviderError.CHANGED_ELSEWHERE)
        }
        accept(state.value.settings.with(changed), started)
    }

    /** Al cerrar sesión no queda ninguna clave en el móvil. No espera a la red. */
    fun clear() {
        synchronized(lock) {
            generation++
            restored = true
            runCatching { store.clear() }
            mutableState.value = ProvidersState()
        }
        runCatching { reserves.clear() }
    }

    private companion object {
        const val TABLE = "/rest/v1/proveedores_datos"
        const val TEST_DAYS = 7L
        val KEY = Regex("[\\x21-\\x7e]{8,200}")
        val TEST_CODES = mapOf(PriceSource.YAHOO to "AAPL", PriceSource.MORNINGSTAR to "F0GBR052TN", PriceSource.COINGECKO to "bitcoin")
    }
}
