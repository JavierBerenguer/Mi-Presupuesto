package com.mipatrimonio.app.data.work

import com.mipatrimonio.app.domain.model.RecurringKind
import com.mipatrimonio.app.domain.model.RecurringPeriodUnit
import com.mipatrimonio.app.domain.model.RecurringRule
import com.mipatrimonio.app.domain.model.ReminderOption
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class RecurringWorkersTest {
    private val today = LocalDate.of(2026, 1, 31)
    private val rule = RecurringRule(
        "r", RecurringKind.GASTO, 100, "EUR", "a", null, null, "", "", today,
        1, RecurringPeriodUnit.MES, null, ReminderOption.EXACTO, null, null, false, 1, 1,
    )

    @Test
    fun unAvisoMuyAnticipadoSoloEnumeraLosDiasDeLaVentana() {
        val daily = rule.copy(
            periodUnit = RecurringPeriodUnit.DIA,
            reminder = ReminderOption.PERSONALIZADO,
            reminderCustomDays = Int.MAX_VALUE,
        )
        val first = today.plusDays(Int.MAX_VALUE.toLong())
        assertEquals((0L..62L).map { first.plusDays(it) }, reminderOccurrences(daily, today))
    }

    @Test
    fun unaOrdenImposibleNoImpideLosAvisosSiguientes() {
        val impossible = rule.copy(periodQuantity = Int.MAX_VALUE, periodUnit = RecurringPeriodUnit.ANIO)
        val dates = mutableListOf<LocalDate>()
        listOf(impossible, rule).forEachReminder { dates += reminderOccurrences(it, today.plusDays(1)) }
        assertEquals(listOf(today.plusMonths(1), today.plusMonths(2)), dates)
    }

    @Test
    fun seRespetaLaCancelacion() {
        assertThrows(CancellationException::class.java) {
            listOf(rule).forEachReminder { throw CancellationException() }
        }
    }
}
