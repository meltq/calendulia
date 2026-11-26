package de.jeanlucmakiola.calendula.data.calendar

import de.jeanlucmakiola.calendula.domain.EventGroupEdit
import de.jeanlucmakiola.calendula.domain.EventGroupWriteBackend
import de.jeanlucmakiola.calendula.domain.FormTime
import de.jeanlucmakiola.calendula.domain.GroupEventSpan
import de.jeanlucmakiola.calendula.domain.parseActivityGroupDescription
import de.jeanlucmakiola.calendula.domain.resolvedZone
import de.jeanlucmakiola.calendula.domain.toEditForm
import kotlinx.coroutines.flow.first
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

/** Resolves original occurrences by event ID and start, not transient instance ID. */
internal class CalendarEventGroupWriteBackend(
    private val repository: CalendarRepository,
    changes: List<EventGroupEdit>,
    private val deviceZone: TimeZone,
) : EventGroupWriteBackend {
    private val originals = changes.associate { it.before.instanceId to it.before }

    override suspend fun current(instanceId: Long): GroupEventSpan? {
        val expected = originals[instanceId] ?: return null
        val start = Instant.fromEpochMilliseconds(Math.multiplyExact(expected.start, 60_000))
        val end = Instant.fromEpochMilliseconds(Math.multiplyExact(expected.end, 60_000))
        val occurrence = repository.eventOccurrences(expected.eventId, start..end)
            .singleOrNull { it.eventId == expected.eventId && it.start == start } ?: return null
        val calendar = repository.calendars().first().singleOrNull { it.id == occurrence.calendarId } ?: return null
        if (!calendar.canModifyContents || calendar.isManaged || occurrence.isAllDay) return null
        if (occurrence.start.toEpochMilliseconds() % 60_000L != 0L || occurrence.end.toEpochMilliseconds() % 60_000L != 0L) return null
        return GroupEventSpan(instanceId, occurrence.start.toEpochMilliseconds() / 60_000, occurrence.end.toEpochMilliseconds() / 60_000, occurrence.eventId)
    }

    override suspend fun write(change: EventGroupEdit): GroupEventSpan {
        val before = change.before
        val detail = repository.eventDetail(before.eventId)
        val startMillis = Math.multiplyExact(before.start, 60_000)
        val endMillis = Math.multiplyExact(before.end, 60_000)
        val original = detail.toEditForm(startMillis, endMillis, deviceZone)
        val zone = original.resolvedZone(deviceZone)
        val updated = original.copy(
            start = FormTime(Instant.fromEpochMilliseconds(Math.multiplyExact(change.after.start, 60_000)).toLocalDateTime(zone)),
            end = FormTime(Instant.fromEpochMilliseconds(Math.multiplyExact(change.after.end, 60_000)).toLocalDateTime(zone)),
        )
        val resultingId = if (!detail.rrule.isNullOrBlank() || parseActivityGroupDescription(detail.description.orEmpty()).groupId != null) {
            repository.updateOccurrence(before.eventId, startMillis, original, updated)
        } else {
            repository.updateEvent(before.eventId, original, updated)
            before.eventId
        }
        return change.after.copy(eventId = resultingId)
    }
}
