package de.jeanlucmakiola.calendula.domain

import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import java.util.UUID

/** A provider operation with enough pre-state to detect concurrent changes. */
sealed interface WeeklyActivityStep {
    data class Create(val form: EventForm) : WeeklyActivityStep
    data class Update(val eventId: Long, val original: EventForm, val updated: EventForm) : WeeklyActivityStep
    data class Truncate(
        val eventId: Long,
        val beginMillis: Long,
        val original: EventForm,
        val truncated: EventForm,
    ) : WeeklyActivityStep
    data class Delete(
        val eventId: Long,
        val original: EventForm,
        /** Explicit deletion includes the series' exceptions; replacement does not. */
        val allowExceptions: Boolean = false,
    ) : WeeklyActivityStep
    /** Move a complete provider row (including its exceptions) to another calendar. */
    data class Move(val eventId: Long, val original: EventForm, val updated: EventForm) : WeeklyActivityStep
}

data class WeeklyActivitySafety(val hasExceptions: Boolean, val hasAdditionalDates: Boolean)

data class WeeklyActivityDetachedOccurrence(val eventId: Long, val form: EventForm)

sealed interface WeeklyActivityEditScope {
    data object All : WeeklyActivityEditScope
    data class Following(val startDate: LocalDate) : WeeklyActivityEditScope
}

enum class WeeklyActivityPlanProblem {
    InvalidSchedule,
    UnknownMember,
    UnsupportedDates,
    ExceptionsNeedReview,
    MissingSafetyInformation,
}

/** Plan deletion of all schedules or one schedule over the requested periods. */
fun planWeeklyActivityDelete(
    periods: List<WeeklyActivityAssessment.Ready>,
    selectedPeriodId: UUID,
    scope: WeeklyActivityEditScope,
    safety: Map<Long, WeeklyActivitySafety>,
    detached: List<WeeklyActivityDetachedOccurrence>,
    deviceZone: TimeZone,
    selectedMemberOnly: UUID? = null,
): WeeklyActivityPlanResult {
    val sorted = periods.sortedBy { it.marker.startDate }
    val selectedIndex = sorted.indexOfFirst { it.marker.periodId == selectedPeriodId }
    if (selectedIndex < 0 || sorted.any { it.marker.groupId != sorted[selectedIndex].marker.groupId }) {
        return WeeklyActivityPlanResult.Blocked(WeeklyActivityPlanProblem.UnknownMember)
    }
    // Recurrence-aware periods are projected into weekday members rather than
    // one member per visible schedule. The legacy split/member logic cannot
    // safely truncate or relabel them.
    if (sorted.any { it.marker.recurrence != null }) {
        if (sorted.any { it.marker.recurrence == null }) {
            return WeeklyActivityPlanResult.Blocked(WeeklyActivityPlanProblem.UnsupportedDates)
        }
        if (selectedMemberOnly != null) {
            return planRecurringActivitySelectedDelete(sorted, selectedIndex, selectedMemberOnly, scope, safety, detached, deviceZone)
        }
        if (scope is WeeklyActivityEditScope.Following) {
            return planRecurringActivityDeleteFollowing(sorted, selectedIndex, scope.startDate, safety, detached, deviceZone)
        }
    }
    if (!safety.keys.containsAll(sorted.flatMap { it.members }.map { it.eventId })) {
        return WeeklyActivityPlanResult.Blocked(WeeklyActivityPlanProblem.MissingSafetyInformation)
    }
    val steps = mutableListOf<WeeklyActivityStep>()
    val deletedMembers = mutableSetOf<Pair<UUID, UUID>>()
    for ((index, period) in sorted.withIndex()) {
        if (scope is WeeklyActivityEditScope.Following && index < selectedIndex) continue
        val selectedMembers = period.members.filter { member ->
            selectedMemberOnly == null ||
                parseActivityGroupDescription(member.form.description).marker?.memberId == selectedMemberOnly
        }
        if (selectedMembers.isEmpty()) continue
        val split = scope is WeeklyActivityEditScope.Following && index == selectedIndex &&
            scope.startDate > period.marker.startDate
        if (split) {
            if (period.marker.endExclusive != null && scope.startDate >= period.marker.endExclusive) {
                return WeeklyActivityPlanResult.Blocked(WeeklyActivityPlanProblem.InvalidSchedule)
            }
            if (period.members.any { requireNotNull(safety[it.eventId]).hasExceptions || requireNotNull(safety[it.eventId]).hasAdditionalDates }) {
                return WeeklyActivityPlanResult.Blocked(WeeklyActivityPlanProblem.ExceptionsNeedReview)
            }
            val retainedSchedules = if (selectedMemberOnly == null) emptyList() else {
                period.schedules.filterNot { it.memberId == selectedMemberOnly }
            }
            if (retainedSchedules.isNotEmpty()) {
                val edited = period.members.first().form
                when (val result = planWeeklyActivityEdit(period, edited, retainedSchedules, scope, safety, deviceZone)) {
                    is WeeklyActivityPlanResult.Blocked -> return result
                    is WeeklyActivityPlanResult.Ready -> steps += result.steps
                }
            } else {
                val historical = period.members.filter { it.form.start.date < scope.startDate }
                for (member in period.members) {
                    if (member !in historical) {
                        steps += WeeklyActivityStep.Delete(member.eventId, member.form, allowExceptions = true)
                    } else {
                        val form = member.form
                        val rule = requireNotNull(form.rrule)
                        val zone = form.resolvedZone(deviceZone)
                        val days = requireNotNull(parseSimpleRecurrence(rule, zone)).byDays
                        val first = firstWeeklyDate(scope.startDate, days)
                        val begin = LocalDateTime(first, form.start.time).toInstant(zone).toEpochMilliseconds()
                        val cutoff = LocalDateTime(first.plus(DatePeriod(days = -1)), LocalTime(23, 59, 59))
                            .toInstant(zone).toEpochMilliseconds()
                        val truncated = form.copy(rrule = rruleTruncatedAt(rule, cutoff))
                        steps += WeeklyActivityStep.Truncate(member.eventId, begin, form, truncated)
                        val parsed = parseActivityGroupDescription(form.description)
                        val marker = requireNotNull(parsed.marker).copy(memberCount = historical.size, endExclusive = scope.startDate)
                        steps += WeeklyActivityStep.Update(member.eventId, truncated, truncated.copy(description = activityGroupDescription(parsed.text, marker)))
                    }
                }
            }
        } else {
            val survivors = period.members - selectedMembers.toSet()
            // Update the manifest before deleting a member so recovery can
            // distinguish a partial group from a fully applied change.
            if (survivors.isNotEmpty() && selectedMembers.size != period.members.size) {
                for (member in survivors) {
                    val parsed = parseActivityGroupDescription(member.form.description)
                    val marker = requireNotNull(parsed.marker).copy(memberCount = survivors.size)
                    val updated = member.form.copy(description = activityGroupDescription(parsed.text, marker))
                    steps += WeeklyActivityStep.Update(member.eventId, member.form, updated)
                }
            }
            selectedMembers.forEach { member ->
                val marker = requireNotNull(parseActivityGroupDescription(member.form.description).marker)
                deletedMembers += marker.periodId to marker.memberId
                steps += WeeklyActivityStep.Delete(member.eventId, member.form, allowExceptions = true)
            }
        }
    }
    for (occurrence in detached) {
        val parsed = parseActivityGroupDescription(occurrence.form.description)
        val marker = parsed.marker ?: return WeeklyActivityPlanResult.Blocked(WeeklyActivityPlanProblem.MissingSafetyInformation)
        if (parsed.originalOccurrenceMillis == null) return WeeklyActivityPlanResult.Blocked(WeeklyActivityPlanProblem.MissingSafetyInformation)
        if ((marker.periodId to marker.memberId) in deletedMembers) {
            steps += WeeklyActivityStep.Delete(occurrence.eventId, occurrence.form, allowExceptions = true)
        }
    }
    return WeeklyActivityPlanResult.Ready(steps)
}

