package com.mipatrimonio.app.ui.portfolio

import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.R
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.db.SyncMovimientoEntity
import com.mipatrimonio.app.data.db.SyncProductoEntity
import com.mipatrimonio.app.data.export.CsvExportFileAccess
import com.mipatrimonio.app.data.sync.Portfolio
import com.mipatrimonio.app.data.sync.PortfolioSource
import com.mipatrimonio.app.data.sync.PortfolioSummaryParser
import com.mipatrimonio.app.data.sync.PortfolioSummaryResult
import com.mipatrimonio.app.data.sync.PortfolioHistoryPoint
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.data.prices.PriceRefreshResult
import com.mipatrimonio.app.testutil.SettingsStoreRule
import com.mipatrimonio.app.ui.components.WealthAmounts
import com.mipatrimonio.app.ui.components.WealthState
import com.mipatrimonio.app.ui.settings.SettingsViewModel
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class PortfolioViewModelTest {
    @get:Rule val settingsRule = SettingsStoreRule()
    private lateinit var db: AppDatabase
    private lateinit var ledger: LedgerRepository
    private val dispatcher = UnconfinedTestDispatcher()

    @Before fun setUp() {
        Dispatchers.setMain(dispatcher)
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java).allowMainThreadQueries().build()
        ledger = LedgerRepository(db)
    }
    @After fun tearDown() { db.close(); Dispatchers.resetMain() }

    @Test fun `expone los tres estados de cartera`() = runTest {
        settingsRule.repository.setSyncProfile("profile")
        val noSession = FakeGateway(false)
        assertEquals(PortfolioStatus.NO_SESSION, PortfolioViewModel(noSession, ledger, settingsRule.repository).uiState.first { !it.loading }.status)
        val noSummary = FakeGateway(true)
        assertEquals(PortfolioStatus.NO_SUMMARY, PortfolioViewModel(noSummary, ledger, settingsRule.repository).uiState.first { !it.loading }.status)
        val ready = FakeGateway(true).apply { summary.value = PortfolioSummaryParser.parse(VALID_JSON) }
        assertEquals(PortfolioStatus.READY, PortfolioViewModel(ready, ledger, settingsRule.repository).uiState.first { !it.loading }.status)
    }

    @Test fun `la versión lite se conserva y solo limita la edición con cuenta`() = runTest {
        val settings = settingsRule.repository
        val preferences = SettingsViewModel(settings)
        val model = PortfolioViewModel(FakeGateway(true), ledger, settings)
        val local = model.uiState.first { !it.loading && it.localOnly }
        assertTrue(local.canEditPortfolio)
        assertFalse(preferences.uiState.first { !it.isLoading }.liteMode)

        settings.setSyncProfile("profile")
        settings.setSyncEmail("test@example.org")
        assertTrue(model.uiState.first { !it.loading && !it.localOnly }.canEditPortfolio)
        assertFalse(preferences.uiState.first { it.signedIn }.liteMode)
        preferences.setLiteMode(true)
        assertTrue(preferences.uiState.first { it.liteMode }.signedIn)
        assertFalse(model.uiState.first { !it.loading && !it.canEditPortfolio }.localOnly)
        assertFalse(settingsRule.reopen().settings.first { it.liteMode }.canEditPortfolio)

        settings.setSyncEmail(null)
        settings.setSyncProfile(null)
        assertTrue(model.uiState.first { !it.loading && it.localOnly }.canEditPortfolio)
        assertTrue(preferences.uiState.first { !it.signedIn }.liteMode)
    }

    @Test fun `con cuenta la TIR y los bloques vacíos distinguen el origen`() {
        val base = (PortfolioSummaryParser.parse(VALID_JSON) as PortfolioSummaryResult.Success).summary
        val published = base.copy(source = PortfolioSource.PUBLISHED, localPricesAt = Instant.EPOCH)
        val own = published.copy(source = PortfolioSource.OWN)
        val state = WealthState(published, hidden = false, refreshing = false, failed = false, localOnly = false)
        assertEquals(R.string.cartera_irr_desktop, published.irrLabel())
        assertEquals(R.string.cartera_irr, own.irrLabel())
        assertEquals(R.string.wealth_missing_block, WealthAmounts(state, "").missingText)
        val amounts = WealthAmounts(state.copy(summary = own), "")
        assertEquals(R.string.local_sections_empty, amounts.missingText)
        assertFalse(amounts.localOnly)
    }

    @Test fun `elegir una cartera cambia lo que se ve y vuelve a todas si desaparece`() = runTest {
        val base = (PortfolioSummaryParser.parse(VALID_JSON) as PortfolioSummaryResult.Success).summary
        val today = LocalDate.of(2026, 12, 23)
        val part = base.copy(total = base.total.copy(valueMinor = 40), history = listOf(PortfolioHistoryPoint(today, 40)))
        val gateway = FakeGateway(true).apply { summary.value = PortfolioSummaryResult.Success(base.copy(portfolios = listOf(Portfolio("Equito", part)))) }
        val viewModel = PortfolioViewModel(gateway, ledger, settingsRule.repository, today = { today })
        val all = viewModel.uiState.first { !it.loading }
        assertFalse(all.hideAmounts)
        assertEquals(100L, all.shown?.total?.valueMinor)
        settingsRule.repository.setHideAmounts(true)
        val hidden = viewModel.uiState.first { it.hideAmounts }
        assertEquals(100L, hidden.shown?.total?.valueMinor)
        viewModel.selectPortfolio("Equito")
        val chosen = viewModel.uiState.first { it.portfolio == "Equito" }
        assertTrue(chosen.hideAmounts)
        assertEquals(40L, chosen.shown?.total?.valueMinor)
        assertEquals(40L, chosen.evolution.last().totalMinor)
        assertEquals(100L, chosen.summary?.total?.valueMinor)
        settingsRule.repository.setHideAmounts(false)
        assertEquals("Equito", viewModel.uiState.first { !it.hideAmounts }.portfolio)
        gateway.summary.value = PortfolioSummaryResult.Success(base)
        val gone = viewModel.uiState.first { it.summary?.portfolios?.isEmpty() == true }
        assertEquals(null, gone.portfolio)
        assertEquals(100L, gone.shown?.total?.valueMinor)
    }

    @Test fun `exportar guarda lo que se ve y avisa si falla`() = runTest {
        val base = (PortfolioSummaryParser.parse(VALID_JSON) as PortfolioSummaryResult.Success).summary
        val part = base.copy(products = base.products.map { it.copy(units = BigDecimal("0.5")) })
        val gateway = FakeGateway(true).apply { summary.value = PortfolioSummaryResult.Success(base.copy(portfolios = listOf(Portfolio("Equito", part)))) }
        var written: String? = null
        val results = mutableListOf<Boolean>()
        settingsRule.repository.setHideAmounts(true)
        val viewModel = PortfolioViewModel(gateway, ledger, settingsRule.repository, files = object : CsvExportFileAccess {
            override suspend fun write(uri: Uri, bytes: ByteArray) { written = bytes.decodeToString() }
        })
        // Sin esperar a la pantalla: es lo que ocurre si Android recrea la app con el selector abierto.
        results += export(viewModel, null)
        assertTrue(written.orEmpty().contains("\"Fondo\";\"fondo\";\"Equito\";1;"))
        results += export(viewModel, "Equito")
        assertTrue(written.orEmpty().contains("\"Fondo\";\"fondo\";\"Equito\";0,5;"))
        val failing = PortfolioViewModel(gateway, ledger, settingsRule.repository, files = object : CsvExportFileAccess {
            override suspend fun write(uri: Uri, bytes: ByteArray) = throw IllegalStateException("sin espacio")
        })
        results += export(failing, null)
        assertEquals(listOf(true, true, false), results)
    }

    private suspend fun export(viewModel: PortfolioViewModel, portfolio: String?): Boolean {
        val saved = CompletableDeferred<Boolean>()
        viewModel.exportPositions(Uri.EMPTY, portfolio) { saved.complete(it) }
        return saved.await()
    }

    @Test fun `guardar compra llama al gateway con los datos validados`() = runTest {
        val gateway = FakeGateway(true)
        gateway.products.value = listOf(PRODUCT)
        val viewModel = PortfolioViewModel(gateway, ledger, settingsRule.repository, today = { LocalDate.of(2026, 10, 27) })
        viewModel.uiState.first { !it.loading && it.products.isNotEmpty() }
        viewModel.savePurchase("p1", LocalDate.of(2026, 10, 27), "100", "2", "1", null, "nota") {}
        assertEquals(10_000L, gateway.created?.amountMinor)
        assertEquals(BigDecimal("2"), gateway.created?.units)
        assertEquals(100L, gateway.created?.commissionMinor)
    }

    @Test fun `solo movil y notificacion son editables`() {
        assertTrue(isMovementEditable(MOVEMENT.copy(origen = "movil")))
        assertTrue(isMovementEditable(MOVEMENT.copy(origen = "notificacion")))
        assertTrue(isMovementEditable(MOVEMENT.copy(origen = "escritorio")))
        assertFalse(isMovementEditable(MOVEMENT.copy(tipo = "traspaso", origen = "escritorio")))
    }

    @Test fun `doble pulsacion inicia un solo refresco y avisa fallos`() = runTest {
        settingsRule.repository.setSyncProfile("profile")
        val gateway = FakeGateway(true).apply { refreshGate = CompletableDeferred() }
        val viewModel = PortfolioViewModel(gateway, ledger, settingsRule.repository)
        viewModel.uiState.first { !it.loading }
        viewModel.refresh()
        viewModel.refresh()
        assertEquals(1, gateway.refreshCalls)
        gateway.refreshGate?.complete(Unit)
        val state = viewModel.uiState.first { !it.syncing && it.prices.failedProducts == 2 }
        assertEquals(2, state.prices.failedProducts)
        assertEquals(1, gateway.refreshCalls)
    }

    @Test fun `seleccionar periodo actualiza la evolucion del resumen`() = runTest {
        val today = LocalDate.of(2026, 12, 23)
        val history = listOf(
            PortfolioHistoryPoint(LocalDate.of(2026, 9, 1), 10_000L),
            PortfolioHistoryPoint(LocalDate.of(2026, 12, 10), 12_000L),
        )
        val parsed = PortfolioSummaryParser.parse(VALID_JSON) as PortfolioSummaryResult.Success
        val gateway = FakeGateway(true).apply {
            summary.value = PortfolioSummaryResult.Success(parsed.summary.copy(history = history))
        }
        val viewModel = PortfolioViewModel(gateway, ledger, settingsRule.repository, today = { today })
        val annual = viewModel.uiState.first { !it.loading && it.period == PortfolioPeriod.ANIO }
        assertEquals(101, annual.evolution.size)
        viewModel.selectPeriod(PortfolioPeriod.TRES_MESES)
        val quarter = viewModel.uiState.first { !it.loading && it.period == PortfolioPeriod.TRES_MESES }
        assertEquals(92, quarter.evolution.size)
        assertEquals(12_000L, quarter.evolution.last().totalMinor)
    }

    @Test fun `en local pasa de vacío a cartera y actualiza precios sin sesión`() = runTest {
        val gateway = FakeGateway(false)
        val model = PortfolioViewModel(gateway, ledger, settingsRule.repository)
        val empty = model.uiState.first { !it.loading && it.localOnly }
        assertTrue(empty.products.isEmpty())
        assertEquals(null, empty.summary)
        gateway.products.value = listOf(PRODUCT)
        gateway.summary.value = PortfolioSummaryParser.parse(VALID_JSON)
        settingsRule.repository.setHideAmounts(true)
        val ready = model.uiState.first { it.status == PortfolioStatus.READY && it.hideAmounts && it.products.isNotEmpty() }
        assertTrue(ready.localOnly)
        assertEquals(100L, ready.shown?.total?.valueMinor)
        model.refresh()
        model.uiState.first { !it.syncing && it.prices.failedProducts == 2 }
        assertEquals(1, gateway.refreshCalls)
    }

    @Test fun `el aviso de precios se recuerda al reabrir y al conectar`() = runTest {
        val settings = settingsRule.repository
        assertFalse(settings.settings.first().pricesNoticeSeen)
        settings.markPricesNoticeSeen()
        val reopened = settingsRule.reopen()
        assertTrue(reopened.settings.first().pricesNoticeSeen)
        reopened.setSyncProfile("profile")
        assertTrue(reopened.settings.first { !it.localOnly }.pricesNoticeSeen)
    }

    @Test fun `al conectar deja de pedir la conexión sin reabrir la app`() = runTest {
        val gateway = FakeGateway(false)
        val model = PortfolioViewModel(gateway, ledger, settingsRule.repository)
        model.uiState.first { !it.loading && it.localOnly }
        gateway.summary.value = PortfolioSummaryParser.parse(VALID_JSON)
        gateway.session = true
        settingsRule.repository.setSyncEmail("test@example.org")
        settingsRule.repository.setSyncProfile("profile")
        assertEquals(PortfolioStatus.READY, model.uiState.first { !it.localOnly && it.status != PortfolioStatus.NO_SESSION }.status)
    }

    @Test fun `tras caducar la sesión vuelve al entrar con el mismo correo`() = runTest {
        settingsRule.repository.setSyncEmail("test@example.org")
        settingsRule.repository.setSyncProfile("profile")
        val gateway = FakeGateway(false).apply { summary.value = PortfolioSummaryParser.parse(VALID_JSON) }
        val model = PortfolioViewModel(gateway, ledger, settingsRule.repository)
        model.uiState.first { !it.loading && it.status == PortfolioStatus.NO_SESSION }
        gateway.session = true
        settingsRule.repository.setSyncLastSuccessAt(2000L)
        assertEquals(PortfolioStatus.READY, model.uiState.first { it.status != PortfolioStatus.NO_SESSION }.status)
    }

    private class FakeGateway(var session: Boolean) : PortfolioGateway {
        override val products = MutableStateFlow<List<SyncProductoEntity>>(emptyList())
        override val movements = MutableStateFlow<List<SyncMovimientoEntity>>(emptyList())
        override val summary = MutableStateFlow<PortfolioSummaryResult?>(null)
        var created: PurchaseValues? = null
        var refreshGate: CompletableDeferred<Unit>? = null
        var refreshCalls = 0
        override suspend fun hasSession() = session
        override suspend fun refreshPortfolio(): PriceRefreshResult {
            refreshCalls++
            refreshGate?.await()
            return PriceRefreshResult(2)
        }
        override suspend fun createPurchase(productId: String, date: LocalDate, amountMinor: Long, units: BigDecimal?, commissionMinor: Long?, accountId: String?, note: String?) {
            created = PurchaseValues(productId, date, amountMinor, units, commissionMinor, accountId, note)
        }
        override suspend fun editMovement(id: String, date: LocalDate, amountMinor: Long, units: BigDecimal?, commissionMinor: Long?, accountId: String?, note: String?) = Unit
        override suspend fun deleteMovement(id: String) = Unit
    }

    private companion object {
        val PRODUCT = SyncProductoEntity("p1", "profile", "Fondo", null, "fondo", "EUR", null, null, "now")
        val MOVEMENT = SyncMovimientoEntity("m1", "profile", "p1", 1, "compra", "1", 100, null, null, "movil", null, null, "now")
        val VALID_JSON = """{"version":1,"generado":"now","moneda":"EUR","total":{"valor":1,"aportado":1,"ganancia":0,"rentabilidad":0,"tir":null,"realizado":0},"productos":[{"id":"p1","nombre":"Fondo","tipo":"fondo","valor":1,"aportado":1,"ganancia":0,"rentabilidad":0,"tir":null,"unidades":1,"precio":1,"peso":1}],"avisos":[]}"""
    }
}
