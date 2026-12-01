package de.jeanlucmakiola.calendula.data.calendar

import android.provider.CalendarContract
import com.google.common.truth.Truth.assertThat
import de.jeanlucmakiola.calendula.domain.EventResponse
import de.jeanlucmakiola.calendula.domain.EventStatus
import de.jeanlucmakiola.calendula.domain.isCrossedOut
import de.jeanlucmakiola.calendula.domain.isOutlined
import kotlin.time.Instant
import org.junit.jupiter.api.Test

class InstanceMapperTest {

    private fun reader(
        instanceId: Long = 10L,
        eventId: Long = 1L,
        calendarId: Long = 1L,
        title: String? = "Meet",
        begin: Long = 1_000_000_000L,
        end: Long = 1_000_003_600L,
        allDay: Int = 0,
        eventColor: Any? = null,
        calendarColor: Int = 0xFFAABBCC.toInt(),
        location: String? = null,
        selfAttendeeStatus: Int = CalendarContract.Attendees.ATTENDEE_STATUS_NONE,
        status: Int? = null,
        description: String? = null,
    ): MapColumnReader = MapColumnReader(
        InstanceProjection.IDX_INSTANCE_ID to instanceId,
        InstanceProjection.IDX_EVENT_ID to eventId,
        InstanceProjection.IDX_CALENDAR_ID to calendarId,
        InstanceProjection.IDX_TITLE to title,
        InstanceProjection.IDX_BEGIN to begin,
        InstanceProjection.IDX_END to end,
        InstanceProjection.IDX_ALL_DAY to allDay,
        InstanceProjection.IDX_EVENT_COLOR to eventColor,
        InstanceProjection.IDX_CALENDAR_COLOR to calendarColor,
        InstanceProjection.IDX_LOCATION to location,
        InstanceProjection.IDX_SELF_ATTENDEE_STATUS to selfAttendeeStatus,
        InstanceProjection.IDX_STATUS to status,
        InstanceProjection.IDX_DESCRIPTION to description,
    )

    @Test
    fun `activity marker color is used exactly for calendar instances`() {
        val marker = de.jeanlucmakiola.calendula.domain.ActivityGroupMarker(
            java.util.UUID.randomUUID(), java.util.UUID.randomUUID(), java.util.UUID.randomUUID(), 1,
            kotlinx.datetime.LocalDate(2026, 12, 1), colorHex = "226F54",
        )
        val description = de.jeanlucmakiola.calendula.domain.activityGroupDescription("Notes", marker)
        val event = requireNotNull(reader(description = description).toEventInstance())
        assertThat(event.color).isEqualTo(0xFF226F54.toInt())
        assertThat(event.exactColor).isTrue()
        assertThat(de.jeanlucmakiola.calendula.domain.parseActivityGroupDescription(description).text).isEqualTo("Notes")
    }

    @Test
    fun `happy path - non-allday event`() {
        val inst = reader().toEventInstance()
        assertThat(inst).isNotNull()
        assertThat(inst!!.title).isEqualTo("Meet")
        assertThat(inst.isAllDay).isFalse()
        assertThat(inst.start).isEqualTo(Instant.fromEpochMilliseconds(1_000_000_000L))
        assertThat(inst.end).isEqualTo(Instant.fromEpochMilliseconds(1_000_003_600L))
    }

    @Test
    fun `event color falls back to calendar color when null`() {
        val inst = reader(eventColor = null, calendarColor = 0xFF112233.toInt()).toEventInstance()
        assertThat(inst!!.color).isEqualTo(0xFF112233.toInt())
    }

    @Test
    fun `event color wins over calendar color when present`() {
        val inst = reader(
            eventColor = 0xFFDEADBE.toInt(),
            calendarColor = 0xFF112233.toInt(),
        ).toEventInstance()
        assertThat(inst!!.color).isEqualTo(0xFFDEADBE.toInt())
    }

    @Test
    fun `null title is left blank for the UI to fill in`() {
        val inst = reader(title = null).toEventInstance()
        assertThat(inst!!.title).isEmpty()
    }

    @Test
    fun `empty title is left blank for the UI to fill in`() {
        val inst = reader(title = "").toEventInstance()
        assertThat(inst!!.title).isEmpty()
    }