private fun planRecurringActivitySelectedDelete(
    periods: List<WeeklyActivityAssessment.Ready>, selectedIndex: Int, selectedMemberId: UUID,
    scope: WeeklyActivityEditScope, safety: Map<Long, WeeklyActivitySafety>,
    detached: List<WeeklyActivityDetachedOccurrence>, deviceZone: TimeZone,
): WeeklyActivityPlanResult {
    val selected = periods[selectedIndex]
    val selectedMember = selected.members.firstOrNull { parseActivityGroupDescription(it.form.description).marker?.memberId == selectedMemberId }
        ?: return WeeklyActivityPlanResult.Blocked(WeeklyActivityPlanProblem.UnknownMember)
    val day = selectedMember.form.start.date.dayOfWeek
    val selectedSpec = decodeActivityScheduleSpec(selected.marker.scheduleSpec.orEmpty())
        ?: return WeeklyActivityPlanResult.Blocked(WeeklyActivityPlanProblem.UnsupportedDates)
    val selectedRow = selectedSpec.overrides.firstOrNull { day in it.days && it.start == selectedMember.form.start.time &&
        it.end == selectedMember.form.end.time && it.endsNextDay == (selectedMember.form.end.date > selectedMember.form.start.date) }
    val days = selectedRow?.days
        ?: (kotlinx.datetime.DayOfWeek.entries.toSet() - selectedSpec.overrides.flatMap { it.days }.toSet())
    val affected = periods.withIndex().filter { scope !is WeeklyActivityEditScope.Following || it.index >= selectedIndex }
    if (!safety.keys.containsAll(affected.flatMap { it.value.members }.map { it.eventId })) return WeeklyActivityPlanResult.Blocked(WeeklyActivityPlanProblem.MissingSafetyInformation)
    val ids = affected.map { it.value.marker.periodId }.toSet()
    if (detached.any { parseActivityGroupDescription(it.form.description).marker?.periodId in ids } ||
        affected.flatMap { it.value.members }.any { requireNotNull(safety[it.eventId]).let { s -> s.hasExceptions || s.hasAdditionalDates } }
    ) return WeeklyActivityPlanResult.Blocked(WeeklyActivityPlanProblem.ExceptionsNeedReview)
    val steps = mutableListOf<WeeklyActivityStep>()
    for ((index, period) in affected) {
        val marker = period.marker
        val spec = decodeActivityScheduleSpec(marker.scheduleSpec.orEmpty()) ?: return WeeklyActivityPlanResult.Blocked(WeeklyActivityPlanProblem.UnsupportedDates)
        val anchor = marker.anchorDate ?: marker.startDate
        val end = if (spec.defaultEndsNextDay) anchor.plus(DatePeriod(days = 1)) else anchor
        val base = period.members.first().form.copy(start = FormTime(LocalDateTime(anchor, spec.defaultStart)), end = FormTime(LocalDateTime(end, spec.defaultEnd)), rrule = marker.recurrence)
        val split = (scope as? WeeklyActivityEditScope.Following)?.startDate?.takeIf { index == selectedIndex && it > marker.startDate }
        if (split != null && marker.endExclusive != null && split >= marker.endExclusive) return WeeklyActivityPlanResult.Blocked(WeeklyActivityPlanProblem.InvalidSchedule)
        val remaining = if (selectedRow == null) spec.overrides else spec.overrides.mapNotNull { row ->
            val matching = row.start == selectedRow.start && row.end == selectedRow.end && row.endsNextDay == selectedRow.endsNextDay
            val retained = if (matching) row.days - days else row.days
            row.copy(days = retained).takeIf { retained.isNotEmpty() }
        }
        val excluded = marker.excludedDays + days.filter { dayToRemove -> remaining.none { dayToRemove in it.days } }
        val replacement = runCatching {
            val before = if (split != null) recurringActivityForms(base, spec.overrides, marker.groupId, base.resolvedZone(deviceZone), marker.periodId, marker.startDate, split, marker.excludedDays, oneOff = marker.oneOff) else emptyList()
            val after = recurringActivityForms(base, remaining, marker.groupId, base.resolvedZone(deviceZone), if (split == null) marker.periodId else UUID.randomUUID(), split ?: marker.startDate, marker.endExclusive, excluded, oneOff = marker.oneOff)
            before + after
        }.getOrNull() ?: return WeeklyActivityPlanResult.Blocked(WeeklyActivityPlanProblem.InvalidSchedule)
        steps += replacement.map(WeeklyActivityStep::Create)
        steps += period.members.map { WeeklyActivityStep.Delete(it.eventId, it.form) }
    }
    return WeeklyActivityPlanResult.Ready(steps)
}

