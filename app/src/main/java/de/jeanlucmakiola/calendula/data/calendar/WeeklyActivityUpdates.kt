package de.jeanlucmakiola.calendula.data.calendar

import de.jeanlucmakiola.calendula.domain.EventDetail
import de.jeanlucmakiola.calendula.domain.EventForm
import de.jeanlucmakiola.calendula.domain.FormTime
import de.jeanlucmakiola.calendula.domain.RecurringWriteScope
import de.jeanlucmakiola.calendula.domain.WeeklyActivityEditScope
import de.jeanlucmakiola.calendula.domain.WeeklyActivityPlanProblem
import de.jeanlucmakiola.calendula.domain.WeeklyActivityPlanResult
import de.jeanlucmakiola.calendula.domain.WeeklyActivitySafety
import de.jeanlucmakiola.calendula.domain.WeeklyActivityStep
import de.jeanlucmakiola.calendula.domain.parseActivityGroupDescription
import de.jeanlucmakiola.calendula.domain.planWeeklyActivityAcrossPeriods
import de.jeanlucmakiola.calendula.domain.planRecurringActivityAcrossPeriods
import de.jeanlucmakiola.calendula.domain.planRecurringActivityDayShift
import de.jeanlucmakiola.calendula.domain.restoreRecurringActivityForm
import de.jeanlucmakiola.calendula.domain.resolvedZone
import de.jeanlucmakiola.calendula.domain.shiftWeeklySchedules
import de.jeanlucmakiola.calendula.domain.toEditForm
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.datetime.toJavaLocalDateTime
import kotlinx.datetime.toKotlinLocalDateTime
import kotlin.time.Instant

internal class ActivityGroupEditException(val problem: WeeklyActivityPlanProblem?) :
    IllegalStateException("Activity cannot be changed safely")

/**
 * Apply the same activity-wide operation for the editor and timeline drags.
 * Returns null for an ordinary event or an occurrence-only change.
 */
