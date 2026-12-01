package de.jeanlucmakiola.calendula.data.calendar

import android.util.Log
import de.jeanlucmakiola.calendula.BuildConfig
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
    fun conflict(reason: String): LoadedWeeklyActivity.Conflict {
        if (BuildConfig.DEBUG) Log.d("ActivityDiagnostics", "Activity conflict: $reason; members=${ids.size}")
        return LoadedWeeklyActivity.Conflict(groupId, ids)
    }
    val marker = description.marker ?: return conflict("missing or legacy marker")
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
    if (byPeriod.containsKey(null)) return conflict("member missing marker")
    val periods = byPeriod.values.map { period ->
        val first = if (parseActivityGroupDescription(period.first().form.description).marker?.periodId == marker.periodId) description
            else parseActivityGroupDescription(period.first().form.description)
        when (val assessment = assessWeeklyActivity(first, period, deviceZone)) {
            is WeeklyActivityAssessment.Ready -> assessment
            is WeeklyActivityAssessment.Conflict -> return conflict("assessment=${assessment.reason}; diagnostic=${assessment.diagnostic}; period members=${period.size}; expected=${first.marker?.memberCount}")
        }
    }.sortedBy { it.marker.startDate }
    if (periods.zipWithNext().any { (before, after) ->
            before.marker.endExclusive == null || before.marker.endExclusive > after.marker.startDate
        }
    ) return conflict("overlapping periods")
    val current = periods.singleOrNull { it.marker.periodId == marker.periodId }
        ?: return conflict("selected period missing")
    if (current.members.none {
            parseActivityGroupDescription(it.form.description).marker?.memberId == marker.memberId
        }
    ) return conflict("selected member missing")
    if (!selected.isException && description.originalOccurrenceMillis == null &&
        current.members.none { it.eventId == selected.instance.eventId }
    ) {
        return conflict("selected event missing")
    }
    return LoadedWeeklyActivity.Ready(current, marker, periods)
}