private fun planRecurringActivityDeleteFollowing(
    periods: List<WeeklyActivityAssessment.Ready>,
    selectedIndex: Int,
    split: LocalDate,
    safety: Map<Long, WeeklyActivitySafety>,
    detached: List<WeeklyActivityDetachedOccurrence>,
    deviceZone: TimeZone,
): WeeklyActivityPlanResult {
    val affected = periods.drop(selectedIndex)
    if (!safety.keys.containsAll(affected.flatMap { it.members }.map { it.eventId })) {
        return WeeklyActivityPlanResult.Blocked(WeeklyActivityPlanProblem.MissingSafetyInformation)
    }
    val periodIds = affected.map { it.marker.periodId }.toSet()
    if (detached.any { parseActivityGroupDescription(it.form.description).marker?.periodId in periodIds } ||
        affected.flatMap { it.members }.any { requireNotNull(safety[it.eventId]).let { state -> state.hasExceptions || state.hasAdditionalDates } }
    ) return WeeklyActivityPlanResult.Blocked(WeeklyActivityPlanProblem.ExceptionsNeedReview)
    val selected = affected.first()
    val marker = selected.marker
    if (marker.endExclusive != null && split >= marker.endExclusive) return WeeklyActivityPlanResult.Blocked(WeeklyActivityPlanProblem.InvalidSchedule)
    val historical = if (split > marker.startDate && selected.members.any { it.form.start.date < split }) {
        val spec = decodeActivityScheduleSpec(marker.scheduleSpec.orEmpty())
            ?: return WeeklyActivityPlanResult.Blocked(WeeklyActivityPlanProblem.UnsupportedDates)
        val anchor = marker.anchorDate ?: marker.startDate
        val end = if (spec.defaultEndsNextDay) anchor.plus(DatePeriod(days = 1)) else anchor
        val base = selected.members.first().form.copy(
            start = FormTime(LocalDateTime(anchor, spec.defaultStart)), end = FormTime(LocalDateTime(end, spec.defaultEnd)),
            rrule = marker.recurrence,
        )
        runCatching { recurringActivityForms(base, spec.overrides, marker.groupId, base.resolvedZone(deviceZone), marker.periodId, marker.startDate, split, marker.excludedDays, oneOff = marker.oneOff) }
            .getOrNull() ?: return WeeklyActivityPlanResult.Blocked(WeeklyActivityPlanProblem.InvalidSchedule)
    } else emptyList()
    return WeeklyActivityPlanResult.Ready(
        historical.map(WeeklyActivityStep::Create) + affected.flatMap { period -> period.members.map { WeeklyActivityStep.Delete(it.eventId, it.form) } },
    )
}

