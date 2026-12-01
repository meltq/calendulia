package de.jeanlucmakiola.calendula.domain

import kotlinx.datetime.DatePeriod
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import kotlinx.datetime.plus
import kotlinx.datetime.toJavaLocalDateTime
import java.util.UUID

/** Provider rule used to retain linked, non-repeating occurrences as a group. */
const val ONE_OFF_ACTIVITY_RULE = "FREQ=DAILY;COUNT=1"

/** One set of weekdays sharing the same wall-clock time range. */
data class WeeklyActivitySchedule(
    val days: Set<DayOfWeek>,
    val start: LocalTime,
    val end: LocalTime,
    val endsNextDay: Boolean = false,
    /** Stable series identity while editing an existing period. */
    val memberId: UUID? = null,
)

/** Duplicate ranges on any shared day would create indistinguishable events. */
fun hasDuplicateWeeklyTimes(rows: List<WeeklyActivitySchedule>): Boolean = rows.indices.any { i ->
    rows.drop(i + 1).any { other -> rows[i].days.any { it in other.days } && rows[i].start == other.start &&
        rows[i].end == other.end && rows[i].endsNextDay == other.endsNextDay }
}

data class ActivityScheduleSpec(
    val defaultStart: LocalTime,
    val defaultEnd: LocalTime,
    val defaultEndsNextDay: Boolean,
    val overrides: List<WeeklyActivitySchedule>,
)

fun encodeActivityScheduleSpec(form: EventForm, overrides: List<WeeklyActivitySchedule>): String {
    val default = "${form.start.time},${form.end.time},${if (form.end.date > form.start.date) 1 else 0}"
    val rows = overrides.map { row ->
        "${row.start},${row.end},${if (row.endsNextDay) 1 else 0},${row.days.sortedBy { it.ordinal }.joinToString("") { (it.ordinal + 1).toString() }}"
    }
    return (listOf(default) + rows).joinToString("|")
}

fun decodeActivityScheduleSpec(encoded: String): ActivityScheduleSpec? = runCatching {
    val rows = encoded.split('|').map { it.split(',') }
    require(rows.isNotEmpty() && rows.first().size == 3 && rows.drop(1).all { it.size == 4 })
    fun next(value: String): Boolean = when (value) { "0" -> false; "1" -> true; else -> error("invalid next-day flag") }
    val overrides = rows.drop(1).map { row ->
        val days = row[3].map { DayOfWeek.entries[it.digitToInt() - 1] }.toSet()
        require(days.isNotEmpty() && days.size == row[3].length)
        WeeklyActivitySchedule(days, LocalTime.parse(row[0]), LocalTime.parse(row[1]), next(row[2]))
    }
    require(!hasDuplicateWeeklyTimes(overrides))
    ActivityScheduleSpec(LocalTime.parse(rows[0][0]), LocalTime.parse(rows[0][1]), next(rows[0][2]), overrides)
}.getOrNull()

/** Restore the logical editor values from a member's occurrence. */
fun restoreRecurringActivityForm(occurrence: EventForm, marker: ActivityGroupMarker): EventForm? {
    val spec = marker.scheduleSpec?.let(::decodeActivityScheduleSpec) ?: return null
    val rule = marker.recurrence ?: return null
    val date = occurrence.start.date
    val endDate = if (spec.defaultEndsNextDay) date.plus(DatePeriod(days = 1)) else date
    return occurrence.copy(
        start = FormTime(LocalDateTime(date, spec.defaultStart)),
        end = FormTime(LocalDateTime(endDate, spec.defaultEnd)),
        rrule = if (marker.oneOff) null else rule,
        weeklySchedules = spec.overrides.map {
            if (date.dayOfWeek in it.days && it.start == occurrence.start.time && it.end == occurrence.end.time &&
                it.endsNextDay == (occurrence.end.date > occurrence.start.date)) it.copy(memberId = marker.memberId) else it
        },
    )
}

