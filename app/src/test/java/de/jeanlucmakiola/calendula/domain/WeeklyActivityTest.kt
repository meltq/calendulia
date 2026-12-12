package de.jeanlucmakiola.calendula.domain

import com.google.common.truth.Truth.assertThat
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.util.UUID

class WeeklyActivityTest {
    private val id = UUID.fromString("8d8106c4-7f4d-4afd-a372-f229e69a41a2")
    private val form = EventForm(
        calendarId = 1,
        start = FormTime(LocalDateTime(2026, 11, 23, 22, 0)),
        end = FormTime(LocalDateTime(2026, 11, 23, 22, 30)),
        description = "Notes",
    )

    @Test
    fun `exact color survives marker roundtrip and schedule regeneration`() {
        val row = WeeklyActivitySchedule(setOf(DayOfWeek.MONDAY), LocalTime(9, 0), LocalTime(10, 0))
        val initial = recurringActivityForms(form.copy(rrule = "FREQ=WEEKLY;BYDAY=MO"), listOf(row), id, TimeZone.UTC)
        val parsed = parseActivityGroupDescription(initial.first().description)
        val description = activityGroupDescription(parsed.text, requireNotNull(parsed.marker).copy(colorHex = "226F54"))
        assertThat(activityExactColor(description)).isEqualTo(0xFF226F54.toInt())
        assertThat(parseActivityGroupDescription(description).text).isEqualTo("Notes")
        val regenerated = recurringActivityForms(form.copy(rrule = "FREQ=WEEKLY;BYDAY=MO", description = description), listOf(row), id, TimeZone.UTC)
        assertThat(parseActivityGroupDescription(regenerated.first().description).marker?.colorHex).isEqualTo("226F54")
    }

    @Test
    fun `synced trailing whitespace preserves activity marker and color`() {
        val marker = ActivityGroupMarker(id, UUID.randomUUID(), UUID.randomUUID(), 1,
            LocalDate(2026, 11, 23), colorHex = "226F54")
        val encoded = activityGroupDescription("User notes", marker)
        for (suffix in listOf(" ", "  ", "\r\n", " \t\n")) {
            val parsed = parseActivityGroupDescription(encoded + suffix)
            assertThat(parsed.marker).isEqualTo(marker)
            assertThat(parsed.text).isEqualTo("User notes")
            assertThat(activityExactColor(encoded + suffix)).isEqualTo(0xFF226F54.toInt())
        }
        assertThat(parseActivityGroupDescription("$encoded\nadditional notes").marker).isNull()
    }

    @Test
    fun `editing activity color updates every linked member`() {
        val rows = listOf(WeeklyActivitySchedule(setOf(DayOfWeek.MONDAY, DayOfWeek.TUESDAY), LocalTime(9, 0), LocalTime(10, 0)))
        val base = form.copy(rrule = "FREQ=WEEKLY;BYDAY=MO,TU")
        val generated = recurringActivityForms(base, rows, id, TimeZone.UTC).map { member ->
            val parsed = parseActivityGroupDescription(member.description)
            member.copy(description = activityGroupDescription(parsed.text, requireNotNull(parsed.marker).copy(colorHex = "226F54")))
        }
        val members = generated.mapIndexed { index, member -> WeeklyActivityMember(index.toLong(), member) }
        val activity = assessWeeklyActivity(parseActivityGroupDescription(generated.first().description), members, TimeZone.UTC) as WeeklyActivityAssessment.Ready
        val original = base.copy(description = generated.first().description, color = 0xFF226F54.toInt())
        val parsed = parseActivityGroupDescription(original.description)
        val edited = original.copy(description = activityGroupDescription(parsed.text, requireNotNull(parsed.marker).copy(colorHex = "559972")), color = 0xFF559972.toInt())
        val safety = members.associate { it.eventId to WeeklyActivitySafety(false, false) }
        val plan = planRecurringActivityEdit(activity, original, edited, rows, safety, TimeZone.UTC) as WeeklyActivityPlanResult.Ready
        assertThat(plan.steps).hasSize(members.size)
        assertThat(plan.steps.map { parseActivityGroupDescription((it as WeeklyActivityStep.Update).updated.description).marker?.colorHex })
            .containsExactlyElementsIn(List(members.size) { "559972" })
    }

