package com.mipatrimonio.app.ui.navigation

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import com.mipatrimonio.app.R
import com.mipatrimonio.app.data.repository.SettingsRepository
import com.mipatrimonio.app.data.sync.SyncRepository
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first

internal data class MenuSyncStatus(@StringRes val message: Int, val arguments: List<String> = emptyList())

private val syncTimeFormat = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
private val syncDateFormat = DateTimeFormatter.ofPattern("dd/MM/uuuu", Locale.ROOT)

internal fun menuSyncStatus(
    hasSession: Boolean,
    lastSuccessAt: Long?,
    clock: Clock,
    zone: ZoneId,
): MenuSyncStatus? {
    if (!hasSession) return null
    if (lastSuccessAt == null) return MenuSyncStatus(R.string.menu_sync_never)

    val today = clock.instant().atZone(zone).toLocalDate()
    val lastSync = Instant.ofEpochMilli(lastSuccessAt).atZone(zone)
    val time = lastSync.format(syncTimeFormat)
    return when (lastSync.toLocalDate()) {
        today -> MenuSyncStatus(R.string.menu_sync_today, listOf(time))
        today.minusDays(1) -> MenuSyncStatus(R.string.menu_sync_yesterday, listOf(time))
        else -> MenuSyncStatus(R.string.menu_sync_date, listOf(lastSync.format(syncDateFormat), time))
    }
}

internal class MenuSyncViewModel(
    private val sync: SyncRepository,
    private val settings: SettingsRepository,
) : ViewModel() {
    val preferences = settings.settings

    suspend fun readStatus(): MenuSyncStatus? {
        val hasSession = try {
            sync.hasSession()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
        val lastSuccessAt = if (hasSession) settings.settings.first().syncLastSuccessAt else null
        return menuSyncStatus(hasSession, lastSuccessAt, Clock.systemUTC(), ZoneId.systemDefault())
    }
}