sealed interface WeeklyActivityPlanResult {
    data class Ready(val steps: List<WeeklyActivityStep>) : WeeklyActivityPlanResult
    data class Blocked(val reason: WeeklyActivityPlanProblem) : WeeklyActivityPlanResult
}

/** Plan an all-occurrences update of a recurrence-aware activity period. */
fun planRecurringActivityEdit(
    activity: WeeklyActivityAssessment.Ready,
    original: EventForm,
    edited: EventForm,
    schedules: List<WeeklyActivitySchedule>,
    safety: Map<Long, WeeklyActivitySafety>,
    deviceZone: TimeZone,
): WeeklyActivityPlanResult {
    val marker = activity.marker
    if (marker.recurrence == null) {
        return WeeklyActivityPlanResult.Blocked(WeeklyActivityPlanProblem.UnsupportedDates)
    }
    if (!safety.keys.containsAll(activity.members.map { it.eventId })) {
        return WeeklyActivityPlanResult.Blocked(WeeklyActivityPlanProblem.MissingSafetyInformation)
    }
    if (activity.members.any { requireNotNull(safety[it.eventId]).hasAdditionalDates }) {
        return WeeklyActivityPlanResult.Blocked(WeeklyActivityPlanProblem.UnsupportedDates)
    }
    val previous = decodeActivityScheduleSpec(marker.scheduleSpec.orEmpty())
        ?: return WeeklyActivityPlanResult.Blocked(WeeklyActivityPlanProblem.UnsupportedDates)
    val changedPattern = edited.rrule != (if (marker.oneOff) null else marker.recurrence) || schedules.map { it.copy(memberId = null) } != previous.overrides ||
        edited.start.time != previous.defaultStart || edited.end.time != previous.defaultEnd ||
        (edited.end.date > edited.start.date) != previous.defaultEndsNextDay || edited.timezone != original.timezone
    if (!changedPattern) {
        val steps = activity.members.mapNotNull { member ->
            val shared = applySharedActivityChanges(original, edited, member.form)
            val memberMarker = requireNotNull(parseActivityGroupDescription(shared.description).marker)
            val after = shared.copy(description = activityGroupDescription(parseActivityGroupDescription(shared.description).text, memberMarker))
            if (after == member.form) null else if (after.calendarId != member.form.calendarId) {
                WeeklyActivityStep.Move(member.eventId, member.form, after)
            } else WeeklyActivityStep.Update(member.eventId, member.form, after)
        }
        return WeeklyActivityPlanResult.Ready(steps)
    }
    if (activity.members.any { requireNotNull(safety[it.eventId]).hasExceptions }) {
        return WeeklyActivityPlanResult.Blocked(WeeklyActivityPlanProblem.ExceptionsNeedReview)
    }
    val anchor = marker.anchorDate ?: marker.startDate
    val endDate = if (edited.end.date > edited.start.date) anchor.plus(DatePeriod(days = 1)) else anchor
    val base = edited.copy(
        start = FormTime(LocalDateTime(anchor, edited.start.time)),
        end = FormTime(LocalDateTime(endDate, edited.end.time)),
        rrule = edited.rrule ?: ONE_OFF_ACTIVITY_RULE,
    )
    val forms = runCatching { recurringActivityForms(base, schedules, marker.groupId, base.resolvedZone(deviceZone), marker.periodId, marker.startDate, marker.endExclusive, marker.excludedDays, oneOff = edited.rrule == null) }
        .getOrNull() ?: return WeeklyActivityPlanResult.Blocked(WeeklyActivityPlanProblem.InvalidSchedule)
    return WeeklyActivityPlanResult.Ready(
        forms.map(WeeklyActivityStep::Create) + activity.members.map { WeeklyActivityStep.Delete(it.eventId, it.form) },
    )
}