/** Fill weekdays without an override with the event's ordinary time range. */
fun weeklyActivitySchedulesWithDefault(
    form: EventForm,
    overrides: List<WeeklyActivitySchedule>,
): List<WeeklyActivitySchedule> {
    val assigned = overrides.flatMap { it.days }
    val remaining = DayOfWeek.entries.toSet() - assigned.toSet()
    if (remaining.isEmpty()) return overrides
    return overrides + WeeklyActivitySchedule(
        remaining,
        form.start.time,
        form.end.time,
        endsNextDay = form.end.date > form.start.date,
    )
}

/** Resolve the wall-clock range for one occurrence chosen by the recurrence. */
fun weeklyActivityTimeOn(
    form: EventForm,
    overrides: List<WeeklyActivitySchedule>,
    date: LocalDate,
): Pair<LocalDateTime, LocalDateTime> {
    return weeklyActivityTimesOn(form, overrides, date).single()
}

/** Resolve every scheduled time for a date, or the default if it has no overrides. */
fun weeklyActivityTimesOn(
    form: EventForm,
    overrides: List<WeeklyActivitySchedule>,
    date: LocalDate,
): List<Pair<LocalDateTime, LocalDateTime>> =
    weeklyActivitySchedulesWithDefault(form, overrides).filter { date.dayOfWeek in it.days }.map { schedule ->
    val endDate = if (schedule.endsNextDay) date.plus(DatePeriod(days = 1)) else date
    LocalDateTime(date, schedule.start) to LocalDateTime(endDate, schedule.end)
}

/** Build the member forms for the selected recurrence and weekday times. */
fun recurringActivityForms(
    form: EventForm,
    schedules: List<WeeklyActivitySchedule>,
    groupId: UUID,
    zone: kotlinx.datetime.TimeZone,
    periodId: UUID = UUID.randomUUID(),
    periodStart: LocalDate = form.start.date,
    endExclusive: LocalDate? = null,
    excludedDays: Set<DayOfWeek> = emptySet(),
    oneOff: Boolean = false,
): List<EventForm> {
    val originalRule = requireNotNull(form.rrule)
    require(decodeActivityScheduleSpec(encodeActivityScheduleSpec(form, schedules)) != null) { "Invalid or duplicate time ranges" }
    require(!oneOff || originalRule == ONE_OFF_ACTIVITY_RULE)
    val recurrence = requireNotNull(parseSimpleRecurrence(originalRule, zone))
    val rules = when (recurrence.freq) {
        RecurrenceFreq.Daily, RecurrenceFreq.Weekly -> intervalWeekdaySeriesInPeriod(form.start.date, recurrence, zone, periodStart, endExclusive)
        RecurrenceFreq.Monthly, RecurrenceFreq.Yearly -> calendarWeekdaySeriesInPeriod(form.start.date, recurrence, zone, periodStart, endExclusive)
    }.filterKeys { it !in excludedDays }
    val parsedDescription = parseActivityGroupDescription(form.description)
    val notes = parsedDescription.text
    val occurrences = rules.entries.sortedBy { it.value.firstDate }.flatMap { (_, rule) ->
        weeklyActivityTimesOn(form, schedules, rule.firstDate).map { span -> rule to span }
    }
    return occurrences.map { (rule, span) ->
        val (start, end) = span
        val marker = ActivityGroupMarker(
            groupId, periodId, UUID.randomUUID(), occurrences.size, periodStart, endExclusive,
            recurrence = originalRule, scheduleSpec = encodeActivityScheduleSpec(form, schedules),
            anchorDate = form.start.date.takeIf { it != periodStart },
            excludedDays = excludedDays,
            oneOff = oneOff,
            colorHex = parsedDescription.marker?.colorHex,
        )
        form.copy(
            start = FormTime(start), end = FormTime(end), rrule = rule.rrule,
            weeklySchedules = emptyList(), description = activityGroupDescription(notes, marker),
        )
    }
}

/** One provider master and its form at the master's own anchor. */
data class WeeklyActivityMember(val eventId: Long, val form: EventForm)

