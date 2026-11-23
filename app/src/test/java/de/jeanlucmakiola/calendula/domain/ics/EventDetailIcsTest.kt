package de.jeanlucmakiola.calendula.domain.ics

import com.google.common.truth.Truth.assertThat
import de.jeanlucmakiola.calendula.domain.ActivityGroupMarker
import de.jeanlucmakiola.calendula.domain.activityGroupDescription
import de.jeanlucmakiola.calendula.testDetail
import kotlinx.datetime.LocalDate
import org.junit.jupiter.api.Test
import java.util.UUID

class EventDetailIcsTest {
    @Test
    fun `sharing one occurrence leaves out the activity marker`() {
        val marker = ActivityGroupMarker(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), 2, LocalDate(2026, 11, 23))
        val detail = testDetail(description = activityGroupDescription("User notes", marker), rrule = "FREQ=WEEKLY;BYDAY=MO")
        val shared = detail.toShareIcsEvent()
        assertThat(shared.description).isEqualTo("User notes")
        assertThat(shared.recurrenceRule).isNull()
    }
}
