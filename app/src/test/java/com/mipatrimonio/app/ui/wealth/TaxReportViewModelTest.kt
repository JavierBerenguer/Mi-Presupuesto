package com.mipatrimonio.app.ui.wealth

import android.content.Context
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.db.SyncMovimientoEntity
import com.mipatrimonio.app.data.db.SyncProductoEntity
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.data.sync.LOCAL_PROFILE
import com.mipatrimonio.app.data.sync.SyncRepository
import com.mipatrimonio.app.data.sync.taxInput
import com.mipatrimonio.app.domain.calc.motor.csvTexto
import com.mipatrimonio.app.domain.calc.motor.informeRenta
import com.mipatrimonio.app.testutil.SettingsStoreRule
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TaxReportViewModelTest {
    @get:Rule val store = SettingsStoreRule()
    private lateinit var db: AppDatabase
    private lateinit var vm: TaxReportViewModel
    private val today = LocalDate.of(2026, 3, 1)
    private val product = SyncProductoEntity("p", LOCAL_PROFILE, "Fondo", null, "fondo", "EUR", " es0165151004", null, "now")
    private val row = SyncMovimientoEntity("m", LOCAL_PROFILE, "p", today.minusYears(1).toEpochDay(),
        "dividendo", "0", 1200, null, null, "escritorio", "Nota", null, "now")

    @Before fun setup() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        val ledger = LedgerRepository(db)
        val sync = SyncRepository(db, store.repository, ledger, { _, _ -> error("Sin red") }, today = { today })
        vm = TaxReportViewModel(sync, store.repository, ledger) { today }
    }

    @After fun tearDown() {
        vm.viewModelScope.cancel()
        db.close()
        Dispatchers.resetMain()
    }

    @Test fun edicionLocal() = runTest { editar(LOCAL_PROFILE) }
    @Test fun edicionConCuenta() = runTest { editar("perfil") }

    private suspend fun editar(profile: String) {
        if (profile != LOCAL_PROFILE) store.repository.setSyncProfile(profile)
        val dao = db.syncDao()
        val original = row.copy(perfilId = profile)
        dao.upsertProducto(product.copy(perfilId = profile))
        dao.upsertMovimiento(original)
        val initial = checkNotNull(vm.uiState.first { it.report?.avisoRetenciones != null }.report)
        assertTrue(initial.filteredWithholdings(true, "otro").isEmpty())
        val pending = initial.filteredWithholdings(true, product.id).single()
        vm.save(pending, 0L) {}
        val edited = checkNotNull(vm.uiState.first {
            it.report?.retenciones?.singleOrNull()?.retencion?.signum() == 0 && !it.saving
        }.report)
        assertTrue(edited.filteredWithholdings(true, null).isEmpty())
        val saved = checkNotNull(dao.movimiento(original.id))
        assertEquals(original.copy(retencionMinor = 0L, updatedAt = saved.updatedAt), saved)
        assertEquals(profile == LOCAL_PROFILE, dao.outboxFor("movimientos").isEmpty())
        vm.save(edited.filteredWithholdings(false, null).single(), null) {}
        vm.uiState.first { it.report?.avisoRetenciones != null && !it.saving }
        assertNull(dao.movimiento(original.id)?.retencionMinor)
        store.repository.setHideAmounts(true)
        vm.uiState.first { it.hidden && it.report != null }
        val buffer = ByteArrayOutputStream()
        val result = CompletableDeferred<Boolean>()
        vm.export(initial, { buffer }) { result.complete(it) }
        assertTrue(result.await())
        assertEquals(csvTexto(initial), buffer.toString("UTF-8"))
    }

    @Test fun ordenPorPerfilSinCompletarUnidades() {
        val first = row.copy(tipo = "venta", id = "z", creadoAt = "2025-01-01")
        val last = first.copy(id = "a", creadoAt = null)
        val rows = listOf(last, first, row.copy(deletedAt = "now"))
        val local = taxInput(LOCAL_PROFILE, listOf(product), rows.map { it.copy(creadoAt = null) }, today)
        assertEquals(listOf("a", "z"), local.movimientos.map { it.id })
        val cloud = taxInput("perfil", listOf(product.copy(perfilId = "perfil")),
            rows.map { it.copy(perfilId = "perfil") } + row, today)
        assertEquals(listOf("z", "a"), cloud.movimientos.map { it.id })
        val sale = informeRenta(cloud).ventas.first()
        assertNull(sale.unidades)
        assertEquals("ES0165151004", sale.isin)
    }
}