/** Why a set of provider rows cannot safely be edited as one activity. */
enum class WeeklyActivityConflict {
    MissingOrLegacyMarker,
    MissingOrDuplicateMember,
    UnsupportedRecurrence,
    OverlappingDays,
    DifferentSharedFields,
}

sealed interface WeeklyActivityAssessment {
    data class Ready(
        val marker: ActivityGroupMarker,
        val members: List<WeeklyActivityMember>,
        val schedules: List<WeeklyActivitySchedule>,
    ) : WeeklyActivityAssessment

    data class Conflict(val reason: WeeklyActivityConflict, val diagnostic: String? = null) : WeeklyActivityAssessment
}

/**
 * Validate a period before offering a group write. Callers supply every master
 * with the group UUID, including other periods, so a future-only split can keep
 * its earlier rows without making them part of later edits.
 */
fun assessWeeklyActivity(
    selected: ActivityGroupDescription,
    candidates: List<WeeklyActivityMember>,
    zone: kotlinx.datetime.TimeZone,
): WeeklyActivityAssessment {
    val marker = selected.marker ?: return WeeklyActivityAssessment.Conflict(WeeklyActivityConflict.MissingOrLegacyMarker)
    if (candidates.any {
            val description = parseActivityGroupDescription(it.form.description)
            description.groupId == marker.groupId && description.marker == null
        }
    ) return WeeklyActivityAssessment.Conflict(WeeklyActivityConflict.MissingOrLegacyMarker)
    val members = candidates.filter {
        val candidate = parseActivityGroupDescription(it.form.description).marker
        candidate?.groupId == marker.groupId && candidate.periodId == marker.periodId
    }
    val markers = members.map { requireNotNull(parseActivityGroupDescription(it.form.description).marker) }
    if (members.size != marker.memberCount ||
        members.map { it.eventId }.distinct().size != members.size ||
        markers.any { it.memberCount != marker.memberCount || it.startDate != marker.startDate || it.endExclusive != marker.endExclusive || it.recurrence != marker.recurrence || it.scheduleSpec != marker.scheduleSpec || it.anchorDate != marker.anchorDate || it.excludedDays != marker.excludedDays || it.oneOff != marker.oneOff || it.colorHex != marker.colorHex } ||
        markers.map { it.memberId }.distinct().size != members.size ||
        markers.none { it.memberId == marker.memberId }
    ) return WeeklyActivityAssessment.Conflict(WeeklyActivityConflict.MissingOrDuplicateMember)

    val reference = members.first().form
    fun shared(form: EventForm): EventForm = form.copy(
        start = reference.start,
        end = reference.end,
        rrule = null,
        weeklySchedules = emptyList(),
        description = parseActivityGroupDescription(form.description).text,
    )
    if (members.any { shared(it.form) != shared(reference) }) {
        return WeeklyActivityAssessment.Conflict(WeeklyActivityConflict.DifferentSharedFields)
    }

    if (marker.recurrence != null) {
        val spec = marker.scheduleSpec?.let(::decodeActivityScheduleSpec)
            ?: return WeeklyActivityAssessment.Conflict(WeeklyActivityConflict.UnsupportedRecurrence, "invalid schedule spec")
        val anchor = marker.anchorDate ?: marker.startDate
        val endDate = if (spec.defaultEndsNextDay) anchor.plus(DatePeriod(days = 1)) else anchor
        val base = reference.copy(
            start = FormTime(LocalDateTime(anchor, spec.defaultStart)),
            end = FormTime(LocalDateTime(endDate, spec.defaultEnd)),
            rrule = marker.recurrence,
        )
        val expected = runCatching { recurringActivityForms(base, spec.overrides, marker.groupId, base.resolvedZone(zone), periodStart = marker.startDate, endExclusive = marker.endExclusive, excludedDays = marker.excludedDays, oneOff = marker.oneOff) }
            .getOrNull() ?: return WeeklyActivityAssessment.Conflict(WeeklyActivityConflict.UnsupportedRecurrence, "cannot regenerate schedules")
        fun signature(form: EventForm): Triple<FormTime, FormTime, List<String>?> = Triple(
            form.start, form.end,
            form.rrule?.let { rule -> rruleParts(rule).filterNot { part ->
                part.key.equals("WKST", ignoreCase = true) && part.value.equals("MO", ignoreCase = true)
            }.map { part ->
                val value = if (part.key == "BYDAY") part.value.uppercase().split(',').sorted().joinToString(",") else part.value.uppercase()
                "${part.key}=$value"
            }.sorted() },
        )
        if (expected.map(::signature).toSet() != members.map { signature(it.form) }.toSet() || expected.size != members.size) {
            val actual = members.map { signature(it.form) }
            val generated = expected.map(::signature)
            return WeeklyActivityAssessment.Conflict(WeeklyActivityConflict.UnsupportedRecurrence,
                "signature mismatch: expected=${generated.size}, actual=${actual.size}, " +
                    "startTimesMatch=${generated.map { it.first.time }.sorted().toSet() == actual.map { it.first.time }.sorted().toSet()}, " +
                    "rulesMatch=${generated.map { it.third }.toSet() == actual.map { it.third }.toSet()}")
        }
        val selectedForm = members.first { parseActivityGroupDescription(it.form.description).marker?.memberId == marker.memberId }.form
        val rows = spec.overrides.map {
            if (selectedForm.start.date.dayOfWeek in it.days && it.start == selectedForm.start.time &&
                it.end == selectedForm.end.time && it.endsNextDay == (selectedForm.end.date > selectedForm.start.date))
                it.copy(memberId = marker.memberId) else it
        }
        return WeeklyActivityAssessment.Ready(marker, members, rows)
    }

    val schedules = members.map { member ->
        val form = member.form
        val rule = form.rrule?.let { parseSimpleRecurrence(it, form.resolvedZone(zone)) }
        val daySpan = form.end.date.toEpochDays() - form.start.date.toEpochDays()
        if (form.isAllDay || rule == null || rule.freq != RecurrenceFreq.Weekly ||
            rule.interval != 1 || rule.byDays.isEmpty() || form.start.date.dayOfWeek !in rule.byDays ||
            form.start.date != firstWeeklyDate(marker.startDate, rule.byDays) ||
            rule.end is RecurrenceEnd.Count ||
            daySpan !in 0L..1L || (daySpan == 0L && form.end.time <= form.start.time)
        ) return WeeklyActivityAssessment.Conflict(WeeklyActivityConflict.UnsupportedRecurrence, "legacy schedule shape")
        val periodEnd = marker.endExclusive
        val validEnd = if (periodEnd == null) {
            rule.end == RecurrenceEnd.Never
        } else {
            val until = (rule.end as? RecurrenceEnd.Until)?.date
            val next = firstWeeklyDate(periodEnd, rule.byDays)
            val last = (1..7).map { periodEnd.plus(DatePeriod(days = -it)) }
                .first { it.dayOfWeek in rule.byDays }
            until != null && until >= last && until < next
        }
        if (!validEnd) return WeeklyActivityAssessment.Conflict(WeeklyActivityConflict.UnsupportedRecurrence, "legacy schedule end")
        WeeklyActivitySchedule(
            rule.byDays, form.start.time, form.end.time, daySpan == 1L,
            requireNotNull(parseActivityGroupDescription(form.description).marker).memberId,
        )
    }
    if (hasDuplicateWeeklyTimes(schedules)) {
        return WeeklyActivityAssessment.Conflict(WeeklyActivityConflict.OverlappingDays)
    }
    return WeeklyActivityAssessment.Ready(marker, members, schedules)
}

