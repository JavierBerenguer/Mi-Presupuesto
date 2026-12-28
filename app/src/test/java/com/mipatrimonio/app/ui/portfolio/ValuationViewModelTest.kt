package com.mipatrimonio.app.ui.portfolio

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.sync.LocalInvestments
import com.mipatrimonio.app.data.sync.LocalProduct
import com.mipatrimonio.app.testutil.SettingsStoreRule
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ValuationViewModelTest {
    @get:Rule val settings = SettingsStoreRule()
    private lateinit var db: AppDatabase
    private lateinit var repository: LocalInvestments
    private lateinit var vm: ValuationViewModel
    private val today = LocalDate.of(2026, 12, 28)

    @Before fun setup() = runBlocking {
        Dispatchers.setMain(Dispatchers.Unconfined)
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        repository = LocalInvestments(db, settings.repository, { today }, { "2026-12-28T12:00:00Z" })
        val id = repository.saveProduct(product = LocalProduct("Piso", "inmueble"))
        vm = ValuationViewModel(repository, id) { today }
    }

    @After fun close() {
        db.close()
        Dispatchers.resetMain()
    }

    @Test fun anotarEditarYEliminar() = runBlocking {
        withTimeout(10_000) {
            val other = repository.saveProduct(product = LocalProduct("Oro", "commodity"))
            repository.saveValuation(productId = other, date = today, valueMinor = 100)
            vm.edit(null)
            assertEquals(today, vm.uiState.first { it.draft != null }.draft?.date)
            vm.update(ValuationDraft(today, "123,45", "90.8"))
            vm.save(false)
            vm.uiState.first { it.draft == null && !it.saving }
            val row = vm.valuations.first { it.isNotEmpty() }.single()
            assertEquals(12345L, row.valorMinor)
            assertEquals(9080L, row.aportadoMinor)
            vm.edit(row)
            val draft = requireNotNull(vm.uiState.first { it.draft != null }.draft)
            vm.update(draft.copy(value = "0", contributed = ""))
            vm.save(true)
            vm.uiState.first { it.draft == null && !it.saving }
            assertEquals(row.copy(valorMinor = 0L), vm.valuations.first().single())
            vm.delete(row.id)
            vm.uiState.first { !it.saving }
            assertTrue(vm.valuations.first().isEmpty())
            vm.deleteProduct()
            vm.uiState.first { it.deleted }
            assertEquals(other, repository.valuations.first().single().productoId)
        }
    }

    @Test fun erroresConservanElBorrador() = runBlocking {
        withTimeout(10_000) {
            for (draft in listOf(
                ValuationDraft(today, ""),
                ValuationDraft(today, "99999999999999999999999999"),
                ValuationDraft(today, "1", "x"),
                ValuationDraft(today, "-1"),
                ValuationDraft(today.plusDays(1), "1"),
            )) {
                vm.update(draft)
                vm.save(false)
                assertEquals(draft, vm.uiState.first { it.errorRes != null }.draft)
            }
            assertTrue(vm.valuations.first().isEmpty())
            vm.update(ValuationDraft(today, "1", ""))
            vm.save(false)
            vm.uiState.first { it.draft == null && !it.saving }
            assertNull(vm.valuations.first().single().aportadoMinor)
        }
    }
}