    @Test
    fun `google explicit default week start does not break activity`() {
        val rows = listOf(WeeklyActivitySchedule(setOf(DayOfWeek.MONDAY), LocalTime(9, 0), LocalTime(10, 0)))
        val forms = recurringActivityForms(form.copy(rrule = "FREQ=WEEKLY;BYDAY=MO"), rows, id, TimeZone.UTC)
        fun assess(suffix: String) = assessWeeklyActivity(
            parseActivityGroupDescription(forms.first().description),
            forms.mapIndexed { index, item -> WeeklyActivityMember(index.toLong(), item.copy(rrule = item.rrule + suffix)) },
            TimeZone.UTC,
        )
        assertThat(assess(";WKST=MO")).isInstanceOf(WeeklyActivityAssessment.Ready::class.java)
        assertThat(assess(";WKST=SU")).isInstanceOf(WeeklyActivityAssessment.Conflict::class.java)
    }

    @Test
    fun `one recurrence date can generate multiple independent times`() {
        val monday = setOf(DayOfWeek.MONDAY)
        val rows = listOf(
            WeeklyActivitySchedule(monday, LocalTime(9, 0), LocalTime(9, 30)),
            WeeklyActivitySchedule(monday, LocalTime(17, 0), LocalTime(18, 0)),
        )
        val recurring = form.copy(rrule = "FREQ=DAILY;COUNT=2")
        val members = recurringActivityForms(recurring, rows, id, TimeZone.UTC)
        assertThat(members.map { it.start.dateTime }).containsExactly(
            LocalDateTime(2026, 11, 23, 9, 0), LocalDateTime(2026, 11, 23, 17, 0),
            LocalDateTime(2026, 11, 24, 22, 0),
        ).inOrder()
        val selected = parseActivityGroupDescription(members[1].description)
        val assessment = assessWeeklyActivity(selected, members.mapIndexed { index, event -> WeeklyActivityMember(index.toLong(), event) }, TimeZone.UTC)
        assertThat(assessment).isInstanceOf(WeeklyActivityAssessment.Ready::class.java)
        val restored = requireNotNull(restoreRecurringActivityForm(members[1], requireNotNull(selected.marker)))
        assertThat(restored.weeklySchedules.map { it.memberId }).containsExactly(null, selected.marker!!.memberId).inOrder()
    }

    @Test
    fun `group metadata supports more than seven provider members`() {
        val rows = listOf(
            WeeklyActivitySchedule(DayOfWeek.entries.toSet(), LocalTime(9, 0), LocalTime(9, 30)),
            WeeklyActivitySchedule(DayOfWeek.entries.toSet(), LocalTime(17, 0), LocalTime(18, 0)),
        )
        val forms = recurringActivityForms(form.copy(rrule = "FREQ=DAILY;COUNT=7"), rows, id, TimeZone.UTC)
        assertThat(forms).hasSize(14)
        assertThat(forms.map { parseActivityGroupDescription(it.description).marker?.memberCount }).containsExactlyElementsIn(List(14) { 14 })
        val members = forms.mapIndexed { index, event -> WeeklyActivityMember(index.toLong(), event) }
        assertThat(assessWeeklyActivity(parseActivityGroupDescription(forms.last().description), members, TimeZone.UTC))
            .isInstanceOf(WeeklyActivityAssessment.Ready::class.java)
    }

