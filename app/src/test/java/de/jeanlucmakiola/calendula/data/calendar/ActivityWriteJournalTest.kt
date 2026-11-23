package de.jeanlucmakiola.calendula.data.calendar

import com.google.common.truth.Truth.assertThat
import de.jeanlucmakiola.calendula.domain.EventAttendee
import de.jeanlucmakiola.calendula.domain.EventForm
import de.jeanlucmakiola.calendula.domain.FormTime
import de.jeanlucmakiola.calendula.domain.WeeklyActivityStep
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.UtcOffset
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.util.UUID

class ActivityWriteJournalTest {
    @Test
    fun `journal round trips every operation and event field`() {
        val form = EventForm(
            calendarId = 12,
            title = "Morning 🗓",
            start = FormTime(LocalDateTime(2026, 10, 25, 2, 30), UtcOffset(hours = 2)),
            end = FormTime(LocalDateTime(2026, 10, 25, 2, 30), UtcOffset(hours = 1)),
            timezone = "Europe/Paris",
            location = "Home",
            description = "notes\nmore notes",
            reminders = listOf(5, 30),
            rrule = "FREQ=WEEKLY;BYDAY=SU",
            color = 0x12345678,
            colorKey = "key",
            attendees = listOf(EventAttendee("person@example.com", "A", true)),
        )
        val changed = form.copy(title = "Changed")
        val journal = ActivityWriteJournal(
            id = UUID.randomUUID(), calendarId = 12, groupId = UUID.randomUUID(), zoneId = "Europe/Paris",
            steps = listOf(
                WeeklyActivityStep.Create(form),
                WeeklyActivityStep.Update(12, form, changed),
                WeeklyActivityStep.Truncate(12, 12345, form, changed),
                WeeklyActivityStep.Delete(12, changed, allowExceptions = true),
                WeeklyActivityStep.Move(13, form, changed.copy(calendarId = 55)),
            ),
            nextStep = 2,
            inFlight = true,
        )
        assertThat(ActivityWriteJournalCodec.decode(ActivityWriteJournalCodec.encode(journal))).isEqualTo(journal)
    }

    @Test
    fun `invalid journal cannot be mistaken for an empty write`() {
        assertThrows<Exception> { ActivityWriteJournalCodec.decode("not-a-valid-journal") }
    }
}