internal suspend fun CalendarRepository.updateWeeklyActivity(
    detail: EventDetail,
    beginMillis: Long,
    original: EventForm,
    updated: EventForm,
    scope: RecurringWriteScope,
    selectedScheduleOnly: Boolean,
    deviceZone: TimeZone,
    expected: LoadedWeeklyActivity.Ready? = null,
): ActivityWriteResult? {
    if (scope == RecurringWriteScope.ThisEvent) return null
    val parsed = parseActivityGroupDescription(detail.description.orEmpty())
    if (parsed.groupId == null) return null
    val group = loadWeeklyActivity(detail, deviceZone) as? LoadedWeeklyActivity.Ready
        ?: throw ActivityGroupEditException(null)
    if (expected != null && expected.periods != group.periods) throw ActivityGroupEditException(null)
    val movingCalendar = updated.calendarId != original.calendarId
    if (movingCalendar && scope != RecurringWriteScope.AllEvents) {
        throw ActivityGroupEditException(WeeklyActivityPlanProblem.UnsupportedDates)
    }
    val safety = group.periods.flatMap { it.members }.associate { member ->
        val state = activitySeriesSafety(member.eventId)
        member.eventId to WeeklyActivitySafety(state.hasExceptions, state.hasAdditionalDates)
    }
    val plan = if (group.selected.marker.recurrence != null) {
        val logicalOriginal = restoreRecurringActivityForm(original, group.selected.marker)
            ?: throw ActivityGroupEditException(WeeklyActivityPlanProblem.UnsupportedDates)
        val moveOriginal = if (updated.weeklySchedules.isEmpty()) original else logicalOriginal
        val dayShift = java.time.temporal.ChronoUnit.DAYS.between(
            java.time.LocalDate.parse(original.start.date.toString()), java.time.LocalDate.parse(updated.start.date.toString()),
        )
        if (dayShift != 0L) {
            if (scope != RecurringWriteScope.AllEvents || selectedScheduleOnly || dayShift !in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong() ||
                moveOriginal.start.time != updated.start.time || moveOriginal.end.time != updated.end.time ||
                updated.copy(start = moveOriginal.start, end = moveOriginal.end) != moveOriginal ||
                java.time.temporal.ChronoUnit.DAYS.between(java.time.LocalDate.parse(moveOriginal.end.date.toString()), java.time.LocalDate.parse(updated.end.date.toString())) != dayShift
            ) throw ActivityGroupEditException(WeeklyActivityPlanProblem.UnsupportedDates)
            planRecurringActivityDayShift(group.periods, dayShift.toInt(), safety, deviceZone)
        } else {
        val logicalUpdated = if (updated.weeklySchedules.isEmpty()) {
            if (selectedScheduleOnly || updated.start.date != original.start.date || updated.end.date != original.end.date) {
                throw ActivityGroupEditException(WeeklyActivityPlanProblem.UnsupportedDates)
            }
            val startShift = java.time.Duration.between(original.start.dateTime.toJavaLocalDateTime(), updated.start.dateTime.toJavaLocalDateTime())
            val endShift = java.time.Duration.between(original.end.dateTime.toJavaLocalDateTime(), updated.end.dateTime.toJavaLocalDateTime())
            val rows = shiftWeeklySchedules(group.selected.schedules, original, updated)
                ?: throw ActivityGroupEditException(WeeklyActivityPlanProblem.InvalidSchedule)
            updated.copy(
                start = FormTime(logicalOriginal.start.dateTime.toJavaLocalDateTime().plus(startShift).toKotlinLocalDateTime()),
                end = FormTime(logicalOriginal.end.dateTime.toJavaLocalDateTime().plus(endShift).toKotlinLocalDateTime()),
                rrule = logicalOriginal.rrule, weeklySchedules = rows,
            )
        } else updated
        if (selectedScheduleOnly && (
                logicalUpdated.copy(weeklySchedules = logicalOriginal.weeklySchedules) != logicalOriginal ||
                    logicalUpdated.weeklySchedules.filterNot { it.memberId == group.selectedMarker.memberId } !=
                    logicalOriginal.weeklySchedules.filterNot { it.memberId == group.selectedMarker.memberId }
            )) throw ActivityGroupEditException(WeeklyActivityPlanProblem.UnsupportedDates)
        val originalMillis = parsed.originalOccurrenceMillis ?: detail.originalOccurrenceMillis ?: beginMillis
        val split = Instant.fromEpochMilliseconds(originalMillis).toLocalDateTime(original.resolvedZone(deviceZone)).date
        val editScope = if (scope == RecurringWriteScope.AllEvents) WeeklyActivityEditScope.All else WeeklyActivityEditScope.Following(split)
        planRecurringActivityAcrossPeriods(group.periods, group.selected.marker.periodId, logicalOriginal, logicalUpdated, editScope, safety, deviceZone,
            selectedMemberId = if (selectedScheduleOnly) group.selectedMarker.memberId else null)
        }
    } else {
        val rows = updated.weeklySchedules.ifEmpty { group.selected.schedules }
        val schedules = shiftWeeklySchedules(rows, original, updated)
            ?: throw ActivityGroupEditException(WeeklyActivityPlanProblem.InvalidSchedule)
        val scheduleChanged = (updated.weeklySchedules.isNotEmpty() && updated.weeklySchedules != group.selected.schedules) ||
            original.start != updated.start || original.end != updated.end
        val originalMillis = parsed.originalOccurrenceMillis ?: detail.originalOccurrenceMillis ?: beginMillis
        val startDate = Instant.fromEpochMilliseconds(originalMillis).toLocalDateTime(original.resolvedZone(deviceZone)).date
        val editScope = if (scope == RecurringWriteScope.AllEvents) WeeklyActivityEditScope.All else WeeklyActivityEditScope.Following(startDate)
        planWeeklyActivityAcrossPeriods(
            group.periods, group.selected.marker.periodId, original, updated, schedules, editScope, safety, deviceZone,
            selectedMemberOnly = if (selectedScheduleOnly) group.selectedMarker.memberId else null,
            changeSchedule = scheduleChanged,
        )
    }
    if (plan is WeeklyActivityPlanResult.Blocked) throw ActivityGroupEditException(plan.reason)
    val steps = (plan as WeeklyActivityPlanResult.Ready).steps.toMutableList()
    if (movingCalendar) {
        val targetCalendar = requireNotNull(updated.calendarId)
        val detached = activityDetachedOccurrences(detail.instance.calendarId, group.selected.marker.groupId)
        detached.forEach { id ->
            val event = eventDetail(id)
            val originalDetached = event.toEditForm(
                event.instance.start.toEpochMilliseconds(), event.instance.end.toEpochMilliseconds(), deviceZone,
            )
            steps += WeeklyActivityStep.Move(id, originalDetached, originalDetached.copy(calendarId = targetCalendar))
        }
    }
    return writeActivity(
        detail.instance.calendarId, group.selected.marker.groupId, deviceZone.id,
        steps,
    )
}
