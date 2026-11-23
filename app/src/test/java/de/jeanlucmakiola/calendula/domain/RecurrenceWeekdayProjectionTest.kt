package de.jeanlucmakiola.calendula.domain

import com.google.common.truth.Truth.assertThat
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import org.junit.jupiter.api.Test

class RecurrenceWeekdayProjectionTest {
    @Test
    fun `calendar shift is accepted only when every occurrence translates exactly`() {
        val monthly = SimpleRecurrence(RecurrenceFreq.Monthly, end = RecurrenceEnd.Until(LocalDate(2030, 1, 15)))
        assertThat(shiftCalendarRecurrence(monthly, LocalDate(2026, 1, 15), 1)?.end)
            .isEqualTo(RecurrenceEnd.Until(LocalDate(2030, 1, 16)))
        assertThat(shiftCalendarRecurrence(monthly, LocalDate(2026, 1, 31), 1)).isNull()
        assertThat(shiftCalendarRecurrence(SimpleRecurrence(RecurrenceFreq.Yearly), LocalDate(2024, 2, 29), 1)).isNull()
    }
    @Test
    fun `shift weekly recurrence moves weekdays and end date`() {
        val original = SimpleRecurrence(RecurrenceFreq.Weekly, 2, RecurrenceEnd.Until(LocalDate(2026, 12, 31)), setOf(DayOfWeek.MONDAY, DayOfWeek.FRIDAY))
        val shifted = requireNotNull(shiftIntervalRecurrence(original, 2))
        assertThat(shifted.byDays).containsExactly(DayOfWeek.WEDNESDAY, DayOfWeek.SUNDAY)
        assertThat(shifted.end).isEqualTo(RecurrenceEnd.Until(LocalDate(2027, 1, 2)))
        assertThat(shifted.interval).isEqualTo(2)
        assertThat(shiftIntervalRecurrence(SimpleRecurrence(RecurrenceFreq.Monthly), 1)).isNull()
    }
    @Test
    fun `future period keeps daily phase and remaining logical count`() {
        val series = intervalWeekdaySeriesInPeriod(
            LocalDate(2026, 11, 27), SimpleRecurrence(RecurrenceFreq.Daily, 2, RecurrenceEnd.Count(6)), TimeZone.UTC,
            LocalDate(2026, 12, 1),
        )
        assertThat(series.keys).containsExactly(DayOfWeek.TUESDAY, DayOfWeek.THURSDAY, DayOfWeek.SATURDAY, DayOfWeek.MONDAY)
        assertThat(series.getValue(DayOfWeek.SATURDAY).firstDate).isEqualTo(LocalDate(2026, 12, 5))
    }

    @Test
    fun `biweekly future period does not restart on an off week`() {
        val rule = SimpleRecurrence(RecurrenceFreq.Weekly, 2, byDays = setOf(DayOfWeek.MONDAY))
        val series = intervalWeekdaySeriesInPeriod(LocalDate(2026, 11, 23), rule, TimeZone.UTC, LocalDate(2026, 11, 30))
        assertThat(series.getValue(DayOfWeek.MONDAY).firstDate).isEqualTo(LocalDate(2026, 12, 7))
    }
    @Test
    fun `daily count is divided across provider rules`() {
        val rules = intervalWeekdaySeries(
            LocalDate(2026, 11, 27), SimpleRecurrence(RecurrenceFreq.Daily, 2, RecurrenceEnd.Count(4)), TimeZone.UTC,
        )
        assertThat(rules.keys).containsExactly(DayOfWeek.FRIDAY, DayOfWeek.SUNDAY, DayOfWeek.TUESDAY, DayOfWeek.THURSDAY)
        assertThat(rules.getValue(DayOfWeek.SUNDAY)).isEqualTo(
            WeekdaySeriesRule(LocalDate(2026, 11, 29), "FREQ=WEEKLY;INTERVAL=2;COUNT=1"),
        )
    }

    @Test
    fun `every two days partitions dates and shared count across weekdays`() {
        val projected = dailyWeekdayProjections(LocalDate(2026, 11, 27), 2)
        assertThat(projected.getValue(DayOfWeek.SUNDAY).firstDate).isEqualTo(LocalDate(2026, 11, 29))
        assertThat(projected.values.map { it.intervalWeeks }).containsExactly(2, 2, 2, 2, 2, 2, 2)
        assertThat(projected.values.sumOf { it.countWithin(4) }).isEqualTo(4)
        assertThat(projected.getValue(DayOfWeek.SUNDAY).countWithin(4)).isEqualTo(1)
    }

    @Test
    fun `interval divisible by seven reaches only its starting weekday`() {
        val projected = dailyWeekdayProjections(LocalDate(2026, 11, 27), 14)
        assertThat(projected.keys).containsExactly(DayOfWeek.FRIDAY)
        assertThat(projected.getValue(DayOfWeek.FRIDAY).intervalWeeks).isEqualTo(2)
        assertThat(projected.getValue(DayOfWeek.FRIDAY).countWithin(10)).isEqualTo(10)
    }