    @Test
    fun `dtend before dtstart drops the row`() {
        val inst = reader(begin = 2000L, end = 1000L).toEventInstance()
        assertThat(inst).isNull()
    }

    @Test
    fun `dtstart before unix epoch drops the row`() {
        val inst = reader(begin = -1L, end = 1000L).toEventInstance()
        assertThat(inst).isNull()
    }

    @Test
    fun `all-day flag 1 maps to true`() {
        val inst = reader(allDay = 1).toEventInstance()
        assertThat(inst!!.isAllDay).isTrue()
    }

    @Test
    fun `location passes through when present`() {
        val inst = reader(location = "Berlin").toEventInstance()
        assertThat(inst!!.location).isEqualTo("Berlin")
    }

    @Test
    fun `a declined invitation is marked, any other answer is not`() {
        assertThat(reader().toEventInstance()!!.isCrossedOut).isFalse()
        assertThat(
            reader(selfAttendeeStatus = CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED)
                .toEventInstance()!!.isCrossedOut,
        ).isTrue()
        listOf(
            CalendarContract.Attendees.ATTENDEE_STATUS_ACCEPTED,
            CalendarContract.Attendees.ATTENDEE_STATUS_TENTATIVE,
            CalendarContract.Attendees.ATTENDEE_STATUS_INVITED,
        ).forEach { status ->
            assertThat(reader(selfAttendeeStatus = status).toEventInstance()!!.isCrossedOut).isFalse()
        }
    }

    @Test
    fun `an unanswered invitation reads as invited, an answered one does not`() {
        assertThat(
            reader(selfAttendeeStatus = CalendarContract.Attendees.ATTENDEE_STATUS_INVITED)
                .toEventInstance()!!.response,
        ).isEqualTo(EventResponse.Invited)
        mapOf(
            CalendarContract.Attendees.ATTENDEE_STATUS_NONE to EventResponse.Going,
            CalendarContract.Attendees.ATTENDEE_STATUS_ACCEPTED to EventResponse.Going,
            // "Maybe" is still an answer, so it keeps the solid chip (#230).
            CalendarContract.Attendees.ATTENDEE_STATUS_TENTATIVE to EventResponse.Going,
            CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED to EventResponse.Declined,
        ).forEach { (status, expected) ->
            assertThat(reader(selfAttendeeStatus = status).toEventInstance()!!.response)
                .isEqualTo(expected)
        }
    }

    @Test
    fun `the event status is read, a missing one is confirmed`() {
        assertThat(reader().toEventInstance()!!.status).isEqualTo(EventStatus.Confirmed)
        assertThat(reader(status = CalendarContract.Events.STATUS_TENTATIVE).toEventInstance()!!.status)
            .isEqualTo(EventStatus.Tentative)
        assertThat(reader(status = CalendarContract.Events.STATUS_CANCELED).toEventInstance()!!.status)
            .isEqualTo(EventStatus.Cancelled)
    }

    @Test
    fun `a cancelled event is crossed out, a tentative one outlined`() {
        val cancelled = reader(status = CalendarContract.Events.STATUS_CANCELED).toEventInstance()!!
        val tentative = reader(status = CalendarContract.Events.STATUS_TENTATIVE).toEventInstance()!!
        assertThat(cancelled.isCrossedOut).isTrue()
        assertThat(cancelled.isOutlined).isFalse()
        assertThat(tentative.isCrossedOut).isFalse()
        assertThat(tentative.isOutlined).isTrue()
    }

    @Test
    fun `a cancelled unanswered invitation is crossed out rather than outlined`() {
        val event = reader(
            selfAttendeeStatus = CalendarContract.Attendees.ATTENDEE_STATUS_INVITED,
            status = CalendarContract.Events.STATUS_CANCELED,
        ).toEventInstance()!!
        assertThat(event.isCrossedOut).isTrue()
        assertThat(event.isOutlined).isFalse()
    }

    @Test
    fun `a cancelled one-off from the events table gets a negated id`() {
        val inst = reader(instanceId = 7L, eventId = 7L, status = CalendarContract.Events.STATUS_CANCELED)
            .toCancelledOneOff()
        assertThat(inst?.instanceId).isEqualTo(-7L)
        assertThat(inst?.eventId).isEqualTo(7L)
        assertThat(inst?.isCrossedOut).isTrue()
    }
}