/** Replace one period with its history and an edited future period. */
fun planRecurringActivityFollowing(
    activity: WeeklyActivityAssessment.Ready,
    edited: EventForm,
    schedules: List<WeeklyActivitySchedule>,
    split: LocalDate,
    safety: Map<Long, WeeklyActivitySafety>,
    deviceZone: TimeZone,
): WeeklyActivityPlanResult {
    val marker = activity.marker
    if (marker.recurrence == null || edited.rrule == null || split <= marker.startDate ||
        (marker.endExclusive != null && split >= marker.endExclusive)
    ) return WeeklyActivityPlanResult.Blocked(WeeklyActivityPlanProblem.UnsupportedDates)
    if (!safety.keys.containsAll(activity.members.map { it.eventId })) {
        return WeeklyActivityPlanResult.Blocked(WeeklyActivityPlanProblem.MissingSafetyInformation)
    }
    if (activity.members.any { requireNotNull(safety[it.eventId]).hasExceptions || requireNotNull(safety[it.eventId]).hasAdditionalDates }) {
        return WeeklyActivityPlanResult.Blocked(WeeklyActivityPlanProblem.ExceptionsNeedReview)
    }
    val spec = decodeActivityScheduleSpec(marker.scheduleSpec.orEmpty())
        ?: return WeeklyActivityPlanResult.Blocked(WeeklyActivityPlanProblem.UnsupportedDates)
    val anchor = marker.anchorDate ?: marker.startDate
    val oldEnd = if (spec.defaultEndsNextDay) anchor.plus(DatePeriod(days = 1)) else anchor
    val old = activity.members.first().form.copy(
        start = FormTime(LocalDateTime(anchor, spec.defaultStart)),
        end = FormTime(LocalDateTime(oldEnd, spec.defaultEnd)), rrule = marker.recurrence,
    )
    val newAnchor = if (edited.rrule == marker.recurrence) anchor else split
    val newEnd = if (edited.end.date > edited.start.date) newAnchor.plus(DatePeriod(days = 1)) else newAnchor
    val future = edited.copy(start = FormTime(LocalDateTime(newAnchor, edited.start.time)), end = FormTime(LocalDateTime(newEnd, edited.end.time)))
    val created = runCatching {
        val historical = if (activity.members.any { it.form.start.date < split }) {
            recurringActivityForms(old, spec.overrides, marker.groupId, old.resolvedZone(deviceZone), marker.periodId, marker.startDate, split, marker.excludedDays, oneOff = marker.oneOff)
        } else emptyList()
        val following = recurringActivityForms(future, schedules, marker.groupId, future.resolvedZone(deviceZone), periodStart = split, endExclusive = marker.endExclusive, excludedDays = marker.excludedDays)
        historical + following
    }.getOrNull() ?: return WeeklyActivityPlanResult.Blocked(WeeklyActivityPlanProblem.InvalidSchedule)
    return WeeklyActivityPlanResult.Ready(created.map(WeeklyActivityStep::Create) + activity.members.map { WeeklyActivityStep.Delete(it.eventId, it.form) })
}

/** Apply an activity-wide edit across its current and historical periods. */
fun planRecurringActivityAcrossPeriods(
    periods: List<WeeklyActivityAssessment.Ready>,
    selectedPeriodId: UUID,
    original: EventForm,
    edited: EventForm,
    scope: WeeklyActivityEditScope,
    safety: Map<Long, WeeklyActivitySafety>,
    deviceZone: TimeZone,
    selectedMemberId: UUID? = null,
): WeeklyActivityPlanResult {
    val sorted = periods.sortedBy { it.marker.startDate }
    val selected = sorted.indexOfFirst { it.marker.periodId == selectedPeriodId }
    if (selected < 0 || sorted.any { it.marker.recurrence == null || it.marker.groupId != sorted[selected].marker.groupId }) {
        return WeeklyActivityPlanResult.Blocked(WeeklyActivityPlanProblem.UnknownMember)
    }
    val selectedOriginal = selectedMemberId?.let { id -> original.weeklySchedules.singleOrNull { it.memberId == id } }
    if (selectedMemberId != null && selectedOriginal == null) return WeeklyActivityPlanResult.Blocked(WeeklyActivityPlanProblem.UnknownMember)
    val selectedEdited = selectedMemberId?.let { id -> edited.weeklySchedules.singleOrNull { it.memberId == id } }
    val patternChanged = original.rrule != edited.rrule || original.weeklySchedules != edited.weeklySchedules ||
        original.start.time != edited.start.time || original.end.time != edited.end.time ||
        (original.end.date > original.start.date) != (edited.end.date > edited.start.date)
    val steps = mutableListOf<WeeklyActivityStep>()
    for ((index, period) in sorted.withIndex()) {
        if (scope is WeeklyActivityEditScope.Following && index < selected) continue
        val old = restoreRecurringActivityForm(period.members.first().form, period.marker)
            ?: return WeeklyActivityPlanResult.Blocked(WeeklyActivityPlanProblem.UnsupportedDates)
        val shared = applySharedActivityChanges(original, edited, old)
        val target = if (selectedOriginal != null) {
            val remaining = old.weeklySchedules.mapNotNull { row ->
                val matchesTime = row.start == selectedOriginal.start && row.end == selectedOriginal.end &&
                    row.endsNextDay == selectedOriginal.endsNextDay
                val days = if (matchesTime) row.days - selectedOriginal.days else row.days
                if (days.isEmpty()) null else row.copy(days = days, memberId = null)
            }
            val replacement = selectedEdited?.copy(memberId = null)
            if (replacement != null && remaining.any { row -> row.start == replacement.start && row.end == replacement.end &&
                    row.endsNextDay == replacement.endsNextDay && row.days.any { it in replacement.days } })
                return WeeklyActivityPlanResult.Blocked(WeeklyActivityPlanProblem.InvalidSchedule)
            old.copy(weeklySchedules = remaining + listOfNotNull(replacement))
        } else if (patternChanged) {
            val date = old.start.date
            val end = if (edited.end.date > edited.start.date) date.plus(DatePeriod(days = 1)) else date
            shared.copy(start = FormTime(LocalDateTime(date, edited.start.time)), end = FormTime(LocalDateTime(end, edited.end.time)), rrule = edited.rrule, weeklySchedules = edited.weeklySchedules)
        } else shared.copy(weeklySchedules = old.weeklySchedules)
        val result = if (scope is WeeklyActivityEditScope.Following && index == selected && scope.startDate > period.marker.startDate) {
            planRecurringActivityFollowing(period, target, target.weeklySchedules, scope.startDate, safety, deviceZone)
        } else planRecurringActivityEdit(period, old, target, target.weeklySchedules, safety, deviceZone)
        when (result) {
            is WeeklyActivityPlanResult.Blocked -> return result
            is WeeklyActivityPlanResult.Ready -> steps += result.steps
        }
    }
    return WeeklyActivityPlanResult.Ready(steps)
}