/** The first matching day on or after [start]. */
fun firstWeeklyDate(start: kotlinx.datetime.LocalDate, days: Set<DayOfWeek>): kotlinx.datetime.LocalDate {
    require(days.isNotEmpty())
    var date = start
    while (date.dayOfWeek !in days) date = date.plus(DatePeriod(days = 1))
    return date
}

/** Apply a form or drag's wall-clock move/resize to every selected weekly row. */
fun shiftWeeklySchedules(
    schedules: List<WeeklyActivitySchedule>,
    original: EventForm,
    updated: EventForm,
): List<WeeklyActivitySchedule>? = runCatching {
    val startDelta = java.time.Duration.between(original.start.dateTime.toJavaLocalDateTime(), updated.start.dateTime.toJavaLocalDateTime())
    val endDelta = java.time.Duration.between(original.end.dateTime.toJavaLocalDateTime(), updated.end.dateTime.toJavaLocalDateTime())
    val monday = java.time.LocalDate.of(2024, 1, 1)
    schedules.map { row ->
        val start = monday.atTime(row.start.hour, row.start.minute, row.start.second, row.start.nanosecond).plus(startDelta)
        val end = monday.plusDays(if (row.endsNextDay) 1 else 0)
            .atTime(row.end.hour, row.end.minute, row.end.second, row.end.nanosecond).plus(endDelta)
        val startDayShift = java.time.temporal.ChronoUnit.DAYS.between(monday, start.toLocalDate())
        val durationDays = java.time.temporal.ChronoUnit.DAYS.between(start.toLocalDate(), end.toLocalDate())
        require(durationDays in 0L..1L && end > start)
        val shiftedDays = row.days.map { day ->
            val zeroBased = Math.floorMod(day.ordinal.toLong() + startDayShift, 7L).toInt()
            DayOfWeek.entries[zeroBased]
        }.toSet()
        row.copy(
            days = shiftedDays,
            start = LocalTime(start.hour, start.minute, start.second, start.nano),
            end = LocalTime(end.hour, end.minute, end.second, end.nano),
            endsNextDay = durationDays == 1L,
        )
    }
}.getOrNull()

