package de.jeanlucmakiola.calendula.data.calendar

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.provider.CalendarContract
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import com.google.common.truth.Truth.assertThat
import de.jeanlucmakiola.calendula.data.prefs.CalendarPrefs
import de.jeanlucmakiola.calendula.data.prefs.SettingsPrefs
import de.jeanlucmakiola.calendula.domain.EventForm
import de.jeanlucmakiola.calendula.domain.FormTime
import de.jeanlucmakiola.calendula.domain.GroupEventSpan
import de.jeanlucmakiola.calendula.domain.EventGroupWriteCoordinator
import de.jeanlucmakiola.calendula.domain.EventGroupWriteResult
import de.jeanlucmakiola.calendula.domain.EventGroupLayout
import de.jeanlucmakiola.calendula.domain.planEventGroupEdit
import de.jeanlucmakiola.calendula.domain.undoEventGroupEdit
import de.jeanlucmakiola.calendula.domain.RecurrenceEnd
import de.jeanlucmakiola.calendula.domain.RecurrenceFreq
import de.jeanlucmakiola.calendula.domain.SimpleRecurrence
import de.jeanlucmakiola.calendula.domain.calendarWeekdaySeries
import de.jeanlucmakiola.calendula.domain.RecurringWriteScope
import de.jeanlucmakiola.calendula.domain.WeeklyActivitySchedule
import de.jeanlucmakiola.calendula.domain.WeeklyActivityStep
import de.jeanlucmakiola.calendula.domain.parseActivityGroupDescription
import de.jeanlucmakiola.calendula.domain.recurringActivityForms
import de.jeanlucmakiola.calendula.domain.ONE_OFF_ACTIVITY_RULE
import de.jeanlucmakiola.calendula.domain.restoreRecurringActivityForm
import de.jeanlucmakiola.calendula.domain.toEditForm
import de.jeanlucmakiola.calendula.domain.weeklyActivityForms
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/** Exercises the real Android CalendarProvider using a temporary local calendar. */
@RunWith(AndroidJUnit4::class)
class WeeklyActivityProviderTest {
    @get:Rule
    val permissionRule: GrantPermissionRule = GrantPermissionRule.grant(
        Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR,
    )

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val source = AndroidCalendarDataSource(context)
    private val zone = TimeZone.UTC

