package de.jeanlucmakiola.calendula.domain

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import java.util.UUID
import kotlinx.datetime.LocalDate
import kotlinx.datetime.DayOfWeek

class ActivityGroupMarkerTest {
    private val id = UUID.fromString("8d8106c4-7f4d-4afd-a372-f229e69a41a2")

    @Test
    fun `notes including trailing newlines round trip`() {
        for (notes in listOf("", "Prepare for bed", "First line\n\n")) {
            assertThat(parseActivityGroupDescription(activityGroupDescription(notes, id)))
                .isEqualTo(ActivityGroupDescription(notes, id))
        }
    }

    @Test
    fun `ordinary or malformed notes are left alone`() {
        for (notes in listOf("A note", "[Calendulia group: invalid]", "[Calendulia group: $id]\nMore")) {
            assertThat(parseActivityGroupDescription(notes))
                .isEqualTo(ActivityGroupDescription(notes, null))
        }
    }

    @Test
    fun `versioned marker retains each identity`() {
        val marker = ActivityGroupMarker(id, UUID.randomUUID(), UUID.randomUUID(), 2, LocalDate(2026, 11, 23))
        assertThat(parseActivityGroupDescription(activityGroupDescription("Notes\n", marker)))
            .isEqualTo(ActivityGroupDescription("Notes\n", id, marker))
    }

    @Test
    fun `detached occurrence records its original instant`() {
        val marker = ActivityGroupMarker(id, UUID.randomUUID(), UUID.randomUUID(), 2, LocalDate(2026, 11, 23))
        assertThat(parseActivityGroupDescription(activityGroupDescription("Notes", marker, 123456789L)))
            .isEqualTo(ActivityGroupDescription("Notes", id, marker, 123456789L))
    }

    @Test
    fun `original recurrence and detached occurrence survive marker round trip`() {
        val marker = ActivityGroupMarker(
            id, UUID.randomUUID(), UUID.randomUUID(), 2, LocalDate(2026, 11, 23),
            recurrence = "FREQ=WEEKLY;INTERVAL=2;BYDAY=MO,FR;COUNT=10",
            scheduleSpec = "22:00,22:30,0", anchorDate = LocalDate(2026, 11, 1),
            excludedDays = setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY),
        )
        assertThat(parseActivityGroupDescription(activityGroupDescription("Notes", marker, 123456789L)))
            .isEqualTo(ActivityGroupDescription("Notes", id, marker, 123456789L))
    }

    @Test
    fun `marker is recognized when a calendar client adds a trailing newline`() {
        val marker = ActivityGroupMarker(id, UUID.randomUUID(), UUID.randomUUID(), 2, LocalDate(2026, 11, 23))
        assertThat(parseActivityGroupDescription(activityGroupDescription("Notes", marker) + "\r\n"))
            .isEqualTo(ActivityGroupDescription("Notes", id, marker))
    }
}