/** Move every period of a daily or weekly activity by whole days. */
fun planRecurringActivityDayShift(
    periods: List<WeeklyActivityAssessment.Ready>, days: Int,
    safety: Map<Long, WeeklyActivitySafety>, deviceZone: TimeZone,
): WeeklyActivityPlanResult {
    if (periods.isEmpty()) return WeeklyActivityPlanResult.Blocked(WeeklyActivityPlanProblem.UnknownMember)
    if (!safety.keys.containsAll(periods.flatMap { it.members }.map { it.eventId })) {
        return WeeklyActivityPlanResult.Blocked(WeeklyActivityPlanProblem.MissingSafetyInformation)
    }
    if (periods.flatMap { it.members }.any { requireNotNull(safety[it.eventId]).let { s -> s.hasExceptions || s.hasAdditionalDates } }) {
        return WeeklyActivityPlanResult.Blocked(WeeklyActivityPlanProblem.ExceptionsNeedReview)
    }
    val steps = mutableListOf<WeeklyActivityStep>()
    for (period in periods) {
        val marker = period.marker
        val spec = decodeActivityScheduleSpec(marker.scheduleSpec.orEmpty()) ?: return WeeklyActivityPlanResult.Blocked(WeeklyActivityPlanProblem.UnsupportedDates)
        val original = marker.recurrence?.let { parseSimpleRecurrence(it, period.members.first().form.resolvedZone(deviceZone)) }
            ?: return WeeklyActivityPlanResult.Blocked(WeeklyActivityPlanProblem.UnsupportedDates)
        val oldAnchor = marker.anchorDate ?: marker.startDate
        val shifted = shiftIntervalRecurrence(original, days) ?: shiftCalendarRecurrence(original, oldAnchor, days)
            ?: return WeeklyActivityPlanResult.Blocked(WeeklyActivityPlanProblem.UnsupportedDates)
        val anchor = oldAnchor.plus(DatePeriod(days = days))
        val endDate = if (spec.defaultEndsNextDay) anchor.plus(DatePeriod(days = 1)) else anchor
        val base = period.members.first().form.copy(
            start = FormTime(LocalDateTime(anchor, spec.defaultStart)), end = FormTime(LocalDateTime(endDate, spec.defaultEnd)),
            rrule = shifted.toRRule(period.members.first().form.resolvedZone(deviceZone)),
        )
        fun shiftedDay(day: kotlinx.datetime.DayOfWeek) = kotlinx.datetime.DayOfWeek.entries[Math.floorMod(day.ordinal + days, 7)]
        val rows = spec.overrides.map { it.copy(days = it.days.map(::shiftedDay).toSet()) }
        val replacement = runCatching { recurringActivityForms(
            base, rows, marker.groupId, base.resolvedZone(deviceZone), marker.periodId,
            marker.startDate.plus(DatePeriod(days = days)), marker.endExclusive?.plus(DatePeriod(days = days)),
            marker.excludedDays.map(::shiftedDay).toSet(),
            oneOff = marker.oneOff,
        ) }.getOrNull() ?: return WeeklyActivityPlanResult.Blocked(WeeklyActivityPlanProblem.InvalidSchedule)
        steps += replacement.map(WeeklyActivityStep::Create)
        steps += period.members.map { WeeklyActivityStep.Delete(it.eventId, it.form) }
    }
    return WeeklyActivityPlanResult.Ready(steps)
}

