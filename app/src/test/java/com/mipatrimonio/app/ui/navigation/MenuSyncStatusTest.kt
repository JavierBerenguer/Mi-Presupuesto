package com.mipatrimonio.app.ui.navigation

import com.mipatrimonio.app.R
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MenuSyncStatusTest {
    private val zone = ZoneId.of("Europe/Madrid")
    private val clock = Clock.fixed(Instant.parse("2026-12-26T14:00:00Z"), ZoneOffset.UTC)

    @Test
    fun hoy() {
        assertEquals(MenuSyncStatus(R.string.menu_sync_today, listOf("13:40")), status("2026-12-26T12:40:00Z"))
    }

    @Test
    fun ayer() {
        assertEquals(MenuSyncStatus(R.string.menu_sync_yesterday, listOf("13:40")), status("2026-12-25T12:40:00Z"))
    }

    @Test
    fun otroDia() {
        assertEquals(
            MenuSyncStatus(R.string.menu_sync_date, listOf("23/12/2026", "13:40")),
            status("2026-12-23T12:40:00Z"),
        )
    }

    @Test
    fun sinFecha() {
        assertEquals(MenuSyncStatus(R.string.menu_sync_never), menuSyncStatus(true, null, clock, zone))
    }

    @Test
    fun sinSesion() {
        assertNull(menuSyncStatus(false, clock.millis(), clock, zone))
    }

    @Test
    fun diaSegunZona() {
        val nearMidnight = Clock.fixed(Instant.parse("2026-12-26T23:10:00Z"), ZoneOffset.UTC)
        val lastSync = Instant.parse("2026-12-26T22:40:00Z").toEpochMilli()
        assertEquals(MenuSyncStatus(R.string.menu_sync_today, listOf("22:40")), menuSyncStatus(true, lastSync, nearMidnight, ZoneOffset.UTC))
        assertEquals(MenuSyncStatus(R.string.menu_sync_yesterday, listOf("23:40")), menuSyncStatus(true, lastSync, nearMidnight, zone))
    }

    private fun status(lastSync: String) = menuSyncStatus(true, Instant.parse(lastSync).toEpochMilli(), clock, zone)
}
