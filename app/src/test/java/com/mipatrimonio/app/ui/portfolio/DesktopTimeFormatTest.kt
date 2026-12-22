package com.mipatrimonio.app.ui.portfolio

import org.junit.Assert.assertEquals
import org.junit.Test

class DesktopTimeFormatTest {
    @Test fun `hora sin zona se muestra legible`() = assertEquals("23/12/2026 00:15", formatDesktopTime("2026-12-23T00:15:27"))
    @Test fun `solo fecha`() = assertEquals("23/12/2026", formatDesktopTime("2026-12-23"))
    @Test fun `texto desconocido o vacio`() {
        assertEquals("ayer", formatDesktopTime("ayer"))
        assertEquals("", formatDesktopTime(null))
    }
}
