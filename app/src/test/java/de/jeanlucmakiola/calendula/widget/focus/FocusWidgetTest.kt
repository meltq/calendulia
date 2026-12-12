package de.jeanlucmakiola.calendula.widget.focus

import com.google.common.truth.Truth.assertThat
import de.jeanlucmakiola.calendula.data.prefs.PastEventDisplay
import de.jeanlucmakiola.calendula.domain.EventInstance
import de.jeanlucmakiola.calendula.ui.agenda.AgendaDay
import de.jeanlucmakiola.calendula.ui.agenda.AgendaRange
import de.jeanlucmakiola.calendula.widget.AgendaWidgetOptions
import de.jeanlucmakiola.calendula.widget.DaysWidgetData
import de.jeanlucmakiola.calendula.widget.WidgetSize
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

class FocusWidgetTest {
    private val now = Instant.parse("2026-10-21T12:00:00Z")
    private fun event(id: Long, start: Instant, end: Instant, allDay: Boolean = false) = EventInstance(
        id, id, 1, "e$id", start, end, allDay, 0, null,
    )
    private fun data(vararg days: AgendaDay) = DaysWidgetData.Ready(
        today = LocalDate(2026, 10, 21), firstDay = LocalDate(2026, 10, 21), lastDay = LocalDate(2026, 10, 27),
        days = days.toList(), weekStart = DayOfWeek.MONDAY, is24Hour = true, soften = true,
        options = AgendaWidgetOptions(AgendaRange.Week, WidgetSize.SMALL, true, PastEventDisplay.SHOW), now = now,
    )

    @Test fun `running then future events, without ended all-day or repeated entries`() {
        val ended = event(1, now - 2.hours, now)
        val running = event(2, now - 1.hours, now + 30.hours)
        val later = event(3, now + 2.hours, now + 3.hours)
        val allDay = event(4, now - 5.hours, now + 6.hours, allDay = true)
        val days = data(AgendaDay(LocalDate(2026, 10, 21), listOf(later, ended, running, allDay)),
            AgendaDay(LocalDate(2026, 10, 22), listOf(running)))
        assertThat(focusEvents(days).map { it.eventId }).containsExactly(2L, 3L).inOrder()
        assertThat(nextFocusBoundary(focusEvents(days), now)).isEqualTo(now + 2.hours)
    }

    @Test fun `when nothing is running, upcoming events remain visible and start refreshes widget`() {
        val future = event(1, now + 1.hours, now + 2.hours)
        val events = focusEvents(data(AgendaDay(LocalDate(2026, 10, 21), listOf(future))))
        assertThat(events.map { it.eventId }).containsExactly(1L)
        assertThat(nextFocusBoundary(events, now)).isEqualTo(future.start)
        assertThat(nextFocusBoundary(emptyList(), now)).isNull()
    }

    @Test fun `day divider follows local dates rather than UTC dates`() {
        val before = event(1, Instant.parse("2026-10-21T17:00:00Z"), Instant.parse("2026-10-21T18:00:00Z"))
        val after = event(2, Instant.parse("2026-10-21T19:00:00Z"), Instant.parse("2026-10-21T20:00:00Z"))
        assertThat(focusDayBreak(before, after, TimeZone.of("Asia/Kolkata"))).isTrue()
        assertThat(focusDayBreak(before, after, TimeZone.UTC)).isFalse()
    }

    @Test fun `overlapping activities are shown and refresh when either ends`() {
        val first = event(1, now - 2.hours, now + 3.hours)
        val second = event(2, now - 1.hours, now + 1.hours)
        val upcoming = event(3, now + 2.hours, now + 4.hours)
        val events = focusEvents(data(AgendaDay(LocalDate(2026, 10, 21), listOf(upcoming, second, first))))
        assertThat(events.map { it.eventId }).containsExactly(1L, 2L, 3L).inOrder()
        assertThat(nextFocusBoundary(events, now)).isEqualTo(second.end)
    }
}
