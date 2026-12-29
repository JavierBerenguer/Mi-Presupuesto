package com.mipatrimonio.app.ui.sync

import com.mipatrimonio.app.data.sync.DevicePrompt
import com.mipatrimonio.app.data.sync.DeviceStep
import com.mipatrimonio.app.data.sync.LocalPortfolio
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LocalPortfolioNoticeTest {
    private val ready = SyncUiState(loading = false, connected = true, lastSyncAt = 123L)
    private val offer = LocalPortfolio(count = 2, canUpload = true)

    @Test fun onlyOffersUploadForAnEmptyAccount() {
        assertEquals(offer, ready.withLocalPortfolio(offer).localPortfolio)
        val saved = LocalPortfolio(count = 1, canUpload = false)
        assertEquals(saved, ready.withLocalPortfolio(saved).localPortfolio)
    }

    @Test fun hidesNoticeUntilAuthorizedAndSynced() {
        listOf(
            ready.copy(connected = false),
            ready.copy(prompt = DevicePrompt(DeviceStep.WAIT)),
            ready.copy(otherAccount = true),
            ready.copy(lastSyncAt = null),
            ready.copy(busy = true),
            ready.copy(errorResource = 1),
            ready.copy(error = "Error"),
        ).forEach { assertNull(it.withLocalPortfolio(offer).localPortfolio) }
        assertNull(ready.withLocalPortfolio(null).localPortfolio)
        assertNull(ready.withLocalPortfolio(LocalPortfolio(0, true)).localPortfolio)
    }
}
