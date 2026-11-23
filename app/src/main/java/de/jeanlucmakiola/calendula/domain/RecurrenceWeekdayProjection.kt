package de.jeanlucmakiola.calendula.domain

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.plus

/** Translate a daily or weekly recurrence by a whole number of days. */
fun shiftIntervalRecurrence(recurrence: SimpleRecurrence, days: Int): SimpleRecurrence? {
    if (recurrence.freq != RecurrenceFreq.Daily && recurrence.freq != RecurrenceFreq.Weekly) return null
    val shiftedDays = recurrence.byDays.map { DayOfWeek.entries[Math.floorMod(it.ordinal + days, 7)] }.toSet()
    val shiftedEnd = when (val end = recurrence.end) {
        RecurrenceEnd.Never -> end
        is RecurrenceEnd.Count -> end
        is RecurrenceEnd.Until -> RecurrenceEnd.Until(end.date.plus(days, DateTimeUnit.DAY))
    }
    return recurrence.copy(byDays = shiftedDays, end = shiftedEnd)
}

/** Translate a calendar rule only when every occurrence stays representable by the shifted anchor. */
fun shiftCalendarRecurrence(recurrence: SimpleRecurrence, anchor: LocalDate, days: Int): SimpleRecurrence? = runCatching {
    require(recurrence.freq == RecurrenceFreq.Monthly || recurrence.freq == RecurrenceFreq.Yearly)
    val start = java.time.LocalDate.parse(anchor.toString())
    val shifted = start.plusDays(days.toLong())
    val originalMonth = java.time.YearMonth.from(start)
    val shiftedMonth = java.time.YearMonth.from(shifted)
    val periods = if (recurrence.freq == RecurrenceFreq.Monthly) 4800 else 400
    for (period in 0 until periods) {
        val months = period.toLong() * recurrence.interval * if (recurrence.freq == RecurrenceFreq.Yearly) 12L else 1L
        val beforeMonth = originalMonth.plusMonths(months)
        val afterMonth = shiftedMonth.plusMonths(months)
        val before = if (start.dayOfMonth <= beforeMonth.lengthOfMonth()) beforeMonth.atDay(start.dayOfMonth).plusDays(days.toLong()) else null
        val after = if (shifted.dayOfMonth <= afterMonth.lengthOfMonth()) afterMonth.atDay(shifted.dayOfMonth) else null
        require(before == after)
    }
    val end = when (val value = recurrence.end) {
        RecurrenceEnd.Never -> value
        is RecurrenceEnd.Count -> value
        is RecurrenceEnd.Until -> RecurrenceEnd.Until(value.date.plus(days, DateTimeUnit.DAY))
    }
    recurrence.copy(end = end)
}.getOrNull()

/** One weekday's portion of an interval-based daily recurrence. */
data class DailyWeekdayProjection(
    val firstDate: LocalDate,
    /** Number of weeks between this weekday's occurrences. */
    val intervalWeeks: Int,
    /** Zero-based index of the first matching occurrence in the original rule. */
    val firstOccurrenceIndex: Int,
    /** Number of original occurrences between consecutive matches. */
    val occurrenceStride: Int,
)

/**
 * Partition a daily rule into exact weekday subsequences. Some weekdays never
 * occur when the interval is divisible by seven. The occurrence indices let
 * callers distribute a shared COUNT without counting it once per series.
 */
fun dailyWeekdayProjections(start: LocalDate, interval: Int): Map<DayOfWeek, DailyWeekdayProjection> {
    require(interval > 0)
    val stride = if (interval % 7 == 0) 1 else 7
    val weeks = interval / if (interval % 7 == 0) 7 else 1
    val result = linkedMapOf<DayOfWeek, DailyWeekdayProjection>()
    var date = start
    repeat(stride) { index ->
        result[date.dayOfWeek] = DailyWeekdayProjection(date, weeks, index, stride)
        if (index + 1 < stride) date = date.plus(interval, DateTimeUnit.DAY)
    }
    return result
}