    @Test
    fun `linked one-off times restore without showing a recurrence`() {
        val rows = listOf(
            WeeklyActivitySchedule(setOf(DayOfWeek.MONDAY), LocalTime(9, 0), LocalTime(9, 30)),
            WeeklyActivitySchedule(setOf(DayOfWeek.MONDAY), LocalTime(17, 0), LocalTime(18, 0)),
        )
        val forms = recurringActivityForms(form.copy(rrule = ONE_OFF_ACTIVITY_RULE), rows, id, TimeZone.UTC, oneOff = true)
        assertThat(forms).hasSize(2)
        val marker = requireNotNull(parseActivityGroupDescription(forms.first().description).marker)
        assertThat(marker.oneOff).isTrue()
        assertThat(restoreRecurringActivityForm(forms.first(), marker)?.rrule).isNull()
        val members = forms.mapIndexed { index, event -> WeeklyActivityMember(index.toLong(), event) }
        assertThat(assessWeeklyActivity(parseActivityGroupDescription(forms.first().description), members, TimeZone.UTC))
            .isInstanceOf(WeeklyActivityAssessment.Ready::class.java)
        val ready = assessWeeklyActivity(parseActivityGroupDescription(forms.first().description), members, TimeZone.UTC) as WeeklyActivityAssessment.Ready
        val safety = members.associate { it.eventId to WeeklyActivitySafety(false, false) }
        val delete = planWeeklyActivityDelete(listOf(ready), marker.periodId, WeeklyActivityEditScope.All,
            safety, emptyList(), TimeZone.UTC, selectedMemberOnly = marker.memberId) as WeeklyActivityPlanResult.Ready
        val survivors = delete.steps.filterIsInstance<WeeklyActivityStep.Create>().map { it.form }
        assertThat(survivors.map { it.start.time }).containsExactly(LocalTime(17, 0))
        assertThat(parseActivityGroupDescription(survivors.single().description).marker?.oneOff).isTrue()
    }