    @Test
    fun `biweekly weekdays share the original occurrence count`() {
        val projected = weeklyWeekdayProjections(
            LocalDate(2026, 11, 23),
            SimpleRecurrence(RecurrenceFreq.Weekly, interval = 2, byDays = setOf(DayOfWeek.MONDAY, DayOfWeek.FRIDAY)),
        )
        assertThat(projected.getValue(DayOfWeek.FRIDAY).firstDate).isEqualTo(LocalDate(2026, 11, 27))
        assertThat(projected.values.sumOf { it.countWithin(5) }).isEqualTo(5)
        assertThat(projected.getValue(DayOfWeek.MONDAY).countWithin(5)).isEqualTo(3)
        assertThat(projected.getValue(DayOfWeek.FRIDAY).countWithin(5)).isEqualTo(2)
    }

    @Test
    fun `start day outside weekly selection is a single occurrence`() {
        val projected = weeklyWeekdayProjections(
            LocalDate(2026, 11, 23),
            SimpleRecurrence(RecurrenceFreq.Weekly, byDays = setOf(DayOfWeek.FRIDAY)),
        )
        assertThat(projected.getValue(DayOfWeek.MONDAY).intervalWeeks).isNull()
        assertThat(projected.getValue(DayOfWeek.MONDAY).countWithin(5)).isEqualTo(1)
        assertThat(projected.getValue(DayOfWeek.FRIDAY).countWithin(5)).isEqualTo(4)
    }

    @Test
    fun `monthly firsts skip months missing the starting day`() {
        val result = calendarWeekdayFirsts(LocalDate(2026, 1, 31), SimpleRecurrence(RecurrenceFreq.Monthly))
        assertThat(result.getValue(DayOfWeek.SATURDAY)).isEqualTo(CalendarWeekdayFirst(LocalDate(2026, 1, 31), 0))
        assertThat(result.getValue(DayOfWeek.TUESDAY)).isEqualTo(CalendarWeekdayFirst(LocalDate(2026, 3, 31), 1))
        assertThat(result).hasSize(7)
    }

    @Test
    fun `yearly leap day skips non-leap years`() {
        val result = calendarWeekdayFirsts(LocalDate(2024, 2, 29), SimpleRecurrence(RecurrenceFreq.Yearly))
        assertThat(result.getValue(DayOfWeek.THURSDAY)).isEqualTo(CalendarWeekdayFirst(LocalDate(2024, 2, 29), 0))
        assertThat(result.getValue(DayOfWeek.TUESDAY)).isEqualTo(CalendarWeekdayFirst(LocalDate(2028, 2, 29), 1))
        assertThat(result).hasSize(7)
    }

    @Test
    fun `monthly count is a shared end date across weekday rules`() {
        val result = calendarWeekdaySeries(
            LocalDate(2026, 1, 31), SimpleRecurrence(RecurrenceFreq.Monthly, end = RecurrenceEnd.Count(3)), TimeZone.UTC,
        )
        assertThat(result.keys).containsExactly(DayOfWeek.SATURDAY, DayOfWeek.TUESDAY, DayOfWeek.SUNDAY)
        assertThat(result.getValue(DayOfWeek.TUESDAY).rrule)
            .isEqualTo("FREQ=MONTHLY;BYMONTHDAY=31;BYDAY=TU;UNTIL=20260531T235959Z")
    }

    @Test
    fun `monthly future period retains skipped dates and total count`() {
        val result = calendarWeekdaySeriesInPeriod(
            LocalDate(2026, 1, 31), SimpleRecurrence(RecurrenceFreq.Monthly, end = RecurrenceEnd.Count(3)),
            TimeZone.UTC, LocalDate(2026, 4, 1),
        )
        assertThat(result.keys).containsExactly(DayOfWeek.SUNDAY)
        assertThat(result.getValue(DayOfWeek.SUNDAY).firstDate).isEqualTo(LocalDate(2026, 5, 31))
    }

    @Test
    fun `yearly future period preserves leap-year phase`() {
        val result = calendarWeekdaySeriesInPeriod(
            LocalDate(2024, 2, 29), SimpleRecurrence(RecurrenceFreq.Yearly, end = RecurrenceEnd.Count(2)),
            TimeZone.UTC, LocalDate(2025, 1, 1),
        )
        assertThat(result.keys).containsExactly(DayOfWeek.TUESDAY)
        assertThat(result.getValue(DayOfWeek.TUESDAY).firstDate).isEqualTo(LocalDate(2028, 2, 29))
    }

    @Test
    fun `yearly projection retains leap day and shared count`() {
        val result = calendarWeekdaySeries(
            LocalDate(2024, 2, 29), SimpleRecurrence(RecurrenceFreq.Yearly, end = RecurrenceEnd.Count(2)), TimeZone.UTC,
        )
        assertThat(result.keys).containsExactly(DayOfWeek.THURSDAY, DayOfWeek.TUESDAY)
        assertThat(result.getValue(DayOfWeek.TUESDAY).rrule)
            .isEqualTo("FREQ=YEARLY;BYMONTH=2;BYMONTHDAY=29;BYDAY=TU;UNTIL=20280229T235959Z")
    }
}
