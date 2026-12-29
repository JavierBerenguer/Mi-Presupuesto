package com.mipatrimonio.app.domain

import com.mipatrimonio.app.domain.calc.RecurringGenerator
import com.mipatrimonio.app.domain.model.RecurringKind
import com.mipatrimonio.app.domain.model.RecurringPeriodUnit
import com.mipatrimonio.app.domain.model.RecurringRule
import com.mipatrimonio.app.domain.model.ReminderOption
import java.time.DateTimeException
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RecurringGeneratorTest {
    private val start = LocalDate.of(2026, 1, 31)

    private fun rule(
        unit: RecurringPeriodUnit = RecurringPeriodUnit.MES,
        quantity: Int = 1,
        end: LocalDate? = null,
        last: LocalDate? = null,
        archived: Boolean = false,
    ) = RecurringRule(
        "r", RecurringKind.GASTO, 100, "EUR", "a", null, null, "", "", start,
        quantity, unit, end, ReminderOption.NO, null, last, archived, 1, 1,
    )

    @Test
    fun calendarioCompartidoConLaWeb() {
        fun checkDate(
            startDate: String, quantity: Int, unit: RecurringPeriodUnit, today: String, expected: String?,
            end: String? = null, last: String? = null, archived: Boolean = false,
        ) {
            val order = rule(unit, quantity, end?.let(LocalDate::parse), last?.let(LocalDate::parse), archived)
                .copy(startDate = LocalDate.parse(startDate))
            assertEquals("$startDate, $today", expected, RecurringGenerator.nextDate(order, LocalDate.parse(today))?.toString())
        }

        val day = RecurringPeriodUnit.DIA
        val month = RecurringPeriodUnit.MES
        val year = RecurringPeriodUnit.ANIO
        checkDate("2025-01-31", 1, month, "2025-02-01", "2025-02-28")
        checkDate("2025-01-31", 1, month, "2025-03-01", "2025-03-31")
        checkDate("2024-02-29", 1, year, "2025-02-27", "2025-02-28")
        checkDate("2024-02-29", 2, year, "2027-03-01", "2028-02-29")
        checkDate("2026-03-31", 3, month, "2026-07-01", "2026-09-30")
        checkDate("2026-04-04", 5, day, "2026-04-11", "2026-04-14")
        checkDate("2026-04-04", 5, day, "2026-04-09", "2026-04-09", end = "2026-04-09")
        checkDate("2026-04-04", 5, day, "2026-04-10", null, end = "2026-04-13")
        checkDate("2026-04-04", 5, day, "2026-04-01", "2026-04-04")
        checkDate("2026-04-04", 5, day, "2026-04-09", "2026-04-14", last = "2026-04-09")
        checkDate("2026-04-04", 5, day, "2026-04-09", "2026-04-14", last = "2026-05-04")
        checkDate("2026-04-04", 5, day, "2026-04-09", null, archived = true)
        checkDate("2026-04-04", 0, month, "2026-04-09", null)
    }

    @Test
    fun laFechaFueraDelCalendarioLanzaUnaExcepcionEnAndroid() {
        val order = rule(RecurringPeriodUnit.ANIO, Int.MAX_VALUE).copy(startDate = LocalDate.parse("2026-04-04"))
        assertThrows(DateTimeException::class.java) {
            RecurringGenerator.nextDate(order, LocalDate.parse("2026-04-09"))
        }
    }

    @Test
    fun `calcula orden diaria mensual y anual desde la fecha original`() {
        assertEquals(
            listOf(start, start.plusDays(2), start.plusDays(4)),
            RecurringGenerator.pendingDates(rule(RecurringPeriodUnit.DIA, 2), start.plusDays(4)),
        )
        assertEquals(
            listOf(LocalDate.of(2026, 1, 31), LocalDate.of(2026, 2, 28), LocalDate.of(2026, 3, 31)),
            RecurringGenerator.pendingDates(rule(), LocalDate.of(2026, 3, 31)),
        )
        assertEquals(
            listOf(start, start.plusYears(1), start.plusYears(2)),
            RecurringGenerator.pendingDates(rule(RecurringPeriodUnit.ANIO), start.plusYears(2)),
        )
    }

    @Test
    fun `respeta ultima generacion expiracion y fecha de inicio`() {
        assertEquals(
            listOf(LocalDate.of(2026, 3, 31)),
            RecurringGenerator.pendingDates(rule(last = LocalDate.of(2026, 2, 28)), LocalDate.of(2026, 3, 31)),
        )
        assertTrue(RecurringGenerator.pendingDates(rule(end = start.minusDays(1)), start.plusYears(1)).isEmpty())
        assertTrue(RecurringGenerator.pendingDates(rule(), start.minusDays(1)).isEmpty())
        assertTrue(RecurringGenerator.pendingDates(rule(archived = true), start.plusYears(1)).isEmpty())
    }

    @Test
    fun `sin expiracion continua y siguiente respeta el fin`() {
        assertEquals(13, RecurringGenerator.pendingDates(rule(), start.plusYears(1)).size)
        assertEquals(
            LocalDate.of(2026, 3, 31),
            RecurringGenerator.nextDate(rule(last = LocalDate.of(2026, 2, 28)), LocalDate.of(2026, 3, 1)),
        )
        assertEquals(null, RecurringGenerator.nextDate(rule(end = start, last = start), start))
    }

    @Test
    fun `siguiente es hoy si no se genero o la primera fecha futura aunque ya este generada`() {
        assertEquals(start, RecurringGenerator.nextDate(rule(), start))
        assertEquals(
            LocalDate.of(2026, 2, 28),
            RecurringGenerator.nextDate(rule(last = LocalDate.of(2026, 3, 31)), start),
        )
    }

    @Test
    fun `recordatorio personalizado admite cero y valores grandes`() {
        val execution = LocalDate.of(2026, 6, 1)
        assertEquals(execution, RecurringGenerator.reminderDate(execution, ReminderOption.PERSONALIZADO, 0))
        assertEquals(LocalDate.of(2023, 9, 5), RecurringGenerator.reminderDate(execution, ReminderOption.PERSONALIZADO, 1_000))
        assertEquals(null, RecurringGenerator.reminderDate(execution, ReminderOption.NO, null))
    }
}
