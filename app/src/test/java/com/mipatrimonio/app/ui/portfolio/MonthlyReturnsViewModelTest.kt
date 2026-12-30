package com.mipatrimonio.app.ui.portfolio

import androidx.lifecycle.viewModelScope
import com.mipatrimonio.app.data.sync.LocalProduct
import com.mipatrimonio.app.data.sync.PortfolioSyncTest
import java.math.BigDecimal
import java.time.YearMonth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
internal class MonthlyReturnsViewModelTest : PortfolioSyncTest() {
    private val december = YearMonth.of(2025, 12)
    private lateinit var model: MonthlyReturnsViewModel

    @Before fun mainDispatcher() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After fun resetDispatcher() {
        if (::model.isInitialized) model.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    private suspend fun open() {
        val editor = sync.portfolioEditor
        val id = editor.saveProduct(product = LocalProduct("Capital", "private_equity"))
        sync.crearCompra(id, december.minusMonths(2).atDay(1), 10000, BigDecimal.ONE)
        model = MonthlyReturnsViewModel(editor, id)
        val history = requireNotNull(model.history.first { it != null })
        assertEquals(december, ReturnState(history, model.form.value).draft?.month)
    }

    @Test fun alGuardarProponeElMesAnteriorEIgnoraUnaSegundaPulsacion() = runTest {
        open()
        val draft = ReturnDraft(december, "1", "101")
        settings.repository.investmentModeLock.withLock {
            model.save(draft)
            assertTrue(model.form.value.busy)
            model.save(draft.copy(month = december.minusMonths(1), total = "99"))
            assertEquals(draft, model.form.value.draft)
        }
        val saved = model.form.first { !it.busy }
        assertEquals(december, saved.done)
        val history = requireNotNull(model.history.first {
            it?.totals?.get(december) == 10100L && december in it.rates
        })
        assertEquals(setOf(december), history.rates.keys)
        assertEquals(december.minusMonths(1), ReturnState(history, saved).draft?.month)
    }

    @Test fun conservaLaUltimaPulsacionSiFallaElGuardado() = runTest {
        open()
        val draft = ReturnDraft(december, "−100", "123,45")
        model.update(draft.copy(percentage = "−10"))
        model.update(draft)
        assertEquals(draft, model.form.value.draft)
        model.save(draft)
        val error = model.form.first { !it.busy }
        assertTrue(error.failed)
        assertEquals(draft, error.draft)
        assertTrue(error.error.orEmpty().contains("mayor que -100"))
    }
}
