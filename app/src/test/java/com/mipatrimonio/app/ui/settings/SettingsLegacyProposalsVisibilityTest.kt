package com.mipatrimonio.app.ui.settings

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.repository.NotificationRepository
import com.mipatrimonio.app.domain.notifications.GenericSpanishParser
import com.mipatrimonio.app.domain.notifications.NotificationEngine
import com.mipatrimonio.app.testutil.SettingsStoreRule
import com.mipatrimonio.app.testutil.awaitValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsLegacyProposalsVisibilityTest {
    @get:Rule val settingsRule = SettingsStoreRule()
    private lateinit var db: AppDatabase

    @Before fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
    }

    @After fun tearDown() { db.close(); Dispatchers.resetMain() }

    @Test fun `propuestas antiguas se oculta cuando no queda ninguna`() = runTest {
        val notifications = NotificationRepository(db, NotificationEngine(listOf(GenericSpanishParser())))
        val viewModel = SettingsViewModel(settingsRule.repository, notifications = notifications)

        val state = viewModel.uiState.first { !it.isLoading }

        assertFalse(state.showLegacyPendingProposals)
    }

    @Test fun `el aviso de privacidad sigue a la sesion`() = runTest {
        val viewModel = SettingsViewModel(settingsRule.repository)

        assertFalse(viewModel.uiState.first { !it.isLoading }.signedIn)
        settingsRule.repository.setSyncEmail("persona@ejemplo.com")
        viewModel.uiState.awaitValue { it.signedIn }
        settingsRule.repository.setSyncEmail(null)
        viewModel.uiState.awaitValue { !it.isLoading && !it.signedIn }
    }
}
