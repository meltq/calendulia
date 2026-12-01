package de.jeanlucmakiola.calendula.data.calendar

import de.jeanlucmakiola.calendula.domain.RecurringWriteScope
import de.jeanlucmakiola.calendula.domain.WeeklyActivityDetachedOccurrence
import de.jeanlucmakiola.calendula.domain.WeeklyActivityEditScope
import de.jeanlucmakiola.calendula.domain.WeeklyActivityPlanResult
import de.jeanlucmakiola.calendula.domain.WeeklyActivitySafety
import de.jeanlucmakiola.calendula.domain.WeeklyActivityStep
import de.jeanlucmakiola.calendula.domain.parseActivityGroupDescription
import de.jeanlucmakiola.calendula.domain.planWeeklyActivityDelete
import de.jeanlucmakiola.calendula.domain.resolvedZone
import de.jeanlucmakiola.calendula.domain.toEditForm
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

/** A group could not be verified or deleting its tail could orphan exceptions. */
class ActivityGroupUnsafeException : IllegalStateException("Activity requires review before deletion")

/** Null means this is an ordinary event and should use the existing delete path. */
suspend fun CalendarRepository.deleteWeeklyActivity(
    eventId: Long,
    beginMillis: Long,
    scope: RecurringWriteScope,
    selectedScheduleOnly: Boolean = false,
    deviceZone: TimeZone = TimeZone.currentSystemDefault(),
): ActivityWriteResult? {
    if (scope == RecurringWriteScope.ThisEvent) return null
    val detail = eventDetail(eventId)
    val description = parseActivityGroupDescription(detail.description.orEmpty())
    val groupId = description.groupId ?: return null
    val loaded = loadWeeklyActivity(detail, deviceZone)
    if (loaded is LoadedWeeklyActivity.Conflict && scope == RecurringWriteScope.AllEvents && !selectedScheduleOnly) {
        return deleteVerifiedActivityMembers(detail, loaded, deviceZone)
    }
    val group = loaded as? LoadedWeeklyActivity.Ready ?: throw ActivityGroupUnsafeException()
    val safety = group.periods.flatMap { it.members }.associate { member ->
        val state = activitySeriesSafety(member.eventId)
        member.eventId to WeeklyActivitySafety(state.hasExceptions, state.hasAdditionalDates)
    }
    val detached = activityDetachedOccurrences(detail.instance.calendarId, groupId).map { id ->
        val detachedDetail = eventDetail(id)
        WeeklyActivityDetachedOccurrence(
            id,
            detachedDetail.toEditForm(
                detachedDetail.instance.start.toEpochMilliseconds(),
                detachedDetail.instance.end.toEpochMilliseconds(),
                deviceZone,
            ),
        )
    }
    val eventForm = detail.toEditForm(
        detail.instance.start.toEpochMilliseconds(), detail.instance.end.toEpochMilliseconds(), deviceZone,
    )
    val originalMillis = description.originalOccurrenceMillis ?: detail.originalOccurrenceMillis ?: beginMillis
    val startDate = Instant.fromEpochMilliseconds(originalMillis)
        .toLocalDateTime(eventForm.resolvedZone(deviceZone)).date
    val editScope = if (scope == RecurringWriteScope.AllEvents) {
        WeeklyActivityEditScope.All
    } else {
        WeeklyActivityEditScope.Following(startDate)
    }
    val plan = planWeeklyActivityDelete(
        group.periods, group.selected.marker.periodId, editScope, safety, detached, deviceZone,
        selectedMemberOnly = if (selectedScheduleOnly) group.selectedMarker.memberId else null,
    )
    if (plan !is WeeklyActivityPlanResult.Ready) throw ActivityGroupUnsafeException()
    return writeActivity(detail.instance.calendarId, groupId, deviceZone.id, plan.steps)
}

/** Whole-activity deletion needs intact identities, not identical recurrence or shared fields. */
private suspend fun CalendarRepository.deleteVerifiedActivityMembers(
    selected: de.jeanlucmakiola.calendula.domain.EventDetail,
    conflict: LoadedWeeklyActivity.Conflict,
    zone: TimeZone,
): ActivityWriteResult {
    val selectedDescription = parseActivityGroupDescription(selected.description.orEmpty())
    val selectedMarker = selectedDescription.marker ?: throw ActivityGroupUnsafeException()
    val calendarId = selected.instance.calendarId
    val masters = conflict.memberIds.map { id ->
        val detail = eventDetail(id)
        id to detail.toEditForm(detail.instance.start.toEpochMilliseconds(), detail.instance.end.toEpochMilliseconds(), zone)
    }
    val parsed = masters.map { (_, form) -> parseActivityGroupDescription(form.description).marker ?: throw ActivityGroupUnsafeException() }
    if (parsed.isEmpty() || parsed.any { it.groupId != conflict.groupId } ||
        masters.map { it.first }.distinct().size != masters.size ||
        (!selected.isException && selectedDescription.originalOccurrenceMillis == null && masters.none { it.first == selected.instance.eventId }) ||
        parsed.none { it.periodId == selectedMarker.periodId && it.memberId == selectedMarker.memberId }
    ) throw ActivityGroupUnsafeException()
    for ((_, markers) in parsed.groupBy { it.periodId }) {
        val first = markers.first()
        if (markers.size != first.memberCount || markers.map { it.memberId }.distinct().size != markers.size ||
            markers.any { it.copy(memberId = first.memberId) != first }
        ) throw ActivityGroupUnsafeException()
    }
    val detached = activityDetachedOccurrences(calendarId, conflict.groupId).map { id ->
        val detail = eventDetail(id)
        val form = detail.toEditForm(detail.instance.start.toEpochMilliseconds(), detail.instance.end.toEpochMilliseconds(), zone)
        val marker = parseActivityGroupDescription(form.description).marker ?: throw ActivityGroupUnsafeException()
        if (parsed.none { it.periodId == marker.periodId && it.memberId == marker.memberId }) throw ActivityGroupUnsafeException()
        id to form
    }
    val steps = (masters + detached).map { (id, form) -> WeeklyActivityStep.Delete(id, form, allowExceptions = true) }
    return writeActivity(calendarId, conflict.groupId, zone.id, steps)
}