    @Test
    fun `unassigned weekdays use the event default time`() {
        val weekend = WeeklyActivitySchedule(
            setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY), LocalTime(23, 0), LocalTime(23, 30),
        )
        val schedules = weeklyActivitySchedulesWithDefault(form, listOf(weekend))
        assertThat(schedules.first()).isEqualTo(weekend)
        assertThat(schedules.last().days).containsExactly(
            DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY,
        )
        assertThat(schedules.last().start).isEqualTo(LocalTime(22, 0))
        assertThat(schedules.last().end).isEqualTo(LocalTime(22, 30))
    }

    @Test
    fun `recurrence selects dates while weekday overrides select times`() {
        val weekend = WeeklyActivitySchedule(
            setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY), LocalTime(23, 0), LocalTime(23, 30),
        )
        val recurrence = SimpleRecurrence(RecurrenceFreq.Daily, interval = 2, end = RecurrenceEnd.Count(4))
        val dates = recurrence.upcomingOccurrences(LocalDate(2026, 11, 27), 10)
        assertThat(dates).containsExactly(
            LocalDate(2026, 11, 27), LocalDate(2026, 11, 29),
            LocalDate(2026, 12, 1), LocalDate(2026, 12, 3),
        ).inOrder()
        val times = dates.map { weeklyActivityTimeOn(form, listOf(weekend), it).first.time }
        assertThat(times).containsExactly(LocalTime(22, 0), LocalTime(23, 0), LocalTime(22, 0), LocalTime(22, 0)).inOrder()
    }

    @Test
    fun `recurring forms use selected dates and preserve the shared rule`() {
        val originalRule = "FREQ=DAILY;INTERVAL=2;COUNT=4"
        val recurring = form.copy(
            start = FormTime(LocalDateTime(2026, 11, 27, 22, 0)),
            end = FormTime(LocalDateTime(2026, 11, 27, 22, 30)), rrule = originalRule,
        )
        val weekend = WeeklyActivitySchedule(setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY), LocalTime(23, 0), LocalTime(23, 30))
        val forms = recurringActivityForms(recurring, listOf(weekend), id, TimeZone.UTC)
        assertThat(forms.map { it.start.dateTime }).containsExactly(
            LocalDateTime(2026, 11, 27, 22, 0), LocalDateTime(2026, 11, 29, 23, 0),
            LocalDateTime(2026, 12, 1, 22, 0), LocalDateTime(2026, 12, 3, 22, 0),
        ).inOrder()
        assertThat(forms.map { parseActivityGroupDescription(it.description).marker?.recurrence })
            .containsExactly(originalRule, originalRule, originalRule, originalRule)
        val spec = decodeActivityScheduleSpec(requireNotNull(parseActivityGroupDescription(forms[0].description).marker?.scheduleSpec))
        assertThat(spec).isEqualTo(ActivityScheduleSpec(LocalTime(22, 0), LocalTime(22, 30), false, listOf(weekend)))
        val sunday = forms[1]
        val restored = requireNotNull(restoreRecurringActivityForm(sunday, requireNotNull(parseActivityGroupDescription(sunday.description).marker)))
        assertThat(restored.start.dateTime).isEqualTo(LocalDateTime(2026, 11, 29, 22, 0))
        assertThat(restored.rrule).isEqualTo(originalRule)
        assertThat(restored.weeklySchedules.map { it.copy(memberId = null) }).containsExactly(weekend)
        val members = forms.mapIndexed { index, event -> WeeklyActivityMember(index.toLong(), event) }
        val assessment = assessWeeklyActivity(parseActivityGroupDescription(forms[0].description), members, TimeZone.UTC)
        assertThat(assessment).isInstanceOf(WeeklyActivityAssessment.Ready::class.java)
        assertThat((assessment as WeeklyActivityAssessment.Ready).schedules).containsExactly(weekend)
        val reordered = members.map { member -> member.copy(form = member.form.copy(rrule = member.form.rrule?.split(';')?.reversed()?.joinToString(";"))) }
        assertThat(assessWeeklyActivity(parseActivityGroupDescription(forms[0].description), reordered, TimeZone.UTC))
            .isInstanceOf(WeeklyActivityAssessment.Ready::class.java)
        val changed = members.toMutableList()
        changed[0] = changed[0].copy(form = changed[0].form.copy(rrule = "FREQ=DAILY"))
        val conflict = assessWeeklyActivity(parseActivityGroupDescription(forms[0].description), changed, TimeZone.UTC) as WeeklyActivityAssessment.Conflict
        assertThat(conflict.reason).isEqualTo(WeeklyActivityConflict.UnsupportedRecurrence)
    }

    @Test
    fun `recurring activity edit preserves members for shared changes and blocks unsafe schedule changes`() {
        val recurring = form.copy(rrule = "FREQ=DAILY;COUNT=4")
        val rows = listOf(WeeklyActivitySchedule(setOf(DayOfWeek.SATURDAY), LocalTime(23, 0), LocalTime(23, 30)))
        val forms = recurringActivityForms(recurring, rows, id, TimeZone.UTC)
        val members = forms.mapIndexed { index, event -> WeeklyActivityMember(index.toLong(), event) }
        val activity = assessWeeklyActivity(parseActivityGroupDescription(forms[0].description), members, TimeZone.UTC) as WeeklyActivityAssessment.Ready
        val safety = members.associate { it.eventId to WeeklyActivitySafety(hasExceptions = true, hasAdditionalDates = false) }
        val shared = planRecurringActivityEdit(activity, recurring, recurring.copy(title = "Updated"), rows, safety, TimeZone.UTC)
        assertThat((shared as WeeklyActivityPlanResult.Ready).steps).hasSize(4)
        val changed = planRecurringActivityEdit(activity, recurring, recurring.copy(rrule = "FREQ=DAILY;INTERVAL=2"), rows, safety, TimeZone.UTC)
        assertThat(changed).isEqualTo(WeeklyActivityPlanResult.Blocked(WeeklyActivityPlanProblem.ExceptionsNeedReview))
        val deleteFollowing = planWeeklyActivityDelete(
            listOf(activity), activity.marker.periodId, WeeklyActivityEditScope.Following(LocalDate(2026, 11, 24)), safety, emptyList(), TimeZone.UTC,
        )
        assertThat(deleteFollowing).isEqualTo(WeeklyActivityPlanResult.Blocked(WeeklyActivityPlanProblem.ExceptionsNeedReview))
        val safe = members.associate { it.eventId to WeeklyActivitySafety(false, false) }
        val deletePlan = planWeeklyActivityDelete(
            listOf(activity), activity.marker.periodId, WeeklyActivityEditScope.Following(LocalDate(2026, 11, 25)), safe, emptyList(), TimeZone.UTC,
        ) as WeeklyActivityPlanResult.Ready
        assertThat(deletePlan.steps.filterIsInstance<WeeklyActivityStep.Create>().map { it.form.start.date })
            .containsExactly(LocalDate(2026, 11, 23), LocalDate(2026, 11, 24)).inOrder()
    }

    @Test
    fun `bounded recurring period retains its anchor and reloads`() {
        val recurring = form.copy(rrule = "FREQ=DAILY;INTERVAL=2;COUNT=8")
        val rows = listOf(WeeklyActivitySchedule(setOf(DayOfWeek.SATURDAY), LocalTime(23, 0), LocalTime(23, 30)))
        val forms = recurringActivityForms(
            recurring, rows, id, TimeZone.UTC,
            periodStart = LocalDate(2026, 11, 27), endExclusive = LocalDate(2026, 12, 3),
        )
        assertThat(forms.map { it.start.date }).containsExactly(LocalDate(2026, 11, 27), LocalDate(2026, 11, 29), LocalDate(2026, 12, 1)).inOrder()
        val marker = requireNotNull(parseActivityGroupDescription(forms.first().description).marker)
        assertThat(marker.anchorDate).isEqualTo(LocalDate(2026, 11, 23))
        val members = forms.mapIndexed { index, event -> WeeklyActivityMember(index.toLong(), event) }
        assertThat(assessWeeklyActivity(parseActivityGroupDescription(forms.first().description), members, TimeZone.UTC))
            .isInstanceOf(WeeklyActivityAssessment.Ready::class.java)
    }

    @Test
    fun `excluded weekdays remain absent after a group reload`() {
        val recurring = form.copy(rrule = "FREQ=DAILY;COUNT=7")
        val forms = recurringActivityForms(recurring, emptyList(), id, TimeZone.UTC, excludedDays = setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY))
        assertThat(forms).hasSize(5)
        val members = forms.mapIndexed { index, event -> WeeklyActivityMember(index.toLong(), event) }
        assertThat(assessWeeklyActivity(parseActivityGroupDescription(forms.first().description), members, TimeZone.UTC))
            .isInstanceOf(WeeklyActivityAssessment.Ready::class.java)
    }

    @Test
    fun `deleting selected weekend schedule excludes both weekend days`() {
        val recurring = form.copy(rrule = "FREQ=DAILY;COUNT=14")
        val weekend = WeeklyActivitySchedule(setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY), LocalTime(23, 0), LocalTime(23, 30))
        val forms = recurringActivityForms(recurring, listOf(weekend), id, TimeZone.UTC)
        val members = forms.mapIndexed { index, event -> WeeklyActivityMember(index.toLong(), event) }
        val activity = assessWeeklyActivity(parseActivityGroupDescription(forms.first().description), members, TimeZone.UTC) as WeeklyActivityAssessment.Ready
        val selected = members.first { it.form.start.date.dayOfWeek == DayOfWeek.SATURDAY }
        val memberId = requireNotNull(parseActivityGroupDescription(selected.form.description).marker).memberId
        val safety = members.associate { it.eventId to WeeklyActivitySafety(false, false) }
        val result = planWeeklyActivityDelete(listOf(activity), activity.marker.periodId, WeeklyActivityEditScope.All, safety, emptyList(), TimeZone.UTC, memberId) as WeeklyActivityPlanResult.Ready
        val created = result.steps.filterIsInstance<WeeklyActivityStep.Create>().map { it.form }
        assertThat(created).hasSize(5)
        assertThat(created.map { it.start.date.dayOfWeek }).doesNotContain(DayOfWeek.SATURDAY)
        assertThat(created.map { it.start.date.dayOfWeek }).doesNotContain(DayOfWeek.SUNDAY)
        assertThat(parseActivityGroupDescription(created.first().description).marker!!.excludedDays).containsExactly(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY)
    }

    @Test
    fun `editing selected weekend schedule preserves weekday times`() {
        val recurring = form.copy(rrule = "FREQ=DAILY;COUNT=7")
        val weekend = WeeklyActivitySchedule(setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY), LocalTime(23, 0), LocalTime(23, 30))
        val forms = recurringActivityForms(recurring, listOf(weekend), id, TimeZone.UTC)
        val members = forms.mapIndexed { index, event -> WeeklyActivityMember(index.toLong(), event) }
        val selected = members.first { it.form.start.date.dayOfWeek == DayOfWeek.SATURDAY }
        val parsed = parseActivityGroupDescription(selected.form.description)
        val marker = requireNotNull(parsed.marker)
        val activity = assessWeeklyActivity(parsed, members, TimeZone.UTC) as WeeklyActivityAssessment.Ready
        val original = requireNotNull(restoreRecurringActivityForm(selected.form, marker))
        val edited = original.copy(weeklySchedules = original.weeklySchedules.map { it.copy(start = LocalTime(21, 0), end = LocalTime(21, 30)) })
        val safety = members.associate { it.eventId to WeeklyActivitySafety(false, false) }
        val plan = planRecurringActivityAcrossPeriods(listOf(activity), marker.periodId, original, edited, WeeklyActivityEditScope.All, safety, TimeZone.UTC, marker.memberId) as WeeklyActivityPlanResult.Ready
        val formsAfter = plan.steps.filterIsInstance<WeeklyActivityStep.Create>().map { it.form }
        assertThat(formsAfter.filter { it.start.date.dayOfWeek in weekend.days }.map { it.start.time }).containsExactly(LocalTime(21, 0), LocalTime(21, 0))
        assertThat(formsAfter.filter { it.start.date.dayOfWeek !in weekend.days }.map { it.start.time }.toSet()).containsExactly(LocalTime(22, 0))
    }

    @Test
    fun `whole-day move shifts daily activity and weekday settings`() {
        val recurring = form.copy(rrule = "FREQ=DAILY;COUNT=7")
        val weekend = WeeklyActivitySchedule(setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY), LocalTime(23, 0), LocalTime(23, 30))
        val forms = recurringActivityForms(recurring, listOf(weekend), id, TimeZone.UTC)
        val members = forms.mapIndexed { index, event -> WeeklyActivityMember(index.toLong(), event) }
        val activity = assessWeeklyActivity(parseActivityGroupDescription(forms.first().description), members, TimeZone.UTC) as WeeklyActivityAssessment.Ready
        val safety = members.associate { it.eventId to WeeklyActivitySafety(false, false) }
        val plan = planRecurringActivityDayShift(listOf(activity), 1, safety, TimeZone.UTC) as WeeklyActivityPlanResult.Ready
        val moved = plan.steps.filterIsInstance<WeeklyActivityStep.Create>().map { it.form }
        assertThat(moved.map { it.start.date }).containsExactly(
            LocalDate(2026, 11, 24), LocalDate(2026, 11, 25), LocalDate(2026, 11, 26), LocalDate(2026, 11, 27),
            LocalDate(2026, 11, 28), LocalDate(2026, 11, 29), LocalDate(2026, 11, 30),
        ).inOrder()
        assertThat(moved.filter { it.start.time == LocalTime(23, 0) }.map { it.start.date.dayOfWeek })
            .containsExactly(DayOfWeek.SUNDAY, DayOfWeek.MONDAY)
    }

    @Test
    fun `future edit keeps historical dates and the original daily phase`() {
        val recurring = form.copy(rrule = "FREQ=DAILY;INTERVAL=2;COUNT=5")
        val rows = listOf(WeeklyActivitySchedule(setOf(DayOfWeek.SATURDAY), LocalTime(23, 0), LocalTime(23, 30)))
        val forms = recurringActivityForms(recurring, rows, id, TimeZone.UTC)
        val members = forms.mapIndexed { index, event -> WeeklyActivityMember(index.toLong(), event) }
        val activity = assessWeeklyActivity(parseActivityGroupDescription(forms[0].description), members, TimeZone.UTC) as WeeklyActivityAssessment.Ready
        val safety = members.associate { it.eventId to WeeklyActivitySafety(false, false) }
        val plan = planRecurringActivityFollowing(activity, recurring.copy(title = "Future"), rows, LocalDate(2026, 11, 27), safety, TimeZone.UTC)
        val created = (plan as WeeklyActivityPlanResult.Ready).steps.filterIsInstance<WeeklyActivityStep.Create>().map { it.form }
        assertThat(created.filter { it.title == "Future" }.map { it.start.date })
            .containsExactly(LocalDate(2026, 11, 27), LocalDate(2026, 11, 29), LocalDate(2026, 12, 1)).inOrder()
        assertThat(created.filter { it.title != "Future" }.map { it.start.date })
            .containsExactly(LocalDate(2026, 11, 23), LocalDate(2026, 11, 25)).inOrder()
        assertThat(created.map { parseActivityGroupDescription(it.description).marker!!.periodId }.distinct()).hasSize(2)
        val grouped = created.groupBy { parseActivityGroupDescription(it.description).marker!!.periodId }
        val periods = grouped.values.mapIndexed { group, values ->
            val periodMembers = values.mapIndexed { index, event -> WeeklyActivityMember((group * 10 + index).toLong(), event) }
            assessWeeklyActivity(parseActivityGroupDescription(values.first().description), periodMembers, TimeZone.UTC) as WeeklyActivityAssessment.Ready
        }
        val selected = periods.first { it.marker.startDate == LocalDate(2026, 11, 27) }
        val logical = requireNotNull(restoreRecurringActivityForm(selected.members.first().form, selected.marker))
        val allSafety = periods.flatMap { it.members }.associate { it.eventId to WeeklyActivitySafety(false, false) }
        val all = planRecurringActivityAcrossPeriods(periods, selected.marker.periodId, logical, logical.copy(title = "Everywhere"), WeeklyActivityEditScope.All, allSafety, TimeZone.UTC)
        assertThat((all as WeeklyActivityPlanResult.Ready).steps.filterIsInstance<WeeklyActivityStep.Update>()).hasSize(5)
    }

    @Test
    fun `creates weekday and weekend series from first eligible dates`() {
        val forms = weeklyActivityForms(form, listOf(
            WeeklyActivitySchedule(setOf(DayOfWeek.MONDAY, DayOfWeek.FRIDAY), LocalTime(22, 0), LocalTime(22, 30)),
            WeeklyActivitySchedule(setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY), LocalTime(23, 0), LocalTime(23, 30)),
        ), id)
        assertThat(forms[0].start.dateTime).isEqualTo(LocalDateTime(2026, 11, 23, 22, 0))
        assertThat(forms[1].start.dateTime).isEqualTo(LocalDateTime(2026, 11, 28, 23, 0))
        assertThat(forms[1].rrule).isEqualTo("FREQ=WEEKLY;BYDAY=SA,SU")
        assertThat(parseActivityGroupDescription(forms[1].description).text).isEqualTo("Notes")
        assertThat(parseActivityGroupDescription(forms[1].description).groupId).isEqualTo(id)
    }

    @Test
    fun `rejects overlapping weekdays`() {
        val row = WeeklyActivitySchedule(setOf(DayOfWeek.MONDAY), LocalTime(22, 0), LocalTime(22, 30))
        assertThrows<IllegalArgumentException> { weeklyActivityForms(form, listOf(row, row), id) }
    }

    @Test
    fun `legacy weekly activity supports distinct times on the same day`() {
        val rows = listOf(
            WeeklyActivitySchedule(setOf(DayOfWeek.MONDAY), LocalTime(9, 0), LocalTime(9, 30)),
            WeeklyActivitySchedule(setOf(DayOfWeek.MONDAY), LocalTime(17, 0), LocalTime(18, 0)),
        )
        val forms = weeklyActivityForms(form, rows, id, zone = TimeZone.UTC)
        val members = forms.mapIndexed { index, event -> WeeklyActivityMember(index.toLong(), event) }
        val assessed = assessWeeklyActivity(parseActivityGroupDescription(forms.first().description), members, TimeZone.UTC)
        assertThat(assessed).isInstanceOf(WeeklyActivityAssessment.Ready::class.java)
        assertThat((assessed as WeeklyActivityAssessment.Ready).schedules.map { it.start }).containsExactly(LocalTime(9, 0), LocalTime(17, 0))
    }

    @Test
    fun `empty rows are rejected before saving`() {
        val row = WeeklyActivitySchedule(emptySet(), LocalTime(22, 0), LocalTime(22, 30))
        assertThat(form.copy(weeklySchedules = listOf(row)).problems(TimeZone.UTC))
            .contains(EventFormProblem.InvalidWeeklySchedule)
    }

    @Test
    fun `assesses a complete period and ignores other periods`() {
        val rules = listOf(
            WeeklyActivitySchedule(setOf(DayOfWeek.MONDAY), LocalTime(22, 0), LocalTime(22, 30)),
            WeeklyActivitySchedule(setOf(DayOfWeek.SATURDAY), LocalTime(23, 0), LocalTime(23, 30)),
        )
        val forms = weeklyActivityForms(form, rules, id)
        val old = weeklyActivityForms(form, rules, id)
        val candidates = (forms + old).mapIndexed { index, event -> WeeklyActivityMember(index.toLong(), event) }
        val result = assessWeeklyActivity(parseActivityGroupDescription(forms[0].description), candidates, TimeZone.UTC)
        assertThat(result).isInstanceOf(WeeklyActivityAssessment.Ready::class.java)
        assertThat((result as WeeklyActivityAssessment.Ready).schedules.map { it.copy(memberId = null) }).isEqualTo(rules)
    }

    @Test
    fun `incomplete or duplicated membership is a conflict`() {
        val rules = listOf(
            WeeklyActivitySchedule(setOf(DayOfWeek.MONDAY), LocalTime(22, 0), LocalTime(22, 30)),
            WeeklyActivitySchedule(setOf(DayOfWeek.SATURDAY), LocalTime(23, 0), LocalTime(23, 30)),
        )
        val forms = weeklyActivityForms(form, rules, id)
        val marker = parseActivityGroupDescription(forms[0].description)
        val incomplete = listOf(WeeklyActivityMember(1, forms[0]))
        val duplicate = incomplete + WeeklyActivityMember(2, forms[0])
        for (members in listOf(incomplete, duplicate)) {
            assertThat(assessWeeklyActivity(marker, members, TimeZone.UTC))
                .isEqualTo(WeeklyActivityAssessment.Conflict(WeeklyActivityConflict.MissingOrDuplicateMember))
        }
    }

    @Test
    fun `members with different original recurrence metadata are a conflict`() {
        val rules = listOf(
            WeeklyActivitySchedule(setOf(DayOfWeek.MONDAY), LocalTime(22, 0), LocalTime(22, 30)),
            WeeklyActivitySchedule(setOf(DayOfWeek.SATURDAY), LocalTime(23, 0), LocalTime(23, 30)),
        )
        val forms = weeklyActivityForms(form, rules, id).mapIndexed { index, event ->
            val parsed = parseActivityGroupDescription(event.description)
            val marker = requireNotNull(parsed.marker).copy(
                recurrence = if (index == 0) "FREQ=DAILY" else "FREQ=WEEKLY",
            )
            event.copy(description = activityGroupDescription(parsed.text, marker))
        }
        val members = forms.mapIndexed { index, event -> WeeklyActivityMember(index.toLong(), event) }
        assertThat(assessWeeklyActivity(parseActivityGroupDescription(forms[0].description), members, TimeZone.UTC))
            .isEqualTo(WeeklyActivityAssessment.Conflict(WeeklyActivityConflict.MissingOrDuplicateMember))
    }

    @Test
    fun `external changes to shared fields are detected`() {
        val rules = listOf(
            WeeklyActivitySchedule(setOf(DayOfWeek.MONDAY), LocalTime(22, 0), LocalTime(22, 30)),
            WeeklyActivitySchedule(setOf(DayOfWeek.SATURDAY), LocalTime(23, 0), LocalTime(23, 30)),
        )
        val forms = weeklyActivityForms(form, rules, id)
        val members = listOf(WeeklyActivityMember(1, forms[0]), WeeklyActivityMember(2, forms[1].copy(title = "Changed elsewhere")))
        assertThat(assessWeeklyActivity(parseActivityGroupDescription(forms[0].description), members, TimeZone.UTC))
            .isEqualTo(WeeklyActivityAssessment.Conflict(WeeklyActivityConflict.DifferentSharedFields))
    }

    @Test
    fun `bounded activity is assessed in its pinned zone across daylight saving`() {
        val pinned = form.copy(
            timezone = "America/New_York",
            start = FormTime(LocalDateTime(2026, 3, 2, 22, 0)),
            end = FormTime(LocalDateTime(2026, 3, 2, 22, 30)),
        )
        val rows = listOf(WeeklyActivitySchedule(setOf(DayOfWeek.MONDAY), LocalTime(22, 0), LocalTime(22, 30)))
        val created = weeklyActivityForms(
            pinned, rows, id, endExclusive = LocalDate(2026, 3, 9), zone = TimeZone.of("America/New_York"),
        )
        val assessment = assessWeeklyActivity(
            parseActivityGroupDescription(created[0].description), listOf(WeeklyActivityMember(1, created[0])), TimeZone.UTC,
        )
        assertThat(assessment).isInstanceOf(WeeklyActivityAssessment.Ready::class.java)
    }
}
