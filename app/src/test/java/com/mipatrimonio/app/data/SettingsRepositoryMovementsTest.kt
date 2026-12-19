package com.mipatrimonio.app.data

import com.mipatrimonio.app.testutil.SettingsStoreRule
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsRepositoryMovementsTest {
    @get:Rule
    val settingsRule = SettingsStoreRule()

    @Test
    fun `cuentas visibles tienen valores por defecto y persistencia atomica`() = runTest {
        val repository = settingsRule.repository
        val defaults = repository.settings.first()
        assertTrue(defaults.movementsIncludedAccountIds.isEmpty())
        assertTrue(defaults.movementsAllAccounts)
        assertTrue(defaults.movementsVisibleAllAccounts)
        assertTrue(defaults.movementsVisibleAccountIds.isEmpty())

        repository.setMovementsVisibleAccounts(false, setOf("a", "b"))
        repository.setMovementsIncludedAccountIds(setOf("c"))
        repository.setMovementsAllAccounts(false)

        val persisted = settingsRule.reopen().settings.first { !it.movementsVisibleAllAccounts && !it.movementsAllAccounts }
        assertEquals(setOf("a", "b"), persisted.movementsVisibleAccountIds)
        assertEquals(setOf("c"), persisted.movementsIncludedAccountIds)
        assertFalse(persisted.movementsAllAccounts)
    }

    @Test
    fun `copia omite ajustes antiguos y cuentas visibles y restaura legado sin efecto`() = runTest {
        val repository = settingsRule.repository
        repository.setMovementsVisibleAccounts(false, setOf("a"))
        val exported = repository.exportForBackup()
        val excluded = setOf(
            "movements_calculation_mode", "movements_daily_balance", "movements_hide_future",
            "movements_ignore_transfers", "movements_visible_all_accounts", "movements_visible_account_ids",
        )
        assertTrue(exported.keys.intersect(excluded).isEmpty())

        repository.applyBackup(mapOf(
            "movements_calculation_mode" to "INGRESOS_MENSUALES",
            "movements_daily_balance" to false,
            "movements_hide_future" to true,
            "movements_ignore_transfers" to true,
        ))

        val afterLegacyRestore = repository.settings.first()
        assertFalse(afterLegacyRestore.movementsVisibleAllAccounts)
        assertEquals(setOf("a"), afterLegacyRestore.movementsVisibleAccountIds)
    }

    @Test
    fun `version del catalogo se exporta aplica y persiste`() = runTest {
        val repository = settingsRule.repository
        assertEquals(0, repository.settings.first().categoryCatalogVersion)
        repository.setCategoryCatalogVersion(2)

        assertEquals(2, settingsRule.reopen().settings.first().categoryCatalogVersion)
        assertEquals(2, repository.exportForBackup()["category_catalog_version"])

        repository.applyBackup(mapOf("category_catalog_version" to 1))
        assertEquals(1, repository.settings.first().categoryCatalogVersion)
        repository.applyBackup(emptyMap())
        assertEquals(0, repository.settings.first().categoryCatalogVersion)
    }
}