/** Count occurrences belonging to this weekday in a finite logical series. */
fun DailyWeekdayProjection.countWithin(total: Int): Int {
    require(total >= 0)
    return if (total <= firstOccurrenceIndex) 0
    else 1 + (total - 1 - firstOccurrenceIndex) / occurrenceStride
}

/** A weekly rule's occurrences for one weekday; a null interval is one-off. */
data class WeeklyWeekdayProjection(
    val firstDate: LocalDate,
    val intervalWeeks: Int?,
    val firstOccurrenceIndex: Int,
    val occurrenceStride: Int,
) {
    fun countWithin(total: Int): Int {
        require(total >= 0)
        if (total <= firstOccurrenceIndex) return 0
        return if (intervalWeeks == null) 1 else 1 + (total - 1 - firstOccurrenceIndex) / occurrenceStride
    }
}

/** Partition weekly recurrence dates while retaining the original COUNT order. */
fun weeklyWeekdayProjections(start: LocalDate, recurrence: SimpleRecurrence): Map<DayOfWeek, WeeklyWeekdayProjection> {
    require(recurrence.freq == RecurrenceFreq.Weekly && recurrence.interval > 0)
    val selected = recurrence.byDays.ifEmpty { setOf(start.dayOfWeek) }
    val dates = recurrence.copy(end = RecurrenceEnd.Never).upcomingOccurrences(start, 15)
    return dates.withIndex().groupBy { it.value.dayOfWeek }.mapValues { (day, entries) ->
        WeeklyWeekdayProjection(
            firstDate = entries.first().value,
            intervalWeeks = recurrence.interval.takeIf { day in selected },
            firstOccurrenceIndex = entries.first().index,
            occurrenceStride = selected.size,
        )
    }
}

/** First date and logical occurrence index for a weekday in a calendar rule. */
data class CalendarWeekdayFirst(val date: LocalDate, val occurrenceIndex: Int)

/**
 * Discover reachable weekdays of a monthly or yearly rule. Gregorian dates
 * repeat every 400 years, so 4,800 months or 400 years cover a full cycle,
 * even when the interval skips some periods. Invalid dates are skipped.
 */
fun calendarWeekdayFirsts(start: LocalDate, recurrence: SimpleRecurrence): Map<DayOfWeek, CalendarWeekdayFirst> {
    require(recurrence.freq == RecurrenceFreq.Monthly || recurrence.freq == RecurrenceFreq.Yearly)
    require(recurrence.interval > 0)
    val month = java.time.YearMonth.of(start.year, start.monthNumber)
    val result = linkedMapOf<DayOfWeek, CalendarWeekdayFirst>()
    val limit = if (recurrence.freq == RecurrenceFreq.Monthly) 4800 else 400
    var occurrence = 0
    for (period in 0 until limit) {
        val offset = period.toLong() * recurrence.interval
        val current = if (recurrence.freq == RecurrenceFreq.Monthly) month.plusMonths(offset) else month.plusYears(offset)
        if (start.day > current.lengthOfMonth()) continue
        val date = LocalDate(current.year, current.monthValue, start.day)
        result.putIfAbsent(date.dayOfWeek, CalendarWeekdayFirst(date, occurrence))
        occurrence++
        if (result.size == 7) break
    }
    return result
}

/** A provider series anchored at its first logical occurrence. */
data class WeekdaySeriesRule(val firstDate: LocalDate, val rrule: String?)

/** Project daily and weekly rules into one exact series per reachable weekday. */
fun intervalWeekdaySeries(
    start: LocalDate,
    recurrence: SimpleRecurrence,
    zone: TimeZone,
): Map<DayOfWeek, WeekdaySeriesRule> {
    require(recurrence.freq == RecurrenceFreq.Daily || recurrence.freq == RecurrenceFreq.Weekly)
    val projections = if (recurrence.freq == RecurrenceFreq.Daily) {
        dailyWeekdayProjections(start, recurrence.interval).mapValues { (_, p) ->
            WeeklyWeekdayProjection(p.firstDate, p.intervalWeeks, p.firstOccurrenceIndex, p.occurrenceStride)
        }
    } else weeklyWeekdayProjections(start, recurrence)
    return projections.mapNotNull { (day, p) ->
        val end = when (val original = recurrence.end) {
            RecurrenceEnd.Never -> RecurrenceEnd.Never
            is RecurrenceEnd.Until -> if (p.firstDate > original.date) return@mapNotNull null else original
            is RecurrenceEnd.Count -> {
                val count = p.countWithin(original.times)
                if (count == 0) return@mapNotNull null
                RecurrenceEnd.Count(count)
            }
        }
        val rrule = p.intervalWeeks?.let { SimpleRecurrence(RecurrenceFreq.Weekly, it, end).toRRule(zone) }
        day to WeekdaySeriesRule(p.firstDate, rrule)
    }.toMap()
}

