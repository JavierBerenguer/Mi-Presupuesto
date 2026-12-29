package com.mipatrimonio.app.ui.sync

import com.mipatrimonio.app.data.sync.DevicePrompt
import com.mipatrimonio.app.data.sync.DeviceStep
import com.mipatrimonio.app.data.sync.LocalPortfolioOffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LocalPortfolioNoticeTest {
    private val ready = SyncUiState(loading = false, connected = true, lastSyncAt = 123L)
    private val offer = LocalPortfolioOffer(count = 2, canUpload = true)

    @Test fun showsEmptyPartialAndSeparatePortfolios() {
        assertEquals(offer, ready.withLocalPortfolio(offer).localPortfolio)
        val partial = offer.copy(partial = true)
        assertEquals(partial, ready.withLocalPortfolio(partial).localPortfolio)
        val saved = LocalPortfolioOffer(count = 1, canUpload = false, collisions = 1)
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
        assertNull(ready.withLocalPortfolio(LocalPortfolioOffer(0, true)).localPortfolio)
    }
}