    @Test
    fun exactActivityColorSurvivesCalendarProviderRead(): Unit = runBlocking {
        val calendar = source.createLocalCalendar("exact-color-test", 0xFF336699.toInt(), null)
        val repo = repository()
        try {
            val base = EventForm(calendarId = calendar, title = "Color", timezone = zone.id,
                start = FormTime(LocalDateTime(2030, 1, 7, 9, 0)), end = FormTime(LocalDateTime(2030, 1, 7, 10, 0)),
                rrule = "FREQ=WEEKLY;BYDAY=MO")
            val rows = listOf(WeeklyActivitySchedule(setOf(DayOfWeek.MONDAY), LocalTime(9, 0), LocalTime(10, 0)))
            val id = UUID.randomUUID()
            val forms = recurringActivityForms(base, rows, id, zone).map { form ->
                val parsed = parseActivityGroupDescription(form.description)
                form.copy(description = de.jeanlucmakiola.calendula.domain.activityGroupDescription(parsed.text, requireNotNull(parsed.marker).copy(colorHex = "226F54")))
            }
            assertThat(repo.writeActivity(calendar, id, zone.id, forms.map(WeeklyActivityStep::Create))).isEqualTo(ActivityWriteResult.Complete)
            // Simulate the trailing space that Google's sync adapter adds.
            val eventId = repo.activityGroupMembers(calendar, id).single()
            val synced = ContentValues().apply { put(CalendarContract.Events.DESCRIPTION, forms.single().description + " ") }
            assertThat(context.contentResolver.update(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId), synced, null, null)).isEqualTo(1)
            val begin = LocalDateTime(2030, 1, 7, 0, 0).toInstant(zone).toEpochMilliseconds()
            val end = LocalDateTime(2030, 1, 8, 0, 0).toInstant(zone).toEpochMilliseconds()
            val event = source.instances(begin, end).single { it.calendarId == calendar }
            assertThat(event.color).isEqualTo(0xFF226F54.toInt())
            assertThat(event.exactColor).isTrue()
            val detail = repo.eventDetail(event.eventId)
            assertThat(detail.instance.color).isEqualTo(0xFF226F54.toInt())
            assertThat(repo.loadWeeklyActivity(detail, zone)).isInstanceOf(LoadedWeeklyActivity.Ready::class.java)
        } finally {
            source.deleteCalendar(calendar)
        }
    }

    @Test
    fun deleteWholeActivityFromSyncedAccount(): Unit = runBlocking {
        val resolver = context.contentResolver
        val account = "test@example.invalid"
        val uri = CalendarContract.Calendars.CONTENT_URI.buildUpon()
            .appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
            .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_NAME, account)
            .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_TYPE, "com.google")
            .build()
        val values = ContentValues().apply {
            put(CalendarContract.Calendars.ACCOUNT_NAME, account)
            put(CalendarContract.Calendars.ACCOUNT_TYPE, "com.google")
            put(CalendarContract.Calendars.NAME, "Delete test")
            put(CalendarContract.Calendars.CALENDAR_DISPLAY_NAME, "Delete test")
            put(CalendarContract.Calendars.CALENDAR_COLOR, 0xFF336699.toInt())
            put(CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL, CalendarContract.Calendars.CAL_ACCESS_OWNER)
            put(CalendarContract.Calendars.OWNER_ACCOUNT, account)
            put(CalendarContract.Calendars.VISIBLE, 1)
            put(CalendarContract.Calendars.SYNC_EVENTS, 1)
        }
        val calendar = ContentUris.parseId(requireNotNull(resolver.insert(uri, values)))
        try {
            val repo = repository()
            val base = EventForm(calendarId = calendar, title = "Routine", timezone = zone.id,
                start = FormTime(LocalDateTime(2030, 1, 7, 9, 0)), end = FormTime(LocalDateTime(2030, 1, 7, 9, 30)),
                rrule = "FREQ=DAILY;COUNT=7")
            val rows = listOf(WeeklyActivitySchedule(setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY), LocalTime(17, 0), LocalTime(18, 0)))
            val id = UUID.randomUUID()
            val forms = recurringActivityForms(base, rows, id, zone)
            assertThat(repo.writeActivity(calendar, id, zone.id, forms.map(WeeklyActivityStep::Create))).isEqualTo(ActivityWriteResult.Complete)
            val begin = LocalDateTime(2030, 1, 7, 0, 0).toInstant(zone).toEpochMilliseconds()
            val end = LocalDateTime(2030, 1, 20, 0, 0).toInstant(zone).toEpochMilliseconds()
            val before = source.instances(begin, end).filter { it.calendarId == calendar }
            assertThat(before).isNotEmpty()
            assertThat(repo.deleteWeeklyActivity(before.first().eventId, before.first().start.toEpochMilliseconds(),
                RecurringWriteScope.AllEvents, deviceZone = zone)).isEqualTo(ActivityWriteResult.Complete)
            assertThat(source.instances(begin, end).filter { it.calendarId == calendar }).isEmpty()

            // A sync adapter or another app may alter one linked series. Whole
            // activity deletion remains safe when the identity manifest is intact.
            val changedId = UUID.randomUUID()
            val changedForms = recurringActivityForms(base, rows, changedId, zone)
            assertThat(repo.writeActivity(calendar, changedId, zone.id, changedForms.map(WeeklyActivityStep::Create))).isEqualTo(ActivityWriteResult.Complete)
            val members = repo.activityGroupMembers(calendar, changedId)
            assertThat(members.size).isGreaterThan(1)
            val changed = ContentValues().apply { put(CalendarContract.Events.RRULE, "FREQ=DAILY;COUNT=3") }
            assertThat(resolver.update(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, members.first()), changed, null, null)).isEqualTo(1)
            val selected = repo.eventDetail(members.first())
            assertThat(repo.loadWeeklyActivity(selected, zone)).isInstanceOf(LoadedWeeklyActivity.Conflict::class.java)
            assertThat(repo.deleteWeeklyActivity(members.first(), selected.instance.start.toEpochMilliseconds(), RecurringWriteScope.AllEvents, deviceZone = zone))
                .isEqualTo(ActivityWriteResult.Complete)
            assertThat(repo.activityGroupMembers(calendar, changedId)).isEmpty()

            val incompleteId = UUID.randomUUID()
            val incompleteForms = recurringActivityForms(base, rows, incompleteId, zone)
            assertThat(repo.writeActivity(calendar, incompleteId, zone.id, incompleteForms.map(WeeklyActivityStep::Create))).isEqualTo(ActivityWriteResult.Complete)
            val incompleteMembers = repo.activityGroupMembers(calendar, incompleteId)
            source.deleteEvent(incompleteMembers.first())
            val remaining = incompleteMembers.drop(1)
            val remainingDetail = repo.eventDetail(remaining.first())
            val failure = runCatching {
                repo.deleteWeeklyActivity(remaining.first(), remainingDetail.instance.start.toEpochMilliseconds(), RecurringWriteScope.AllEvents, deviceZone = zone)
            }.exceptionOrNull()
            assertThat(failure).isInstanceOf(ActivityGroupUnsafeException::class.java)
            assertThat(repo.activityGroupMembers(calendar, incompleteId)).containsExactlyElementsIn(remaining)
        } finally {
            resolver.delete(ContentUris.withAppendedId(uri, calendar), null, null)
        }
    }

    @Test
    fun multipleTimesFollowRecurrenceAndDeleteOneSchedule(): Unit = runBlocking {
        val calendar = source.createLocalCalendar("recurring-times-test", 0xFF336699.toInt(), null)
        val repo = repository()
        try {
            val base = EventForm(calendarId = calendar, title = "Routine", timezone = zone.id,
                start = FormTime(LocalDateTime(2030, 1, 7, 9, 0)), end = FormTime(LocalDateTime(2030, 1, 7, 9, 30)),
                rrule = "FREQ=DAILY;INTERVAL=2;COUNT=4")
            val rows = listOf(
                WeeklyActivitySchedule(DayOfWeek.entries.toSet(), LocalTime(9, 0), LocalTime(9, 30)),
                WeeklyActivitySchedule(setOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY), LocalTime(17, 0), LocalTime(18, 0)),
            )
            val groupId = UUID.randomUUID()
            val forms = recurringActivityForms(base, rows, groupId, zone)
            assertThat(repo.writeActivity(calendar, groupId, zone.id, forms.map(WeeklyActivityStep::Create))).isEqualTo(ActivityWriteResult.Complete)
            val start = LocalDateTime(2030, 1, 7, 0, 0).toInstant(zone).toEpochMilliseconds()
            val end = LocalDateTime(2030, 1, 17, 0, 0).toInstant(zone).toEpochMilliseconds()
            val visible = source.instances(start, end).filter { it.calendarId == calendar }
            assertThat(visible.map { it.start.toLocalDateTime(zone) }).containsExactly(
                LocalDateTime(2030, 1, 7, 9, 0), LocalDateTime(2030, 1, 7, 17, 0),
                LocalDateTime(2030, 1, 9, 9, 0), LocalDateTime(2030, 1, 9, 17, 0),
                LocalDateTime(2030, 1, 11, 9, 0), LocalDateTime(2030, 1, 13, 9, 0))
            val selected = visible.first { it.start.toLocalDateTime(zone) == LocalDateTime(2030, 1, 7, 17, 0) }
            assertThat(repo.deleteWeeklyActivity(selected.eventId, selected.start.toEpochMilliseconds(), RecurringWriteScope.AllEvents,
                selectedScheduleOnly = true, deviceZone = zone)).isEqualTo(ActivityWriteResult.Complete)
            val remaining = source.instances(start, end).filter { it.calendarId == calendar }
            assertThat(remaining.map { it.start.toLocalDateTime(zone) }).containsExactly(
                LocalDateTime(2030, 1, 7, 9, 0), LocalDateTime(2030, 1, 9, 9, 0),
                LocalDateTime(2030, 1, 11, 9, 0), LocalDateTime(2030, 1, 13, 9, 0))
            assertThat(repo.loadWeeklyActivity(repo.eventDetail(remaining.first().eventId), zone)).isInstanceOf(LoadedWeeklyActivity.Ready::class.java)
        } finally {
            source.deleteCalendar(calendar)
        }
    }

    @Test
    fun multipleOneOffTimesStayLinkedAndDoNotRepeat(): Unit = runBlocking {
        val calendar = source.createLocalCalendar("one-off-times-test", 0xFF336699.toInt(), null)
        val repo = repository()
        try {
            val base = EventForm(calendarId = calendar, title = "Routine", timezone = zone.id,
                start = FormTime(LocalDateTime(2030, 1, 7, 9, 0)), end = FormTime(LocalDateTime(2030, 1, 7, 9, 30)),
                rrule = ONE_OFF_ACTIVITY_RULE)
            val rows = listOf(
                WeeklyActivitySchedule(setOf(DayOfWeek.MONDAY), LocalTime(9, 0), LocalTime(9, 30)),
                WeeklyActivitySchedule(setOf(DayOfWeek.MONDAY), LocalTime(17, 0), LocalTime(18, 0)),
            )
            val groupId = UUID.randomUUID()
            val forms = recurringActivityForms(base, rows, groupId, zone, oneOff = true)
            assertThat(repo.writeActivity(calendar, groupId, zone.id, forms.map(WeeklyActivityStep::Create))).isEqualTo(ActivityWriteResult.Complete)
            val start = LocalDateTime(2030, 1, 7, 0, 0).toInstant(zone).toEpochMilliseconds()
            val end = LocalDateTime(2030, 1, 10, 0, 0).toInstant(zone).toEpochMilliseconds()
            val visible = source.instances(start, end).filter { it.calendarId == calendar }
            assertThat(visible.map { it.start.toLocalDateTime(zone) }).containsExactly(
                LocalDateTime(2030, 1, 7, 9, 0), LocalDateTime(2030, 1, 7, 17, 0))
            val detail = repo.eventDetail(visible.first().eventId)
            val loaded = repo.loadWeeklyActivity(detail, zone) as LoadedWeeklyActivity.Ready
            val original = detail.toEditForm(visible.first().start.toEpochMilliseconds(), visible.first().end.toEpochMilliseconds(), zone)
            val logical = requireNotNull(restoreRecurringActivityForm(original, loaded.selected.marker))
            val edited = logical.copy(title = "Updated", weeklySchedules = logical.weeklySchedules +
                WeeklyActivitySchedule(setOf(DayOfWeek.MONDAY), LocalTime(20, 0), LocalTime(20, 30)))
            assertThat(repo.updateWeeklyActivity(detail, visible.first().start.toEpochMilliseconds(), original, edited,
                RecurringWriteScope.AllEvents, false, zone, expected = loaded)).isEqualTo(ActivityWriteResult.Complete)
            val updated = source.instances(start, end).filter { it.calendarId == calendar }
            assertThat(updated.map { it.start.toLocalDateTime(zone) }).containsExactly(
                LocalDateTime(2030, 1, 7, 9, 0), LocalDateTime(2030, 1, 7, 17, 0), LocalDateTime(2030, 1, 7, 20, 0))
            assertThat(updated.map { it.title }).containsExactly("Updated", "Updated", "Updated")
            val updatedDetail = repo.eventDetail(updated.first().eventId)
            assertThat(repo.loadWeeklyActivity(updatedDetail, zone)).isInstanceOf(LoadedWeeklyActivity.Ready::class.java)
            val first = updated.first { it.start.toLocalDateTime(zone).hour == 9 }
            assertThat(repo.deleteWeeklyActivity(first.eventId, first.start.toEpochMilliseconds(), RecurringWriteScope.AllEvents,
                selectedScheduleOnly = true, deviceZone = zone)).isEqualTo(ActivityWriteResult.Complete)
            val remaining = source.instances(start, end).filter { it.calendarId == calendar }
            assertThat(remaining.map { it.start.toLocalDateTime(zone).hour }).containsExactly(17, 20)
            assertThat(repo.loadWeeklyActivity(repo.eventDetail(remaining.first().eventId), zone)).isInstanceOf(LoadedWeeklyActivity.Ready::class.java)
            assertThat(repo.deleteWeeklyActivity(remaining.first().eventId, remaining.first().start.toEpochMilliseconds(), RecurringWriteScope.AllEvents, deviceZone = zone))
                .isEqualTo(ActivityWriteResult.Complete)
            assertThat(source.instances(start, end).filter { it.calendarId == calendar }).isEmpty()
        } finally {
            source.deleteCalendar(calendar)
        }
    }

    @Test
    fun groupWrites_updateOrdinaryAndRecurringOccurrences(): Unit = runBlocking {
        val calendar = source.createLocalCalendar("group-write-test", 0xFF336699.toInt(), null)
        val repo = repository()
        try {
            val start = LocalDateTime(2030, 1, 7, 10, 0)
            val base = EventForm(calendarId = calendar, title = "First", timezone = zone.id,
                start = FormTime(start), end = FormTime(LocalDateTime(2030, 1, 7, 10, 30)))
            val ordinary = repo.createEvent(base)
            val recurring = repo.createEvent(base.copy(title = "Second", start = FormTime(LocalDateTime(2030, 1, 7, 11, 0)),
                end = FormTime(LocalDateTime(2030, 1, 7, 12, 0)), rrule = "FREQ=DAILY;COUNT=2"))
            val a = start.toInstant(zone).toEpochMilliseconds() / 60_000
            val spans = listOf(GroupEventSpan(1, a, a + 30, ordinary), GroupEventSpan(2, a + 60, a + 120, recurring))
            val edits = planEventGroupEdit(spans, EventGroupLayout.move(spans, 15))
            val store = PreferenceDataStoreFactory.create(produceFile = { context.cacheDir.resolve("group-${UUID.randomUUID()}.preferences_pb") })
            val storage = PersistentEventGroupWriteStorage(CalendarPrefs(store))
            val result = EventGroupWriteCoordinator(CalendarEventGroupWriteBackend(repo, edits, zone), storage).apply(edits)
            assertThat(result).isInstanceOf(EventGroupWriteResult.Complete::class.java)
            val completed = (result as EventGroupWriteResult.Complete).changes
            assertThat(completed[0].after.eventId).isEqualTo(ordinary)
            assertThat(completed[1].after.eventId).isNotEqualTo(recurring)
            assertThat(storage.read()).isNull()
            val expanded = source.instances(start.toInstant(zone).toEpochMilliseconds(), LocalDateTime(2030, 1, 9, 0, 0).toInstant(zone).toEpochMilliseconds())
                .filter { it.calendarId == calendar }.map { it.start.toLocalDateTime(zone) }
            assertThat(expanded).containsAtLeast(LocalDateTime(2030, 1, 7, 10, 15), LocalDateTime(2030, 1, 7, 11, 15), LocalDateTime(2030, 1, 8, 11, 0))
            val undo = undoEventGroupEdit(completed)
            val undone = EventGroupWriteCoordinator(CalendarEventGroupWriteBackend(repo, undo, zone), storage).apply(undo)
            assertThat(undone).isInstanceOf(EventGroupWriteResult.Complete::class.java)
            val restored = source.instances(start.toInstant(zone).toEpochMilliseconds(), LocalDateTime(2030, 1, 9, 0, 0).toInstant(zone).toEpochMilliseconds())
                .filter { it.calendarId == calendar }.map { it.start.toLocalDateTime(zone) }
            assertThat(restored).containsAtLeast(LocalDateTime(2030, 1, 7, 10, 0), LocalDateTime(2030, 1, 7, 11, 0), LocalDateTime(2030, 1, 8, 11, 0))
        } finally {
            source.deleteCalendar(calendar)
        }
    }

    @Test
    fun monthlyWholeDayMove_preservesEachMonthlyOccurrence(): Unit = runBlocking {
        val calendar = source.createLocalCalendar("monthly-move-test", 0xFF336699.toInt(), null)
        val repo = repository()
        val id = UUID.randomUUID()
        try {
            val form = EventForm(calendarId = calendar, title = "Monthly", timezone = zone.id,
                start = FormTime(LocalDateTime(2026, 1, 15, 22, 0)), end = FormTime(LocalDateTime(2026, 1, 15, 22, 30)), rrule = "FREQ=MONTHLY;COUNT=3")
            val rows = listOf(WeeklyActivitySchedule(setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY), LocalTime(23, 0), LocalTime(23, 30)))
            assertThat(repo.writeActivity(calendar, id, zone.id, recurringActivityForms(form, rows, id, zone).map(WeeklyActivityStep::Create)))
                .isEqualTo(ActivityWriteResult.Complete)
            val detail = repo.activityGroupMembers(calendar, id).map { repo.eventDetail(it) }.first { it.instance.start.toLocalDateTime(zone).date == LocalDate(2026, 1, 15) }
            val original = detail.toEditForm(detail.instance.start.toEpochMilliseconds(), detail.instance.end.toEpochMilliseconds(), zone)
            val group = repo.loadWeeklyActivity(detail, zone) as LoadedWeeklyActivity.Ready
            val logical = requireNotNull(restoreRecurringActivityForm(original, group.selected.marker))
            val shifted = logical.copy(start = FormTime(LocalDateTime(2026, 1, 16, 22, 0)), end = FormTime(LocalDateTime(2026, 1, 16, 22, 30)))
            assertThat(repo.updateWeeklyActivity(detail, detail.instance.start.toEpochMilliseconds(), original, shifted, RecurringWriteScope.AllEvents, false, zone))
                .isEqualTo(ActivityWriteResult.Complete)
            val start = LocalDateTime(2026, 1, 1, 0, 0).toInstant(zone).toEpochMilliseconds()
            val end = LocalDateTime(2026, 5, 1, 0, 0).toInstant(zone).toEpochMilliseconds()
            assertThat(source.instances(start, end).filter { it.calendarId == calendar }.map { it.start.toLocalDateTime(zone).date })
                .containsExactly(LocalDate(2026, 1, 16), LocalDate(2026, 2, 16), LocalDate(2026, 3, 16))
        } finally {
            source.deleteCalendar(calendar)
        }
    }

    @Test
    fun recurrenceAwareSameDayMove_shiftsAllWeekdayTimes(): Unit = runBlocking {
        val calendar = source.createLocalCalendar("recurrence-move-test", 0xFF336699.toInt(), null)
        val repo = repository()
        val id = UUID.randomUUID()
        try {
            val form = EventForm(calendarId = calendar, title = "Move", timezone = zone.id,
                start = FormTime(LocalDateTime(2026, 11, 23, 22, 0)), end = FormTime(LocalDateTime(2026, 11, 23, 22, 30)), rrule = "FREQ=DAILY;COUNT=7")
            val rows = listOf(WeeklyActivitySchedule(setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY), LocalTime(23, 0), LocalTime(23, 30)))
            assertThat(repo.writeActivity(calendar, id, zone.id, recurringActivityForms(form, rows, id, zone).map(WeeklyActivityStep::Create)))
                .isEqualTo(ActivityWriteResult.Complete)
            val detail = repo.activityGroupMembers(calendar, id).map { repo.eventDetail(it) }
                .first { it.instance.start.toLocalDateTime(zone).date.dayOfWeek == DayOfWeek.MONDAY }
            val original = detail.toEditForm(detail.instance.start.toEpochMilliseconds(), detail.instance.end.toEpochMilliseconds(), zone)
            val shifted = original.copy(start = FormTime(LocalDateTime(2026, 11, 23, 21, 0)), end = FormTime(LocalDateTime(2026, 11, 23, 21, 30)))
            assertThat(repo.updateWeeklyActivity(detail, detail.instance.start.toEpochMilliseconds(), original, shifted,
                RecurringWriteScope.AllEvents, false, zone)).isEqualTo(ActivityWriteResult.Complete)
            val after = repo.activityGroupMembers(calendar, id).map { repo.eventDetail(it).instance.start.toLocalDateTime(zone) }
            assertThat(after.filter { it.date.dayOfWeek == DayOfWeek.SATURDAY || it.date.dayOfWeek == DayOfWeek.SUNDAY }.map { it.time })
                .containsExactly(LocalTime(22, 0), LocalTime(22, 0))
            assertThat(after.filter { it.date.dayOfWeek != DayOfWeek.SATURDAY && it.date.dayOfWeek != DayOfWeek.SUNDAY }.map { it.time }.toSet())
                .containsExactly(LocalTime(21, 0))
            val monday = repo.activityGroupMembers(calendar, id).map { repo.eventDetail(it) }
                .first { it.instance.start.toLocalDateTime(zone).date == LocalDate(2026, 11, 23) }
            val mondayForm = monday.toEditForm(monday.instance.start.toEpochMilliseconds(), monday.instance.end.toEpochMilliseconds(), zone)
            val tomorrow = mondayForm.copy(start = FormTime(LocalDateTime(2026, 11, 24, 21, 0)), end = FormTime(LocalDateTime(2026, 11, 24, 21, 30)))
            assertThat(repo.updateWeeklyActivity(monday, monday.instance.start.toEpochMilliseconds(), mondayForm, tomorrow,
                RecurringWriteScope.AllEvents, false, zone)).isEqualTo(ActivityWriteResult.Complete)
            val moved = repo.activityGroupMembers(calendar, id).map { repo.eventDetail(it).instance.start.toLocalDateTime(zone) }
            assertThat(moved.map { it.date }).containsExactly(
                LocalDate(2026, 11, 24), LocalDate(2026, 11, 25), LocalDate(2026, 11, 26), LocalDate(2026, 11, 27),
                LocalDate(2026, 11, 28), LocalDate(2026, 11, 29), LocalDate(2026, 11, 30),
            )
        } finally {
            source.deleteCalendar(calendar)
        }
    }

    @Test
    fun selectedScheduleEditAndDelete_preserveOtherWeekdays(): Unit = runBlocking {
        val calendar = source.createLocalCalendar("selected-schedule-test", 0xFF336699.toInt(), null)
        val repo = repository()
        val id = UUID.randomUUID()
        try {
            val form = EventForm(calendarId = calendar, title = "Routine", timezone = zone.id,
                start = FormTime(LocalDateTime(2026, 11, 23, 22, 0)), end = FormTime(LocalDateTime(2026, 11, 23, 22, 30)), rrule = "FREQ=DAILY;COUNT=7")
            val weekend = WeeklyActivitySchedule(setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY), LocalTime(23, 0), LocalTime(23, 30))
            val forms = recurringActivityForms(form, listOf(weekend), id, zone)
            assertThat(repo.writeActivity(calendar, id, zone.id, forms.map(WeeklyActivityStep::Create))).isEqualTo(ActivityWriteResult.Complete)
            val ids = repo.activityGroupMembers(calendar, id)
            val saturday = ids.map { repo.eventDetail(it) }.first { it.instance.start.toLocalDateTime(zone).date.dayOfWeek == DayOfWeek.SATURDAY }
            val original = saturday.toEditForm(saturday.instance.start.toEpochMilliseconds(), saturday.instance.end.toEpochMilliseconds(), zone)
            val group = repo.loadWeeklyActivity(saturday, zone) as LoadedWeeklyActivity.Ready
            val logical = requireNotNull(restoreRecurringActivityForm(original, group.selected.marker))
            val changed = logical.copy(weeklySchedules = logical.weeklySchedules.map { it.copy(start = LocalTime(21, 0), end = LocalTime(21, 30)) })
            assertThat(repo.updateWeeklyActivity(saturday, saturday.instance.start.toEpochMilliseconds(), original, changed,
                RecurringWriteScope.AllEvents, true, zone, expected = group)).isEqualTo(ActivityWriteResult.Complete)
            val updated = repo.activityGroupMembers(calendar, id).map { repo.eventDetail(it) }
            assertThat(updated.filter { it.instance.start.toLocalDateTime(zone).date.dayOfWeek in weekend.days }.map { it.instance.start.toLocalDateTime(zone).time })
                .containsExactly(LocalTime(21, 0), LocalTime(21, 0))
            assertThat(updated.filter { it.instance.start.toLocalDateTime(zone).date.dayOfWeek !in weekend.days }.map { it.instance.start.toLocalDateTime(zone).time }.toSet())
                .containsExactly(LocalTime(22, 0))
            val newSaturday = updated.first { it.instance.start.toLocalDateTime(zone).date.dayOfWeek == DayOfWeek.SATURDAY }
            assertThat(repo.deleteWeeklyActivity(newSaturday.instance.eventId, newSaturday.instance.start.toEpochMilliseconds(), RecurringWriteScope.AllEvents, true, zone))
                .isEqualTo(ActivityWriteResult.Complete)
            val remaining = repo.activityGroupMembers(calendar, id).map { repo.eventDetail(it) }
            assertThat(remaining).hasSize(5)
            assertThat(remaining.map { it.instance.start.toLocalDateTime(zone).date.dayOfWeek }).containsNoneOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY)
            assertThat(repo.loadWeeklyActivity(remaining.first(), zone)).isInstanceOf(LoadedWeeklyActivity.Ready::class.java)
        } finally {
            source.deleteCalendar(calendar)
        }
    }

    @Test
    fun recurrenceAwareGroup_canBeReloadedFromProvider(): Unit = runBlocking {
        val calendar = source.createLocalCalendar("recurrence-aware-test", 0xFF336699.toInt(), null)
        val repo = repository()
        val id = UUID.randomUUID()
        try {
            val form = EventForm(
                calendarId = calendar, title = "Routine", timezone = zone.id,
                start = FormTime(LocalDateTime(2026, 11, 27, 22, 0)),
                end = FormTime(LocalDateTime(2026, 11, 27, 22, 30)), rrule = "FREQ=DAILY;INTERVAL=2;COUNT=4",
            )
            val weekend = WeeklyActivitySchedule(setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY), LocalTime(23, 0), LocalTime(23, 30))
            val forms = recurringActivityForms(form, listOf(weekend), id, zone)
            assertThat(repo.writeActivity(calendar, id, zone.id, forms.map(WeeklyActivityStep::Create)))
                .isEqualTo(ActivityWriteResult.Complete)
            val ids = repo.activityGroupMembers(calendar, id)
            assertThat(ids).hasSize(4)
            val activity = repo.loadWeeklyActivity(repo.eventDetail(ids.first()), zone)
            assertThat(activity).isInstanceOf(LoadedWeeklyActivity.Ready::class.java)
            assertThat((activity as LoadedWeeklyActivity.Ready).selected.schedules).containsExactly(weekend)
            val detail = repo.eventDetail(ids.first())
            val original = detail.toEditForm(detail.instance.start.toEpochMilliseconds(), detail.instance.end.toEpochMilliseconds(), zone)
            val logical = requireNotNull(restoreRecurringActivityForm(original, activity.selected.marker))
            assertThat(repo.updateWeeklyActivity(
                detail, detail.instance.start.toEpochMilliseconds(), original, logical.copy(title = "Changed"),
                RecurringWriteScope.AllEvents, false, zone, expected = activity,
            )).isEqualTo(ActivityWriteResult.Complete)
            assertThat(ids.map { repo.eventDetail(it).instance.title }).containsExactly("Changed", "Changed", "Changed", "Changed")
            val sunday = ids.map { repo.eventDetail(it) }.first { it.instance.start.toLocalDateTime(zone).date == LocalDate(2026, 11, 29) }
            val sundayOriginal = sunday.toEditForm(sunday.instance.start.toEpochMilliseconds(), sunday.instance.end.toEpochMilliseconds(), zone)
            val sundayGroup = repo.loadWeeklyActivity(sunday, zone) as LoadedWeeklyActivity.Ready
            val sundayLogical = requireNotNull(restoreRecurringActivityForm(sundayOriginal, sundayGroup.selected.marker))
            assertThat(repo.updateWeeklyActivity(
                sunday, sunday.instance.start.toEpochMilliseconds(), sundayOriginal, sundayLogical.copy(title = "Future"),
                RecurringWriteScope.ThisAndFollowing, false, zone, expected = sundayGroup,
            )).isEqualTo(ActivityWriteResult.Complete)
            val after = repo.activityGroupMembers(calendar, id).map { repo.eventDetail(it) }
            assertThat(after.map { it.instance.title }).containsExactly("Changed", "Future", "Future", "Future")
            val reloaded = repo.loadWeeklyActivity(after.first { it.instance.title == "Future" }, zone) as LoadedWeeklyActivity.Ready
            assertThat(reloaded.periods).hasSize(2)
            val futureDetail = after.first { it.instance.title == "Future" }
            val futureOriginal = futureDetail.toEditForm(futureDetail.instance.start.toEpochMilliseconds(), futureDetail.instance.end.toEpochMilliseconds(), zone)
            val futureLogical = requireNotNull(restoreRecurringActivityForm(futureOriginal, reloaded.selected.marker))
            assertThat(repo.updateWeeklyActivity(
                futureDetail, futureDetail.instance.start.toEpochMilliseconds(), futureOriginal,
                futureLogical.copy(title = "Everywhere"), RecurringWriteScope.AllEvents, false, zone, expected = reloaded,
            )).isEqualTo(ActivityWriteResult.Complete)
            assertThat(repo.activityGroupMembers(calendar, id).map { repo.eventDetail(it).instance.title })
                .containsExactly("Everywhere", "Everywhere", "Everywhere", "Everywhere")
        } finally {
            source.deleteCalendar(calendar)
        }
    }

    @Test
    fun projectedRules_expandToTheOriginalDates(): Unit = runBlocking {
        val calendar = source.createLocalCalendar("weekday-projection-test", 0xFF336699.toInt(), null)
        val repo = repository()
        try {
            val rules = calendarWeekdaySeries(
                LocalDate(2026, 1, 31), SimpleRecurrence(RecurrenceFreq.Monthly, end = RecurrenceEnd.Count(3)), zone,
            )
            rules.forEach { (day, rule) ->
                val hour = if (day == DayOfWeek.SUNDAY || day == DayOfWeek.SATURDAY) 23 else 22
                repo.createEvent(EventForm(
                    calendarId = calendar, title = "Monthly", timezone = zone.id,
                    start = FormTime(LocalDateTime(rule.firstDate, LocalTime(hour, 0))),
                    end = FormTime(LocalDateTime(rule.firstDate, LocalTime(hour, 30))), rrule = rule.rrule,
                ))
            }
            val start = LocalDateTime(2026, 1, 1, 0, 0).toInstant(zone).toEpochMilliseconds()
            val end = LocalDateTime(2026, 7, 1, 0, 0).toInstant(zone).toEpochMilliseconds()
            val actual = source.instances(start, end).filter { it.calendarId == calendar }.map { it.start.toLocalDateTime(zone) }
            assertThat(actual).containsExactly(
                LocalDateTime(2026, 1, 31, 23, 0), LocalDateTime(2026, 3, 31, 22, 0), LocalDateTime(2026, 5, 31, 23, 0),
            )
        } finally {
            source.deleteCalendar(calendar)
        }
    }

    private fun repository(): CalendarRepositoryImpl {
        val store = PreferenceDataStoreFactory.create(
            produceFile = { context.cacheDir.resolve("activity-${UUID.randomUUID()}.preferences_pb") },
        )
        return CalendarRepositoryImpl(source, CalendarPrefs(store), SettingsPrefs(store), Dispatchers.IO)
    }

    private fun forms(calendarId: Long, id: UUID): List<EventForm> = weeklyActivityForms(
        EventForm(
            calendarId = calendarId, title = "Routine", timezone = "UTC",
            start = FormTime(LocalDateTime(2030, 1, 7, 22, 0)),
            end = FormTime(LocalDateTime(2030, 1, 7, 22, 30)),
            description = "Notes",
        ),
        listOf(
            WeeklyActivitySchedule(setOf(DayOfWeek.MONDAY, DayOfWeek.FRIDAY), LocalTime(22, 0), LocalTime(22, 30)),
            WeeklyActivitySchedule(setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY), LocalTime(23, 0), LocalTime(23, 30)),
        ),
        id,
        zone = zone,
    )

    @Test
    fun createEditAndSplit_preserveBothTimeRules(): Unit = runBlocking {
        val calendar = source.createLocalCalendar("weekly-activity-test", 0xFF336699.toInt(), null)
        val repo = repository()
        val id = UUID.randomUUID()
        try {
            val initial = forms(calendar, id)
            assertThat(repo.writeActivity(calendar, id, zone.id, initial.map(WeeklyActivityStep::Create)))
                .isEqualTo(ActivityWriteResult.Complete)
            val ids = repo.activityGroupMembers(calendar, id)
            assertThat(ids).hasSize(2)
            val mondayId = ids.first { repo.eventDetail(it).instance.start == LocalDateTime(2030, 1, 7, 22, 0).toInstant(zone) }
            val selected = repo.eventDetail(mondayId)
            val loaded = repo.loadWeeklyActivity(selected, zone) as LoadedWeeklyActivity.Ready
            assertThat(loaded.selected.schedules.map { it.start }).containsExactly(LocalTime(22, 0), LocalTime(23, 0))

            val first = selected.instance.start.toEpochMilliseconds()
            val end = selected.instance.end.toEpochMilliseconds()
            val original = selected.toEditForm(first, end, zone)
            assertThat(repo.updateWeeklyActivity(
                selected, first, original, original.copy(title = "Updated"),
                RecurringWriteScope.AllEvents, false, zone, expected = loaded,
            )).isEqualTo(ActivityWriteResult.Complete)
            assertThat(ids.map { repo.eventDetail(it).instance.title }).containsExactly("Updated", "Updated")

            val changed = repo.eventDetail(mondayId)
            val later = LocalDateTime(2030, 1, 14, 22, 0).toInstant(zone).toEpochMilliseconds()
            val laterEnd = LocalDateTime(2030, 1, 14, 22, 30).toInstant(zone).toEpochMilliseconds()
            val laterForm = changed.toEditForm(later, laterEnd, zone)
            assertThat(repo.updateWeeklyActivity(
                changed, later, laterForm, laterForm.copy(title = "Future"),
                RecurringWriteScope.ThisAndFollowing, false, zone,
            )).isEqualTo(ActivityWriteResult.Complete)
            val allIds = repo.activityGroupMembers(calendar, id)
            assertThat(allIds).hasSize(4)
            val details = allIds.map { repo.eventDetail(it) }
            assertThat(details.map { it.instance.title }).containsExactly("Updated", "Updated", "Future", "Future")
            val future = details.first { it.instance.title == "Future" }
            val reloaded = repo.loadWeeklyActivity(future, zone) as LoadedWeeklyActivity.Ready
            assertThat(reloaded.periods).hasSize(2)
            assertThat(reloaded.selected.schedules.map { it.start }).containsExactly(LocalTime(22, 0), LocalTime(23, 0))
            val rangeStart = LocalDateTime(2030, 1, 7, 0, 0).toInstant(zone).toEpochMilliseconds()
            val rangeEnd = LocalDateTime(2030, 1, 21, 0, 0).toInstant(zone).toEpochMilliseconds()
            val expanded = source.instances(rangeStart, rangeEnd).filter { it.calendarId == calendar }
                .map { "${it.title}@${it.start.toLocalDateTime(zone)}" }
            assertThat(expanded).containsAtLeast(
                "Updated@2030-01-07T22:00", "Updated@2030-01-11T22:00",
                "Updated@2030-01-12T23:00", "Updated@2030-01-13T23:00",
                "Future@2030-01-14T22:00", "Future@2030-01-19T23:00",
            )
        } finally {
            source.deleteCalendar(calendar)
        }
    }

    @Test
    fun locallyMovedOccurrence_isLinkedAndBlocksUnsafeRewrite(): Unit = runBlocking {
        val calendar = source.createLocalCalendar("weekly-exception-test", 0xFF336699.toInt(), null)
        val repo = repository()
        val id = UUID.randomUUID()
        try {
            val initial = forms(calendar, id)
            assertThat(repo.writeActivity(calendar, id, zone.id, initial.map(WeeklyActivityStep::Create)))
                .isEqualTo(ActivityWriteResult.Complete)
            val master = repo.activityGroupMembers(calendar, id).first { repo.eventDetail(it).instance.start == LocalDateTime(2030, 1, 7, 22, 0).toInstant(zone) }
            val original = repo.eventDetail(master).let {
                it.toEditForm(it.instance.start.toEpochMilliseconds(), it.instance.end.toEpochMilliseconds(), zone)
            }
            val detachedId = repo.updateOccurrence(
                master, LocalDateTime(2030, 1, 7, 22, 0).toInstant(zone).toEpochMilliseconds(),
                original, original.copy(title = "Moved"),
            )
            assertThat(repo.activitySeriesSafety(master).hasExceptions).isTrue()
            assertThat(repo.activityDetachedOccurrences(calendar, id)).containsExactly(detachedId)
            val detached = repo.eventDetail(detachedId)
            assertThat(parseActivityGroupDescription(detached.description.orEmpty()).originalOccurrenceMillis).isNotNull()
            assertThat(repo.loadWeeklyActivity(detached, zone)).isInstanceOf(LoadedWeeklyActivity.Ready::class.java)
            val loaded = repo.loadWeeklyActivity(repo.eventDetail(master), zone) as LoadedWeeklyActivity.Ready
            val shifted = original.copy(
                start = FormTime(LocalDateTime(2030, 1, 7, 21, 0)),
                end = FormTime(LocalDateTime(2030, 1, 7, 21, 30)),
                weeklySchedules = loaded.selected.schedules,
            )
            val failure = runCatching {
                repo.updateWeeklyActivity(
                    repo.eventDetail(master), original.start.dateTime.toInstant(zone).toEpochMilliseconds(), original, shifted,
                    RecurringWriteScope.AllEvents, false, zone, expected = loaded,
                )
            }.exceptionOrNull()
            assertThat(failure).isInstanceOf(ActivityGroupEditException::class.java)
        } finally {
            source.deleteCalendar(calendar)
        }
    }

    @Test
    fun movingActivityToAnotherCalendar_keepsLocallyDetachedOccurrence(): Unit = runBlocking {
        val sourceCalendar = source.createLocalCalendar("weekly-move-source", 0xFF336699.toInt(), null)
        val destination = source.createLocalCalendar("weekly-move-destination", 0xFF993366.toInt(), null)
        val repo = repository()
        val id = UUID.randomUUID()
        try {
            assertThat(repo.writeActivity(sourceCalendar, id, zone.id, forms(sourceCalendar, id).map(WeeklyActivityStep::Create)))
                .isEqualTo(ActivityWriteResult.Complete)
            val master = repo.activityGroupMembers(sourceCalendar, id).first {
                repo.eventDetail(it).instance.start == LocalDateTime(2030, 1, 7, 22, 0).toInstant(zone)
            }
            val detail = repo.eventDetail(master)
            val original = detail.toEditForm(detail.instance.start.toEpochMilliseconds(), detail.instance.end.toEpochMilliseconds(), zone)
            repo.updateOccurrence(master, detail.instance.start.toEpochMilliseconds(), original, original.copy(title = "Moved once"))
            val loaded = repo.loadWeeklyActivity(detail, zone) as LoadedWeeklyActivity.Ready
            assertThat(repo.updateWeeklyActivity(
                detail, detail.instance.start.toEpochMilliseconds(), original, original.copy(calendarId = destination),
                RecurringWriteScope.AllEvents, false, zone, expected = loaded,
            )).isEqualTo(ActivityWriteResult.Complete)
            assertThat(repo.activityGroupMembers(sourceCalendar, id)).isEmpty()
            assertThat(repo.activityGroupMembers(destination, id)).hasSize(2)
            assertThat(repo.activityDetachedOccurrences(sourceCalendar, id)).isEmpty()
            val detached = repo.activityDetachedOccurrences(destination, id)
            assertThat(detached).hasSize(1)
            assertThat(repo.eventDetail(detached.single()).instance.title).isEqualTo("Moved once")
        } finally {
            source.deleteCalendar(sourceCalendar)
            source.deleteCalendar(destination)
        }
    }

    @Test
    fun pinnedWeeklyTime_staysAtTheSameWallClockAcrossDaylightSaving(): Unit = runBlocking {
        val calendar = source.createLocalCalendar("weekly-dst-test", 0xFF336699.toInt(), null)
        val repo = repository()
        val id = UUID.randomUUID()
        val eastern = TimeZone.of("America/New_York")
        try {
            val form = EventForm(
                calendarId = calendar, title = "DST", timezone = eastern.id,
                start = FormTime(LocalDateTime(2026, 3, 2, 22, 0)),
                end = FormTime(LocalDateTime(2026, 3, 2, 22, 30)),
            )
            val rows = weeklyActivityForms(form, listOf(
                WeeklyActivitySchedule(setOf(DayOfWeek.MONDAY), LocalTime(22, 0), LocalTime(22, 30)),
            ), id, zone = eastern)
            assertThat(repo.writeActivity(calendar, id, zone.id, rows.map(WeeklyActivityStep::Create)))
                .isEqualTo(ActivityWriteResult.Complete)
            val start = LocalDateTime(2026, 3, 2, 0, 0).toInstant(eastern).toEpochMilliseconds()
            val end = LocalDateTime(2026, 3, 17, 0, 0).toInstant(eastern).toEpochMilliseconds()
            val occurrences = source.instances(start, end).filter { it.calendarId == calendar }.sortedBy { it.start }
            assertThat(occurrences).hasSize(3)
            assertThat(occurrences.map { it.start.toLocalDateTime(eastern).time }).containsExactly(
                LocalTime(22, 0), LocalTime(22, 0), LocalTime(22, 0),
            ).inOrder()
            assertThat((occurrences[1].start - occurrences[0].start).inWholeHours).isEqualTo(167L)
        } finally {
            source.deleteCalendar(calendar)
        }
    }
}
