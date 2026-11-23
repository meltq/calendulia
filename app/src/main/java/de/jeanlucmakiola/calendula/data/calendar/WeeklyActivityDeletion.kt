package de.jeanlucmakiola.calendula.data.calendar

import de.jeanlucmakiola.calendula.domain.RecurringWriteScope
import de.jeanlucmakiola.calendula.domain.WeeklyActivityDetachedOccurrence
import de.jeanlucmakiola.calendula.domain.WeeklyActivityEditScope
import de.jeanlucmakiola.calendula.domain.WeeklyActivityPlanResult
import de.jeanlucmakiola.calendula.domain.WeeklyActivitySafety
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
    val group = loadWeeklyActivity(detail, deviceZone) as? LoadedWeeklyActivity.Ready
        ?: throw ActivityGroupUnsafeException()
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
