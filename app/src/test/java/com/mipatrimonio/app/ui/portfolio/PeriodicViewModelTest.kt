package com.mipatrimonio.app.ui.portfolio

import com.mipatrimonio.app.data.sync.PeriodicLine
import com.mipatrimonio.app.data.sync.PeriodicPlan
import com.mipatrimonio.app.data.sync.PeriodicRequest
import com.mipatrimonio.app.data.sync.PeriodicStatus
import java.time.LocalDate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class PeriodicViewModelTest {
    private val day = LocalDate.of(2026, 1, 1)
    private val request = PeriodicRequest("f", "20", "1", "2025-12-01", "2026-01-01")
    private val line = PeriodicLine(day, null, null, null, PeriodicStatus.NEW)
    private val review = PeriodicPlan(request, "Fondo", true, 2000, 1, listOf(line.copy(date = day.minusMonths(1)), line))

    @Before fun setup() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun reset() = Dispatchers.resetMain()

    @Test fun dobleToqueDuranteYDespuesDelGuardado() = runTest {
        val result = CompletableDeferred<PeriodicPlan>()
        var calls = 0
        val vm = PeriodicViewModel("f", day, emptyFlow(), emptyFlow(), { review }) {
            calls++
            result.await()
        }
        vm.save()
        assertEquals(0, calls)
        vm.preview(request)
        vm.save()
        vm.save()
        vm.edit(request.copy(amount = "999"))
        assertTrue(vm.uiState.value.busy)
        assertEquals(request, vm.uiState.value.draft)
        val actual = review.copy(lines = listOf(review.lines.first(), line.copy(status = PeriodicStatus.DUPLICATE)))
        result.complete(actual)
        val state = withTimeout(5_000) { vm.uiState.first { !it.busy } }
        assertEquals(actual, state.saved)
        assertEquals(1, state.saved?.newCount)
        vm.save()
        assertEquals(1, calls)
    }

    @Test fun conservaLaRevisionTrasUnErrorHastaEditar() = runTest {
        val failure = IllegalArgumentException()
        val vm = PeriodicViewModel("f", day, emptyFlow(), emptyFlow(), { review }) { throw failure }
        vm.preview(request)
        vm.save()
        assertSame(failure, vm.uiState.value.error)
        assertEquals(review, vm.uiState.value.plan)
        assertFalse(vm.uiState.value.busy)
        vm.edit(request)
        assertNull(vm.uiState.value.error)
        assertNull(vm.uiState.value.plan)
    }
}
