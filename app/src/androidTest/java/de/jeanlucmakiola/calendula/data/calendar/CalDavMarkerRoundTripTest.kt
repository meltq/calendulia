package de.jeanlucmakiola.calendula.data.calendar

import android.Manifest
import android.content.ContentUris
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
import de.jeanlucmakiola.calendula.domain.WeeklyActivitySchedule
import de.jeanlucmakiola.calendula.domain.WeeklyActivityStep
import de.jeanlucmakiola.calendula.domain.parseActivityGroupDescription
import de.jeanlucmakiola.calendula.domain.recurringActivityForms
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * Opt-in test for a disposable DAVx5 account named `calendula-test`.
 * Pass `caldavPhase=prepare`, sync and modify the test data on the server, then
 * pass `caldavPhase=verify`. `cleanup` removes only this test's group.
 */
@RunWith(AndroidJUnit4::class)
class CalDavMarkerRoundTripTest {
    @get:Rule
    val permissionRule: GrantPermissionRule = GrantPermissionRule.grant(
        Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR,
    )

    @Test
    fun markerRoundTrip(): Unit = runBlocking {
        val phase = InstrumentationRegistry.getArguments().getString("caldavPhase")
        assumeTrue(phase in setOf("prepare", "verify", "cleanup"))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val source = AndroidCalendarDataSource(context)
        val calendar = source.calendars().single {
            it.accountName == "calendula-test" && it.displayName == "CalDAV Test"
        }
        val store = PreferenceDataStoreFactory.create(
            produceFile = { context.cacheDir.resolve("caldav-test-${UUID.randomUUID()}.preferences_pb") },
        )
        val repo = CalendarRepositoryImpl(source, CalendarPrefs(store), SettingsPrefs(store), Dispatchers.IO)
        val groupId = UUID.fromString("fcfe6371-c8aa-4dda-9643-746e16fd8ac8")
        val zone = TimeZone.UTC
        when (phase) {
            "prepare" -> {
                assertThat(repo.activityGroupMembers(calendar.id, groupId)).isEmpty()
                val form = EventForm(
                    calendarId = calendar.id, title = "Calendula sync test", timezone = "UTC",
                    start = FormTime(LocalDateTime(2030, 1, 7, 22, 0)),
                    end = FormTime(LocalDateTime(2030, 1, 7, 22, 30)),
                    description = "Synced notes", rrule = "FREQ=DAILY;INTERVAL=2;COUNT=2",
                )
                val forms = recurringActivityForms(form, listOf(
                    WeeklyActivitySchedule(setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY), LocalTime(23, 0), LocalTime(23, 30)),
                ), groupId, zone)
                assertThat(repo.writeActivity(calendar.id, groupId, zone.id, forms.map(WeeklyActivityStep::Create)))
                    .isEqualTo(ActivityWriteResult.Complete)
            }
            "verify" -> {
                val ids = repo.activityGroupMembers(calendar.id, groupId)
                assertThat(ids).hasSize(2)
                val details = ids.map { repo.eventDetail(it) }
                assertThat(details.map { it.instance.title }).containsExactly("Calendula remote edit", "Calendula remote edit")
                assertThat(details.map { parseActivityGroupDescription(it.description.orEmpty()).text })
                    .containsExactly("Synced notes", "Synced notes")
                assertThat(repo.loadWeeklyActivity(details.first(), zone)).isInstanceOf(LoadedWeeklyActivity.Ready::class.java)
                assertThat(parseActivityGroupDescription(details.first().description.orEmpty()).marker?.recurrence)
                    .isEqualTo("FREQ=DAILY;INTERVAL=2;COUNT=2")
                ids.forEach { id ->
                    context.contentResolver.query(
                        ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, id),
                        arrayOf(CalendarContract.Events._SYNC_ID, CalendarContract.Events.DIRTY), null, null, null,
                    )!!.use { cursor ->
                        assertThat(cursor.moveToFirst()).isTrue()
                        assertThat(cursor.getString(0)).isNotEmpty()
                        assertThat(cursor.getInt(1)).isEqualTo(0)
                    }
                }
            }
            "cleanup" -> repo.activityGroupMembers(calendar.id, groupId).forEach { repo.deleteEvent(it) }
        }
    }
}
