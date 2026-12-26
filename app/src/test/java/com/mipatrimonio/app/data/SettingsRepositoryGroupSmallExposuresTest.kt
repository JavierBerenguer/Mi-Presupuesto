package com.mipatrimonio.app.data

import com.mipatrimonio.app.testutil.SettingsStoreRule
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class SettingsRepositoryGroupSmallExposuresTest {
    @get:Rule val settingsRule = SettingsStoreRule()

    @Test fun `agrupar los menores del uno por ciento esta apagado por defecto y se recuerda`() = runTest {
        assertFalse(settingsRule.repository.settings.first().groupSmallExposures)

        settingsRule.repository.setGroupSmallExposures(true)

        assertTrue(settingsRule.reopen().settings.first().groupSmallExposures)
    }
}