/** Apply an edit to the selected and historical/future periods of one activity. */
fun planWeeklyActivityAcrossPeriods(
    periods: List<WeeklyActivityAssessment.Ready>,
    selectedPeriodId: UUID,
    original: EventForm,
    edited: EventForm,
    schedules: List<WeeklyActivitySchedule>,
    scope: WeeklyActivityEditScope,
    safety: Map<Long, WeeklyActivitySafety>,
    deviceZone: TimeZone,
    selectedMemberOnly: UUID? = null,
    changeSchedule: Boolean = true,
): WeeklyActivityPlanResult {
    val sorted = periods.sortedBy { it.marker.startDate }
    val index = sorted.indexOfFirst { it.marker.periodId == selectedPeriodId }
    if (index < 0 || sorted.any { it.marker.groupId != sorted[index].marker.groupId }) {
        return WeeklyActivityPlanResult.Blocked(WeeklyActivityPlanProblem.UnknownMember)
    }
    val chosen = selectedMemberOnly?.let { id -> schedules.singleOrNull { it.memberId == id } }
    if (selectedMemberOnly != null &&
        applySharedActivityChanges(original, edited, original) != original.copy(weeklySchedules = emptyList())
    ) return WeeklyActivityPlanResult.Blocked(WeeklyActivityPlanProblem.UnsupportedDates)
    if (selectedMemberOnly != null && chosen == null) {
        return WeeklyActivityPlanResult.Blocked(WeeklyActivityPlanProblem.UnknownMember)
    }
    val steps = mutableListOf<WeeklyActivityStep>()
    for ((periodIndex, period) in sorted.withIndex()) {
        if (scope is WeeklyActivityEditScope.Following && periodIndex < index) continue
        val oldIds = period.schedules.mapNotNull { it.memberId }.toSet()
        val desired = if (!changeSchedule) {
            period.schedules
        } else if (selectedMemberOnly == null) {
            schedules.map { row -> row.copy(memberId = row.memberId?.takeIf { it in oldIds }) }
        } else {
            period.schedules.map { row ->
                if (row.memberId == selectedMemberOnly) requireNotNull(chosen) else row
            }
        }
        val target = applySharedActivityChanges(original, edited, period.members.first().form)
        val periodScope = if (scope is WeeklyActivityEditScope.Following && periodIndex == index) {
            scope
        } else {
            WeeklyActivityEditScope.All
        }
        when (val plan = planWeeklyActivityEdit(period, target, desired, periodScope, safety, deviceZone)) {
            is WeeklyActivityPlanResult.Blocked -> return plan
            is WeeklyActivityPlanResult.Ready -> steps += plan.steps
        }
    }
    return WeeklyActivityPlanResult.Ready(steps)
}

/** Apply only user-edited shared fields, retaining older periods' other values. */
private fun applySharedActivityChanges(original: EventForm, edited: EventForm, target: EventForm): EventForm {
    val originalDescription = parseActivityGroupDescription(original.description)
    val editedDescription = parseActivityGroupDescription(edited.description)
    val targetDescription = parseActivityGroupDescription(target.description)
    val notes = if (editedDescription.text != originalDescription.text) editedDescription.text else targetDescription.text
    val colorChanged = editedDescription.marker?.colorHex != originalDescription.marker?.colorHex
    val marker = targetDescription.marker?.let {
        if (colorChanged) it.copy(colorHex = editedDescription.marker?.colorHex) else it
    }
    return target.copy(
        calendarId = if (edited.calendarId != original.calendarId) edited.calendarId else target.calendarId,
        title = if (edited.title != original.title) edited.title else target.title,
        timezone = if (edited.timezone != original.timezone) edited.timezone else target.timezone,
        location = if (edited.location != original.location) edited.location else target.location,
        description = if (marker != null) activityGroupDescription(notes, marker, targetDescription.originalOccurrenceMillis) else notes,
        reminders = if (edited.reminders != original.reminders) edited.reminders else target.reminders,
        availability = if (edited.availability != original.availability) edited.availability else target.availability,
        accessLevel = if (edited.accessLevel != original.accessLevel) edited.accessLevel else target.accessLevel,
        status = if (edited.status != original.status) edited.status else target.status,
        colorKey = if (edited.colorKey != original.colorKey) edited.colorKey else target.colorKey,
        color = if (edited.color != original.color) edited.color else target.color,
        attendees = if (edited.attendees != original.attendees) edited.attendees else target.attendees,
        weeklySchedules = emptyList(),
    )
}

/**
 * Plan an activity edit without writing to the provider. All input members are
 * master rows at their own anchors, not the occurrence from which the form was
 * opened. Existing member IDs identify rows that should keep their series IDs.
 */