/** Bound a daily or weekly projection without shifting its recurrence phase. */
fun intervalWeekdaySeriesInPeriod(
    anchor: LocalDate,
    recurrence: SimpleRecurrence,
    zone: TimeZone,
    start: LocalDate,
    endExclusive: LocalDate? = null,
): Map<DayOfWeek, WeekdaySeriesRule> {
    require(start >= anchor && (endExclusive == null || endExclusive > start))
    return intervalWeekdaySeries(anchor, recurrence, zone).mapNotNull { (day, series) ->
        if (series.rrule == null) {
            if (series.firstDate >= start && (endExclusive == null || series.firstDate < endExclusive)) day to series else null
        } else {
            val rule = requireNotNull(parseSimpleRecurrence(series.rrule, zone))
            val first = java.time.LocalDate.parse(series.firstDate.toString())
            val wanted = java.time.LocalDate.parse(start.toString())
            val days = java.time.temporal.ChronoUnit.DAYS.between(first, wanted).coerceAtLeast(0)
            val step = rule.interval.toLong() * 7
            val skipped = (days + step - 1) / step
            val next = LocalDate.parse(first.plusDays(skipped * step).toString())
            if (endExclusive != null && next >= endExclusive) return@mapNotNull null
            val end = when (val value = rule.end) {
                RecurrenceEnd.Never -> if (endExclusive == null) value else RecurrenceEnd.Until(endExclusive.plus(-1, DateTimeUnit.DAY))
                is RecurrenceEnd.Until -> {
                    val limit = if (endExclusive == null) value.date else minOf(value.date, endExclusive.plus(-1, DateTimeUnit.DAY))
                    if (next > limit) return@mapNotNull null
                    RecurrenceEnd.Until(limit)
                }
                is RecurrenceEnd.Count -> {
                    if (skipped >= value.times) return@mapNotNull null
                    val remaining = value.times - skipped.toInt()
                    if (endExclusive == null) RecurrenceEnd.Count(remaining) else {
                        val untilDays = java.time.temporal.ChronoUnit.DAYS.between(java.time.LocalDate.parse(next.toString()), java.time.LocalDate.parse(endExclusive.toString()))
                        val within = ((untilDays - 1) / step + 1).coerceAtMost(remaining.toLong()).toInt()
                        RecurrenceEnd.Count(within)
                    }
                }
            }
            day to WeekdaySeriesRule(next, rule.copy(end = end).toRRule(zone))
        }
    }.toMap()
}

/** Project monthly and yearly rules with weekday filters and a shared end. */
fun calendarWeekdaySeries(
    start: LocalDate,
    recurrence: SimpleRecurrence,
    zone: TimeZone,
): Map<DayOfWeek, WeekdaySeriesRule> {
    require(recurrence.freq == RecurrenceFreq.Monthly || recurrence.freq == RecurrenceFreq.Yearly)
    val firsts = calendarWeekdayFirsts(start, recurrence)
    val end = when (val value = recurrence.end) {
        RecurrenceEnd.Never -> null
        is RecurrenceEnd.Until -> value.date
        is RecurrenceEnd.Count -> calendarOccurrenceAt(start, recurrence, value.times - 1)
    }
    val until = end?.let { SimpleRecurrence(RecurrenceFreq.Monthly, end = RecurrenceEnd.Until(it)).toRRule(zone).substringAfter(';', "") }
    return firsts.mapNotNull { (day, first) ->
        if (end != null && first.date > end) return@mapNotNull null
        val rule = buildString {
            append(if (recurrence.freq == RecurrenceFreq.Monthly) "FREQ=MONTHLY" else "FREQ=YEARLY")
            if (recurrence.interval > 1) append(";INTERVAL=${recurrence.interval}")
            if (recurrence.freq == RecurrenceFreq.Yearly) append(";BYMONTH=${start.monthNumber}")
            append(";BYMONTHDAY=${start.day};BYDAY=${RRULE_DAY_CODES.getValue(day)}")
            if (!until.isNullOrEmpty()) append(";$until")
        }
        day to WeekdaySeriesRule(first.date, rule)
    }.toMap()
}

