package de.jeanlucmakiola.calendula.data.calendar

import de.jeanlucmakiola.calendula.domain.ActivityGroupMarker
import de.jeanlucmakiola.calendula.domain.EventDetail
import de.jeanlucmakiola.calendula.domain.WeeklyActivityAssessment
import de.jeanlucmakiola.calendula.domain.WeeklyActivityMember
import de.jeanlucmakiola.calendula.domain.assessWeeklyActivity
import de.jeanlucmakiola.calendula.domain.parseActivityGroupDescription
import de.jeanlucmakiola.calendula.domain.toEditForm
import kotlinx.datetime.TimeZone

/** A selected period and every other period belonging to the same activity. */
internal sealed interface LoadedWeeklyActivity {
    data object NotGrouped : LoadedWeeklyActivity
    data class Ready(
        val selected: WeeklyActivityAssessment.Ready,
        val selectedMarker: ActivityGroupMarker,
        val periods: List<WeeklyActivityAssessment.Ready>,
    ) : LoadedWeeklyActivity
    data class Conflict(val groupId: java.util.UUID, val memberIds: List<Long>) : LoadedWeeklyActivity
}

/** Query provider masters directly, including hidden calendars and old periods. */
internal suspend fun CalendarRepository.loadWeeklyActivity(
    selected: EventDetail,
    deviceZone: TimeZone,
): LoadedWeeklyActivity {
    val description = parseActivityGroupDescription(selected.description.orEmpty())
    val groupId = description.groupId ?: return LoadedWeeklyActivity.NotGrouped
    val ids = activityGroupMembers(selected.instance.calendarId, groupId).distinct().sorted()
    val marker = description.marker ?: return LoadedWeeklyActivity.Conflict(groupId, ids)
    val members = ids.map { id ->
        val detail = eventDetail(id)
        WeeklyActivityMember(
            id,
            detail.toEditForm(
                detail.instance.start.toEpochMilliseconds(), detail.instance.end.toEpochMilliseconds(), deviceZone,
            ),
        )
    }
    val byPeriod = members.groupBy { parseActivityGroupDescription(it.form.description).marker?.periodId }
    if (byPeriod.containsKey(null)) return LoadedWeeklyActivity.Conflict(groupId, ids)
    val periods = byPeriod.values.map { period ->
        val first = if (parseActivityGroupDescription(period.first().form.description).marker?.periodId == marker.periodId) description
            else parseActivityGroupDescription(period.first().form.description)
        assessWeeklyActivity(first, period, deviceZone) as? WeeklyActivityAssessment.Ready
            ?: return LoadedWeeklyActivity.Conflict(groupId, ids)
    }.sortedBy { it.marker.startDate }
    if (periods.zipWithNext().any { (before, after) ->
            before.marker.endExclusive == null || before.marker.endExclusive > after.marker.startDate
        }
    ) return LoadedWeeklyActivity.Conflict(groupId, ids)
    val current = periods.singleOrNull { it.marker.periodId == marker.periodId }
        ?: return LoadedWeeklyActivity.Conflict(groupId, ids)
    if (current.members.none {
            parseActivityGroupDescription(it.form.description).marker?.memberId == marker.memberId
        }
    ) return LoadedWeeklyActivity.Conflict(groupId, ids)
    if (!selected.isException && description.originalOccurrenceMillis == null &&
        current.members.none { it.eventId == selected.instance.eventId }
    ) {
        return LoadedWeeklyActivity.Conflict(groupId, ids)
    }
    return LoadedWeeklyActivity.Ready(current, marker, periods)
}