fun planWeeklyActivityEdit(
    activity: WeeklyActivityAssessment.Ready,
    edited: EventForm,
    schedules: List<WeeklyActivitySchedule>,
    scope: WeeklyActivityEditScope,
    safety: Map<Long, WeeklyActivitySafety>,
    deviceZone: TimeZone,
    nextPeriodId: UUID = UUID.randomUUID(),
): WeeklyActivityPlanResult {
    fun blocked(reason: WeeklyActivityPlanProblem) = WeeklyActivityPlanResult.Blocked(reason)
    if (safety.keys.containsAll(activity.members.map { it.eventId }).not()) {
        return blocked(WeeklyActivityPlanProblem.MissingSafetyInformation)
    }
    if (activity.members.any { requireNotNull(safety[it.eventId]).hasAdditionalDates }) {
        return blocked(WeeklyActivityPlanProblem.UnsupportedDates)
    }
    if (edited.isAllDay || schedules.isEmpty() || schedules.size > 32 ||
        schedules.any { it.days.isEmpty() || (!it.endsNextDay && it.end <= it.start) } ||
        hasDuplicateWeeklyTimes(schedules)
    ) return blocked(WeeklyActivityPlanProblem.InvalidSchedule)

    val marker = activity.marker
    val previous = activity.members.associateBy {
        requireNotNull(parseActivityGroupDescription(it.form.description).marker).memberId
    }
    val ids = schedules.map { it.memberId ?: UUID.randomUUID() }
    if (ids.distinct().size != ids.size || schedules.any { it.memberId != null && it.memberId !in previous }) {
        return blocked(WeeklyActivityPlanProblem.UnknownMember)
    }
    val start = when (scope) {
        WeeklyActivityEditScope.All -> marker.startDate
        is WeeklyActivityEditScope.Following -> maxOf(scope.startDate, marker.startDate)
    }
    if (marker.endExclusive != null && start >= marker.endExclusive) {
        return blocked(WeeklyActivityPlanProblem.InvalidSchedule)
    }
    if (schedules.any { marker.endExclusive != null && firstWeeklyDate(start, it.days) >= marker.endExclusive }) {
        return blocked(WeeklyActivityPlanProblem.InvalidSchedule)
    }
    val zone = edited.resolvedZone(deviceZone)
    val base = edited.copy(start = FormTime(LocalDateTime(start, edited.start.time)))
    val following = scope is WeeklyActivityEditScope.Following && start > marker.startDate
    val desired = weeklyActivityForms(
        base, schedules, marker.groupId,
        periodId = if (following) nextPeriodId else marker.periodId,
        memberIds = ids,
        endExclusive = marker.endExclusive,
        zone = zone,
    )
    if (following) {
        // The provider can carry EXDATEs on a split, but not all modified or
        // detached exceptions. Never silently lose or move those changes.
        if (activity.members.any { requireNotNull(safety[it.eventId]).hasExceptions }) {
            return blocked(WeeklyActivityPlanProblem.ExceptionsNeedReview)
        }
        val historical = activity.members.filter { it.form.start.date < start }
        val steps = mutableListOf<WeeklyActivityStep>()
        desired.forEach { steps += WeeklyActivityStep.Create(it) }
        activity.members.forEach { member ->
            val original = member.form
            if (member !in historical) {
                steps += WeeklyActivityStep.Delete(member.eventId, original)
            } else {
                val rule = requireNotNull(original.rrule)
                val parsed = requireNotNull(parseSimpleRecurrence(rule, original.resolvedZone(deviceZone)))
                val firstFollowing = firstWeeklyDate(start, parsed.byDays)
                val memberZone = original.resolvedZone(deviceZone)
                val begin = LocalDateTime(firstFollowing, original.start.time).toInstant(memberZone).toEpochMilliseconds()
                val cutoff = LocalDateTime(firstFollowing.plus(DatePeriod(days = -1)), LocalTime(23, 59, 59))
                    .toInstant(memberZone).toEpochMilliseconds()
                val truncated = original.copy(rrule = rruleTruncatedAt(rule, cutoff))
                steps += WeeklyActivityStep.Truncate(member.eventId, begin, original, truncated)
                val oldMarker = requireNotNull(parseActivityGroupDescription(original.description).marker)
                val notes = parseActivityGroupDescription(original.description).text
                val revised = oldMarker.copy(memberCount = historical.size, endExclusive = start)
                steps += WeeklyActivityStep.Update(
                    member.eventId, truncated, truncated.copy(description = activityGroupDescription(notes, revised)),
                )
            }
        }
        return WeeklyActivityPlanResult.Ready(steps)
    }

    val previousSchedules = activity.schedules.associateBy { requireNotNull(it.memberId) }
    val creates = mutableListOf<WeeklyActivityStep>()
    val updates = mutableListOf<WeeklyActivityStep>()
    val deletes = mutableListOf<WeeklyActivityStep>()
    for ((index, target) in desired.withIndex()) {
        val id = ids[index]
        val existing = previous[id]
        if (existing == null) {
            creates += WeeklyActivityStep.Create(target)
            continue
        }
        val before = existing.form
        val oldSchedule = requireNotNull(previousSchedules[id])
        val sameSchedule = oldSchedule.copy(memberId = null) == schedules[index].copy(memberId = null) &&
            before.timezone == target.timezone
        if (!sameSchedule && requireNotNull(safety[existing.eventId]).hasExceptions) {
            return blocked(WeeklyActivityPlanProblem.ExceptionsNeedReview)
        }
        // Avoid rewriting a rule or its anchor for unrelated changes, which is
        // essential to retain the provider's exceptions and exclusions.
        val after = if (sameSchedule) target.copy(start = before.start, end = before.end, rrule = before.rrule) else target
        if (before != after) {
            updates += if (before.calendarId != after.calendarId) {
                WeeklyActivityStep.Move(existing.eventId, before, after)
            } else {
                WeeklyActivityStep.Update(existing.eventId, before, after)
            }
        }
    }
    for ((id, member) in previous) {
        if (id !in ids) {
            if (requireNotNull(safety[member.eventId]).hasExceptions) {
                return blocked(WeeklyActivityPlanProblem.ExceptionsNeedReview)
            }
            deletes += WeeklyActivityStep.Delete(member.eventId, member.form)
        }
    }
    return WeeklyActivityPlanResult.Ready(creates + updates + deletes)
}