/** Bound monthly or yearly projections while retaining their original phase. */
fun calendarWeekdaySeriesInPeriod(
    anchor: LocalDate,
    recurrence: SimpleRecurrence,
    zone: TimeZone,
    start: LocalDate,
    endExclusive: LocalDate? = null,
): Map<DayOfWeek, WeekdaySeriesRule> {
    require(start >= anchor && (endExclusive == null || endExclusive > start))
    val originalEnd = when (val end = recurrence.end) {
        RecurrenceEnd.Never -> null
        is RecurrenceEnd.Until -> end.date
        is RecurrenceEnd.Count -> calendarOccurrenceAt(anchor, recurrence, end.times - 1)
    }
    val periodEnd = endExclusive?.plus(-1, DateTimeUnit.DAY)
    val limit = if (originalEnd == null) periodEnd else if (periodEnd == null) originalEnd else minOf(originalEnd, periodEnd)
    val targetMonth = java.time.YearMonth.of(start.year, start.monthNumber)
    val monthsPerPeriod = recurrence.interval.toLong() * if (recurrence.freq == RecurrenceFreq.Yearly) 12L else 1L
    return calendarWeekdaySeries(anchor, recurrence, zone).mapNotNull { (day, series) ->
        val firstMonth = java.time.YearMonth.of(series.firstDate.year, series.firstDate.monthNumber)
        val distance = java.time.temporal.ChronoUnit.MONTHS.between(firstMonth, targetMonth).coerceAtLeast(0)
        val basePeriod = distance / monthsPerPeriod
        var next: LocalDate? = null
        for (offset in 0..4800) {
            val month = firstMonth.plusMonths((basePeriod + offset) * monthsPerPeriod)
            if (anchor.day > month.lengthOfMonth()) continue
            val date = LocalDate(month.year, month.monthValue, anchor.day)
            if (date >= start && date.dayOfWeek == day) { next = date; break }
        }
        val date = next ?: return@mapNotNull null
        if (limit != null && date > limit) return@mapNotNull null
        val parts = requireNotNull(series.rrule).split(';').filterNot { it.startsWith("UNTIL=") }
        val until = limit?.let { SimpleRecurrence(RecurrenceFreq.Monthly, end = RecurrenceEnd.Until(it)).toRRule(zone).substringAfter(';') }
        day to WeekdaySeriesRule(date, (parts + listOfNotNull(until)).joinToString(";"))
    }.toMap()
}

/** Find the indexed valid calendar occurrence using the 400-year cycle. */
private fun calendarOccurrenceAt(start: LocalDate, recurrence: SimpleRecurrence, index: Int): LocalDate {
    require(index >= 0 && recurrence.interval > 0)
    val length = if (recurrence.freq == RecurrenceFreq.Monthly) 4800 else 400
    fun gcd(a: Int, b: Int): Int = if (b == 0) a else gcd(b, a % b)
    val cycle = length / gcd(length, recurrence.interval % length)
    val origin = java.time.YearMonth.of(start.year, start.monthNumber)
    fun period(offset: Long): java.time.YearMonth =
        if (recurrence.freq == RecurrenceFreq.Monthly) origin.plusMonths(offset) else origin.plusYears(offset)
    val valid = (0 until cycle).filter { start.day <= period(it.toLong() * recurrence.interval).lengthOfMonth() }
    check(valid.isNotEmpty())
    val periodIndex = (index / valid.size).toLong() * cycle + valid[index % valid.size]
    val result = period(periodIndex * recurrence.interval)
    return LocalDate(result.year, result.monthValue, start.day)
}