/**
 * Construct the provider series for a weekly activity. The form's start date
 * is the first eligible date; no occurrence is created before it.
 */
fun weeklyActivityForms(
    form: EventForm,
    schedules: List<WeeklyActivitySchedule>,
    id: UUID,
    periodId: UUID = UUID.randomUUID(),
    memberIds: List<UUID> = schedules.map { it.memberId ?: UUID.randomUUID() },
    endExclusive: LocalDate? = null,
    zone: kotlinx.datetime.TimeZone = kotlinx.datetime.TimeZone.currentSystemDefault(),
): List<EventForm> {
    require(!form.isAllDay && schedules.isNotEmpty())
    require(schedules.size <= 32 && memberIds.size == schedules.size && memberIds.distinct().size == memberIds.size)
    require(!hasDuplicateWeeklyTimes(schedules))
    for (schedule in schedules) {
        require(schedule.days.isNotEmpty())
        require(schedule.endsNextDay || schedule.end > schedule.start)
    }
    val parsedDescription = parseActivityGroupDescription(form.description)
    val text = parsedDescription.text
    return schedules.mapIndexed { index, schedule ->
        val date = firstWeeklyDate(form.start.date, schedule.days)
        require(endExclusive == null || date < endExclusive)
        val endDate = if (schedule.endsNextDay) date.plus(DatePeriod(days = 1)) else date
        form.copy(
            weeklySchedules = emptyList(),
            start = FormTime(LocalDateTime(date, schedule.start)),
            end = FormTime(LocalDateTime(endDate, schedule.end)),
            rrule = SimpleRecurrence(
                RecurrenceFreq.Weekly,
                byDays = schedule.days,
                end = endExclusive?.let { RecurrenceEnd.Until(it.plus(DatePeriod(days = -1))) }
                    ?: RecurrenceEnd.Never,
            ).toRRule(zone),
            description = activityGroupDescription(text, ActivityGroupMarker(id, periodId, memberIds[index], schedules.size, form.start.date, endExclusive, colorHex = parsedDescription.marker?.colorHex)),
        )
    }
}
