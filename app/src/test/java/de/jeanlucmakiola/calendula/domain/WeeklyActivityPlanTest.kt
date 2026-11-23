package de.jeanlucmakiola.calendula.domain

import com.google.common.truth.Truth.assertThat
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import org.junit.jupiter.api.Test
import java.util.UUID

class WeeklyActivityPlanTest {
    private val zone = TimeZone.UTC
    private val initial = EventForm(
        calendarId = 1,
        title = "Exercise",
        start = FormTime(LocalDateTime(2026, 11, 23, 22, 0)),
        end = FormTime(LocalDateTime(2026, 11, 23, 22, 30)),
        description = "Notes",
    )
    private val schedules = listOf(
        WeeklyActivitySchedule(setOf(DayOfWeek.MONDAY, DayOfWeek.FRIDAY), LocalTime(22, 0), LocalTime(22, 30)),
        WeeklyActivitySchedule(setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY), LocalTime(23, 0), LocalTime(23, 30)),
    )

    private fun activity(): WeeklyActivityAssessment.Ready {
        val forms = weeklyActivityForms(initial, schedules, UUID.randomUUID())
        val members = forms.mapIndexed { i, form -> WeeklyActivityMember(i + 1L, form) }
        return assessWeeklyActivity(parseActivityGroupDescription(forms.first().description), members, zone)
            as WeeklyActivityAssessment.Ready
    }

    private fun safety(activity: WeeklyActivityAssessment.Ready, exceptions: Boolean = false) =
        activity.members.associate { it.eventId to WeeklyActivitySafety(exceptions, false) }

    @Test
    fun `shared changes preserve anchors and rules even with exceptions`() {
        val group = activity()
        val result = planWeeklyActivityEdit(
            group, group.members.first().form.copy(title = "Daily exercise"), group.schedules,
            WeeklyActivityEditScope.All, safety(group, exceptions = true), zone,
        ) as WeeklyActivityPlanResult.Ready
        assertThat(result.steps).hasSize(2)
        for (step in result.steps) {
            step as WeeklyActivityStep.Update
            assertThat(step.updated.title).isEqualTo("Daily exercise")
            assertThat(step.updated.start).isEqualTo(step.original.start)
            assertThat(step.updated.rrule).isEqualTo(step.original.rrule)
        }
    }

    @Test
    fun `schedule change with exceptions is blocked before writes`() {
        val group = activity()
        val changed = group.schedules.mapIndexed { i, row ->
            if (i == 0) row.copy(start = LocalTime(21, 0)) else row
        }
        assertThat(planWeeklyActivityEdit(
            group, group.members.first().form, changed,
            WeeklyActivityEditScope.All, safety(group, exceptions = true), zone,
        )).isEqualTo(WeeklyActivityPlanResult.Blocked(WeeklyActivityPlanProblem.ExceptionsNeedReview))
    }

    @Test
    fun `future edit creates a new period and truncates each historical row`() {
        val group = activity()
        val date = LocalDate(2026, 11, 30)
        val result = planWeeklyActivityEdit(
            group, group.members.first().form, group.schedules,
            WeeklyActivityEditScope.Following(date), safety(group), zone,
        ) as WeeklyActivityPlanResult.Ready
        val created = result.steps.filterIsInstance<WeeklyActivityStep.Create>()
        val truncated = result.steps.filterIsInstance<WeeklyActivityStep.Truncate>()
        val retagged = result.steps.filterIsInstance<WeeklyActivityStep.Update>()
        assertThat(created).hasSize(2)
        assertThat(truncated).hasSize(2)
        assertThat(retagged).hasSize(2)
        assertThat(created.map { parseActivityGroupDescription(it.form.description).marker!!.periodId }.distinct()).hasSize(1)
        assertThat(created.first().form.start.date).isEqualTo(date)
        for (step in retagged) {
            val marker = parseActivityGroupDescription(step.updated.description).marker!!
            assertThat(marker.endExclusive).isEqualTo(date)
            assertThat(marker.memberCount).isEqualTo(2)
        }
        val past = retagged.map { WeeklyActivityMember(it.eventId, it.updated) }
        val selected = parseActivityGroupDescription(past.first().form.description)
        assertThat(assessWeeklyActivity(selected, past, zone)).isInstanceOf(WeeklyActivityAssessment.Ready::class.java)
    }

    @Test
    fun `future edit removes rows with no historical occurrences`() {
        val group = activity()
        val result = planWeeklyActivityEdit(
            group, group.members.first().form, group.schedules,
            WeeklyActivityEditScope.Following(LocalDate(2026, 11, 25)), safety(group), zone,
        ) as WeeklyActivityPlanResult.Ready
        assertThat(result.steps.filterIsInstance<WeeklyActivityStep.Delete>()).hasSize(1)
        val update = result.steps.filterIsInstance<WeeklyActivityStep.Update>().single()
        assertThat(parseActivityGroupDescription(update.updated.description).marker!!.memberCount).isEqualTo(1)
    }

    @Test
    fun `deleting the whole activity includes detached occurrences`() {
        val group = activity()
        val original = group.members.first().form
        val parsed = parseActivityGroupDescription(original.description)
        val detached = original.copy(
            rrule = null,
            description = activityGroupDescription(parsed.text, parsed.marker!!, 12345L),
        )
        val result = planWeeklyActivityDelete(
            listOf(group), group.marker.periodId, WeeklyActivityEditScope.All,
            safety(group, exceptions = true), listOf(WeeklyActivityDetachedOccurrence(99, detached)), zone,
        ) as WeeklyActivityPlanResult.Ready
        assertThat(result.steps.filterIsInstance<WeeklyActivityStep.Delete>().map { it.eventId })
            .containsExactly(1L, 2L, 99L)
    }

    @Test
    fun `deleting one schedule updates the remaining group manifest`() {
        val group = activity()
        val selected = group.schedules.first().memberId!!
        val result = planWeeklyActivityDelete(
            listOf(group), group.marker.periodId, WeeklyActivityEditScope.All,
            safety(group), emptyList(), zone, selectedMemberOnly = selected,
        ) as WeeklyActivityPlanResult.Ready
        val update = result.steps.filterIsInstance<WeeklyActivityStep.Update>().single()
        assertThat(parseActivityGroupDescription(update.updated.description).marker!!.memberCount).isEqualTo(1)
        assertThat(result.steps.filterIsInstance<WeeklyActivityStep.Delete>()).hasSize(1)
    }

    @Test
    fun `deleting future activity with exceptions is blocked before truncating`() {
        val group = activity()
        assertThat(planWeeklyActivityDelete(
            listOf(group), group.marker.periodId, WeeklyActivityEditScope.Following(LocalDate(2026, 11, 30)),
            safety(group, exceptions = true), emptyList(), zone,
        )).isEqualTo(WeeklyActivityPlanResult.Blocked(WeeklyActivityPlanProblem.ExceptionsNeedReview))
    }

    @Test
    fun `a shared edit does not replace earlier periods different schedules`() {
        val id = UUID.randomUUID()
        val members = listOf(UUID.randomUUID(), UUID.randomUUID())
        val cutoff = LocalDate(2026, 11, 30)
        val oldForms = weeklyActivityForms(initial, schedules, id, memberIds = members, endExclusive = cutoff, zone = zone)
        val later = initial.copy(start = FormTime(LocalDateTime(cutoff, initial.start.time)))
        val laterSchedules = schedules.mapIndexed { i, row -> if (i == 1) row.copy(start = LocalTime(22, 45)) else row }
        val newForms = weeklyActivityForms(later, laterSchedules, id, memberIds = members, zone = zone)
        fun period(forms: List<EventForm>, baseId: Long): WeeklyActivityAssessment.Ready {
            val rows = forms.mapIndexed { i, form -> WeeklyActivityMember(baseId + i, form) }
            return assessWeeklyActivity(parseActivityGroupDescription(forms.first().description), rows, zone)
                as WeeklyActivityAssessment.Ready
        }
        val past = period(oldForms, 1)
        val future = period(newForms, 3)
        val allSafety = (past.members + future.members).associate { it.eventId to WeeklyActivitySafety(false, false) }
        val result = planWeeklyActivityAcrossPeriods(
            listOf(past, future), future.marker.periodId, future.members.first().form,
            future.members.first().form.copy(title = "Changed"), future.schedules,
            WeeklyActivityEditScope.All, allSafety, zone, changeSchedule = false,
        ) as WeeklyActivityPlanResult.Ready
        val changes = result.steps.filterIsInstance<WeeklyActivityStep.Update>()
        assertThat(changes).hasSize(4)
        assertThat(changes.first { it.eventId == 2L }.updated.start.time).isEqualTo(LocalTime(23, 0))
        assertThat(changes.first { it.eventId == 4L }.updated.start.time).isEqualTo(LocalTime(22, 45))
    }

    @Test
    fun `shifting across midnight rotates weekdays while preserving duration`() {
        val next = initial.copy(
            start = FormTime(LocalDateTime(2026, 11, 24, 0, 30)),
            end = FormTime(LocalDateTime(2026, 11, 24, 1, 0)),
        )
        val shifted = shiftWeeklySchedules(listOf(schedules.first()), initial, next)!!.single()
        assertThat(shifted.days).containsExactly(DayOfWeek.TUESDAY, DayOfWeek.SATURDAY)
        assertThat(shifted.start).isEqualTo(LocalTime(0, 30))
        assertThat(shifted.end).isEqualTo(LocalTime(1, 0))
    }

    @Test
    fun `moving calendar keeps each master as a move operation`() {
        val group = activity()
        val result = planWeeklyActivityEdit(
            group, group.members.first().form.copy(calendarId = 2), group.schedules,
            WeeklyActivityEditScope.All, safety(group, exceptions = true), zone,
        ) as WeeklyActivityPlanResult.Ready
        val moves = result.steps.filterIsInstance<WeeklyActivityStep.Move>()
        assertThat(moves).hasSize(2)
        assertThat(moves.map { it.updated.calendarId }).containsExactly(2L, 2L)
    }
}
