package de.jeanlucmakiola.calendula.data.calendar

import de.jeanlucmakiola.floret.android.hasPermission
import de.jeanlucmakiola.floret.time.toKotlinInstantFromEpochMillis
import android.Manifest
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.ContentObserver
import android.database.Cursor
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.CalendarContract
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import de.jeanlucmakiola.calendula.domain.Attendee
import de.jeanlucmakiola.calendula.domain.AttendeeRelationship
import de.jeanlucmakiola.calendula.domain.AttendeeType
import de.jeanlucmakiola.calendula.domain.CalendarSource
import de.jeanlucmakiola.calendula.domain.EventAttendee
import de.jeanlucmakiola.calendula.domain.EventColorOption
import de.jeanlucmakiola.calendula.domain.EventDetail
import de.jeanlucmakiola.calendula.domain.curatedForPicker
import de.jeanlucmakiola.calendula.domain.EventForm
import de.jeanlucmakiola.calendula.domain.EventInstance
import de.jeanlucmakiola.calendula.domain.EventSearch
import de.jeanlucmakiola.calendula.domain.Reminder
import de.jeanlucmakiola.calendula.domain.SearchCandidate
import de.jeanlucmakiola.calendula.domain.contacts.MANAGED_UID_PREFIX
import de.jeanlucmakiola.calendula.domain.contacts.SpecialDateType
import de.jeanlucmakiola.calendula.domain.ics.IcsEvent
import de.jeanlucmakiola.calendula.domain.ics.ParsedIcsEvent
import de.jeanlucmakiola.calendula.domain.ics.semanticReminderMinutes
import de.jeanlucmakiola.calendula.domain.ics.parseRfc2445DurationMillis
import de.jeanlucmakiola.calendula.domain.rruleTruncatedAt
import de.jeanlucmakiola.calendula.domain.toEditForm
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toJavaLocalDate
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Domain-shaped seam over Android's ContentResolver. Returns parsed lists so
 * the repository can be unit-tested without constructing Cursors or
 * ContentObservers on the JVM.
 *
 * Cursor handling and the ContentObserver-to-listener bridge live entirely
 * in AndroidCalendarDataSource.
 */
interface CalendarDataSource {
    fun calendars(): List<CalendarSource>
    fun instances(beginMillis: Long, endMillis: Long): List<EventInstance>

    /** [instances] of event [eventId] alone, soonest first. */
    fun eventInstances(eventId: Long, beginMillis: Long, endMillis: Long): List<EventInstance> =
        instances(beginMillis, endMillis).filter { it.eventId == eventId }
    /**
     * [allDayReminderTimeMinutes]: the hour all-day reminders fire at, needed to
     * decode their stored offsets back to whole-day lead times (see
     * [fromProviderAllDayMinutes]).
     */
    fun eventDetail(eventId: Long, allDayReminderTimeMinutes: Int): EventDetail?

    /**
     * Master/one-off events that may match [query], across all calendars: every
     * whitespace-separated token has to appear in the title, description or
     * location. Reads the Events table directly so the search is unbounded in
     * time; exception rows are excluded (see [SearchProjection]). A deliberate
     * superset — [EventSearch] makes the final call and orders the hits.
     * [query] is assumed non-blank.
     */
    fun searchEvents(query: String): List<SearchCandidate>

    /** Master events in a calendar carrying the exact activity marker. */
    fun activityGroupMembers(calendarId: Long, groupId: java.util.UUID): List<Long> =
        throw UnsupportedOperationException("Activity group lookup is unavailable")

    /** Standalone modified occurrences of this activity, linked by their marker. */
    fun activityDetachedOccurrences(calendarId: Long, groupId: java.util.UUID): List<Long> =
        throw UnsupportedOperationException("Activity occurrence lookup is unavailable")

    fun activityExceptionRows(calendarId: Long, groupId: java.util.UUID): List<Long> =
        throw UnsupportedOperationException("Activity exception lookup is unavailable")

    fun activitySeriesSafety(eventId: Long): ActivitySeriesSafety =
        throw UnsupportedOperationException("Activity exception inspection is unavailable")

    /**
     * The event-colour palette the calendar's account publishes
     * (`CalendarContract.Colors`, `TYPE_EVENT`), every key in provider order.
     * Empty when the account exposes no palette (most local calendars, some
     * CalDAV) — the signal that a custom colour can only be written as a raw
     * `EVENT_COLOR`, which a synced calendar may drop on its next sync. The
     * picker shows it curated ([curatedForPicker]); matching a colour that came
     * from outside the account runs against this full set, since those keys are
     * all the calendar accepts.
     */
    fun publishedEventColors(calendarId: Long): List<EventColorOption>

    /**
     * Every master/one-off event of the writable local calendars, mapped for a
     * whole-calendar `.ics` backup. Modified-occurrence and cancelled-exception
     * rows are excluded (see [EventExportProjection]). When [calendarIds] is
     * given, only those calendars are exported (still intersected with the
     * eligible set); `null` exports every eligible calendar.
     * [allDayReminderTimeMinutes]: needed to write all-day reminders as whole-day
     * lead times rather than raw provider offsets (see [toIcsEvent]).
     */
    fun exportableEvents(calendarIds: Set<Long>?, allDayReminderTimeMinutes: Int): List<IcsEvent>

    /**
     * The non-empty `Events.UID_2445` values present in [calendarId] — used to
     * dedup an `.ics` import so re-importing a backup doesn't double events.
     */
    fun existingUids(calendarId: Long): Set<String>

    /**
     * Insert a parsed `.ics` event into [calendarId], preserving its UID (or
     * minting one when absent); returns the new `Events._ID`.
     *
     * [colorPalette] is the target account's published event colours
     * ([publishedEventColors]), looked up once per import;
     * [allDayReminderTimeMinutes] is the user's preferred all-day firing time,
     * applied exactly as a hand-created event's is.
     */
    fun insertImportedEvent(
        event: ParsedIcsEvent,
        calendarId: Long,
        allDayReminderTimeMinutes: Int,
        colorPalette: List<EventColorOption>,
    ): Long

    /**
     * Create a new device-only (`ACCOUNT_TYPE_LOCAL`) calendar the app owns;
     * returns its `Calendars._ID`. Inserted through the sync-adapter URI so the
     * provider keeps the row (a plain insert is rejected for the LOCAL account).
     */
    fun createLocalCalendar(displayName: String, color: Int, description: String?): Long

    /** Update name, color and description of a local calendar the app owns. */
    fun updateCalendar(id: Long, displayName: String, color: Int, description: String?)

    /** Permanently delete a local calendar the app owns, with all its events. */
    fun deleteCalendar(id: Long)

    /**
     * Show or hide the calendar device-wide by writing `Calendars.VISIBLE` — the
     * app's one visibility model (#75), which also gates its reminders. One of
     * the three columns the platform documents as app-writable, and device-local.
     */
    fun setCalendarVisible(id: Long, visible: Boolean)

    /**
     * Whether one calendar is switched on at system level, without reading every
     * row — for the reminder gate, which sees only a calendar id. Null when the
     * answer can't be had: no row, or no read permission.
     */
    fun isCalendarVisible(id: Long): Boolean?

    /**
     * Whether the app holds `WRITE_CALENDAR`, i.e. may write
     * [setCalendarVisible] at all. Read-only users (READ granted, WRITE denied)
     * keep their calendar switches app-side instead — see
     * [de.jeanlucmakiola.calendula.data.prefs.CalendarPrefs.pendingDisabledCalendarIds].
     */
    fun canWriteCalendars(): Boolean

    /**
     * Create a local calendar tagged as the special-dates mirror for [type]
     * (a marker in `CAL_SYNC2`); returns its `Calendars._ID`. Otherwise a normal
     * local calendar, so it inherits per-calendar colour/visibility/reminders.
     */
    fun createManagedCalendar(displayName: String, color: Int, type: SpecialDateType): Long

    /**
     * The app's special-dates calendars, found by their `CAL_SYNC2` marker.
     * Lets the mirror re-adopt its calendars after the stored ids are lost, and
     * detect when the user deleted one in system settings.
     */
    fun findManagedCalendars(): List<ManagedCalendarRow>

    /**
     * The managed events in [calendarId] (those carrying a `UID_2445`, not
     * soft-deleted) as [ManagedEventRow]s — the existing side of the sync diff.
     */
    fun queryManagedEvents(calendarId: Long): List<ManagedEventRow>

    /**
     * Insert a managed event carrying the deterministic [uid] in `UID_2445`;
     * seeds its reminder rows from [form] (never touched again by sync). Returns
     * the new `Events._ID`. [allDayReminderTimeMinutes]: see [insertEvent].
     */
    fun insertManagedEvent(form: EventForm, uid: String, allDayReminderTimeMinutes: Int): Long

    /**
     * Overwrite exactly the given managed columns on [eventId] (keys are
     * `CalendarContract.Events` columns; a null value clears the column). A
     * bare, targeted update — it never reconciles reminders or attendees, so
     * user-owned data on the event survives every sync. No-ops on an empty map.
     */
    fun updateManagedFields(eventId: Long, values: Map<String, Any?>)

    /**
     * Replace the reminders on **every managed** event in [calendarId] with
     * [minutes] (all-day lead times), each encoded so it fires at
     * [allDayReminderTimeMinutes] on its upcoming occurrence. Used by the
     * special-dates section so a reminder change applies to existing events too,
     * not just future ones — the managed calendars treat reminders as a
     * calendar-level setting. Skips any non-managed (user) event in the calendar.
     */
    fun applyManagedCalendarReminders(
        calendarId: Long,
        allDayReminderTimeMinutes: Int,
        minutes: List<Int>,
    )

    /**
     * Insert a new event; returns the new `Events._ID`. [allDayReminderTimeMinutes]
     * (minutes from local midnight) is the wall-clock time all-day reminders
     * should fire at — encoded into each all-day reminder's provider offset
     * (ignored for timed events).
     */
    fun insertEvent(form: EventForm, allDayReminderTimeMinutes: Int): Long

    /**
     * Update an existing event (for recurring events: the whole series) to
     * match [updated]. [original] is the form as it was prefilled from the
     * event, so only fields the user actually changed are written and the
     * reminder rows can be diffed instead of wiped.
     * [allDayReminderTimeMinutes]: see [insertEvent].
     */
    fun updateEvent(
        eventId: Long,
        original: EventForm,
        updated: EventForm,
        allDayReminderTimeMinutes: Int,
    )

    /**
     * Move an event (for recurring events: the whole series, with its modified
     * and cancelled occurrences) to [targetCalendarId], returning the new
     * `Events._ID`. `CALENDAR_ID` is sync-adapter-owned and can't be updated in
     * place, so this is copy+delete: the row is re-inserted on the target (its
     * `UID_2445` preserved), its reminders and editable guests copied, its
     * exceptions turned into EXDATEs (modified ones also into standalone events,
     * as the new row has no `_sync_id` to attach them to), the
     * [original]→[updated] field edits applied, then the source
     * deleted. The source is removed only once the copy fully succeeds; a failure
     * before that rolls the new event back, leaving the original untouched.
     * [allDayReminderTimeMinutes]: see [insertEvent].
     */
    fun moveEvent(
        eventId: Long,
        targetCalendarId: Long,
        original: EventForm,
        updated: EventForm,
        allDayReminderTimeMinutes: Int,
    ): Long

    /**
     * Change a single occurrence of a recurring event at [beginMillis] (the
     * occurrence's `Instances.BEGIN`) to [form]'s values; returns the
     * `Events._ID` of the row now holding them.
     *
     * A series with a `_sync_id` gets a modified-occurrence exception. One
     * without gets the occurrence excluded from the parent via EXDATE plus a
     * standalone event carrying the edits — an exception cannot link to its
     * parent there (Codeberg #234, the same constraint as [deleteOccurrence]).
     * A row that turns out not to recur at all is edited whole, which is what
     * [original] is for. [allDayReminderTimeMinutes]: see [insertEvent].
     */
    fun updateOccurrence(
        eventId: Long,
        beginMillis: Long,
        original: EventForm,
        form: EventForm,
        allDayReminderTimeMinutes: Int,
    ): Long

    /**
     * Change a recurring event from the occurrence at [beginMillis] onwards
     * by splitting the series: the existing RRULE ends just before the
     * occurrence and a new event with [updated]'s values (and rule) starts
     * there; returns the new event's `Events._ID`. From the first occurrence
     * this is a plain series update. A carried-over COUNT restarts counting
     * in the new series (we don't recompute the remaining occurrences).
     */
    fun updateEventFromOccurrence(
        eventId: Long,
        beginMillis: Long,
        original: EventForm,
        updated: EventForm,
        allDayReminderTimeMinutes: Int,
    ): Long

    /**
     * Delete a recurring event from the occurrence at [beginMillis] onwards
     * by ending the series RRULE just before it. Deleting from the first
     * occurrence removes the whole event.
     */
    fun deleteEventFromOccurrence(eventId: Long, beginMillis: Long)

    /** Delete the whole event (for recurring events: the entire series). */
    fun deleteEvent(eventId: Long)

    /**
     * Cancel a single occurrence of a recurring event by inserting a
     * cancelled exception at [beginMillis] (the occurrence's `Instances.BEGIN`).
     */
    fun deleteOccurrence(eventId: Long, beginMillis: Long)

    fun registerChangeListener(listener: () -> Unit)
    fun unregisterChangeListener(listener: () -> Unit)
}

@Singleton
class AndroidCalendarDataSource @Inject constructor(
    @ApplicationContext private val context: Context,
) : CalendarDataSource {

    private val resolver: ContentResolver get() = context.contentResolver

    // All access to these two collections is guarded by [observerLock] because
    // listeners are registered on the main thread (repository init, via ViewModel
    // creation) while [ensureObserversRegistered] runs on the IO dispatcher.
    private val observerLock = Any()
    private val observers = mutableMapOf<() -> Unit, ContentObserver>()
    private val registeredObservers = mutableSetOf<ContentObserver>()

    private fun hasCalendarPermission(): Boolean =
        context.hasPermission(Manifest.permission.READ_CALENDAR)

    /**
     * Attach any not-yet-registered observers to the provider, but only once the
     * calendar permission is held. Registering a ContentObserver on the calendar
     * provider without that permission throws SecurityException on newer Android
     * (it used to silently no-op), which crashed the app at launch — the repo
     * registers its observer eagerly, before the permission gate. Called from the
     * observed reads ([calendars]/[instances]) so the observer re-attaches the
     * first time a screen queries after the permission is granted.
     */
    private fun ensureObserversRegistered() {
        if (!hasCalendarPermission()) return
        synchronized(observerLock) {
            if (registeredObservers.size == observers.size) return
            observers.values.forEach(::registerObserverLocked)
        }
    }

    private fun registerObserverLocked(obs: ContentObserver) {
        if (obs in registeredObservers || !hasCalendarPermission()) return
        runCatching {
            resolver.registerContentObserver(CalendarContract.CONTENT_URI, true, obs)
        }.onSuccess { registeredObservers += obs }
            .onFailure { Log.w(TAG, "Calendar observer registration skipped", it) }
    }

    override fun calendars(): List<CalendarSource> {
        ensureObserversRegistered()
        return resolver.query(
            CalendarContract.Calendars.CONTENT_URI,
            CalendarProjection.COLUMNS,
            null, null,
            CalendarContract.Calendars.CALENDAR_DISPLAY_NAME + " ASC",
        )?.use { c -> c.mapRows { toCalendarSource() } } ?: emptyList()
    }

    /**
     * Calendar-row writes must address the provider as a sync adapter and name
     * the account in the URI; otherwise inserts/deletes for the LOCAL account
     * are silently dropped or only soft-deleted.
     */
    private fun localCalendarsUri(): Uri = CalendarContract.Calendars.CONTENT_URI.buildUpon()
        .appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
        .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_NAME, LOCAL_ACCOUNT_NAME)
        .appendQueryParameter(
            CalendarContract.Calendars.ACCOUNT_TYPE,
            CalendarContract.ACCOUNT_TYPE_LOCAL,
        )
        .build()

    override fun createLocalCalendar(displayName: String, color: Int, description: String?): Long =
        insertLocalCalendar(displayName, color, "create local calendar") { putDescription(description) }

    /**
     * Insert an owned, visible, syncing calendar on the Calendula local account;
     * [extra] adds the columns that tell the kinds apart. [what] names the write
     * in the failure — never the calendar name, which can reach a crash report.
     */
    private fun insertLocalCalendar(
        displayName: String,
        color: Int,
        what: String,
        extra: ContentValues.() -> Unit,
    ): Long {
        val name = displayName.trim()
        val values = ContentValues().apply {
            put(CalendarContract.Calendars.ACCOUNT_NAME, LOCAL_ACCOUNT_NAME)
            put(CalendarContract.Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL)
            put(CalendarContract.Calendars.OWNER_ACCOUNT, LOCAL_ACCOUNT_NAME)
            // NAME is the sync-adapter id; DISPLAY_NAME is what the user sees.
            put(CalendarContract.Calendars.NAME, name)
            put(CalendarContract.Calendars.CALENDAR_DISPLAY_NAME, name)
            put(CalendarContract.Calendars.CALENDAR_COLOR, color)
            put(
                CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL,
                CalendarContract.Calendars.CAL_ACCESS_OWNER,
            )
            put(CalendarContract.Calendars.VISIBLE, 1)
            put(CalendarContract.Calendars.SYNC_EVENTS, 1)
            extra()
        }
        val uri = resolver.insert(localCalendarsUri(), values) ?: throw WriteFailedException(what)
        return ContentUris.parseId(uri)
    }

    override fun updateCalendar(id: Long, displayName: String, color: Int, description: String?) {
        val name = displayName.trim()
        val values = ContentValues().apply {
            put(CalendarContract.Calendars.CALENDAR_DISPLAY_NAME, name)
            put(CalendarContract.Calendars.NAME, name)
            put(CalendarContract.Calendars.CALENDAR_COLOR, color)
            putDescription(description)
        }
        val rows = resolver.update(
            ContentUris.withAppendedId(localCalendarsUri(), id),
            values, null, null,
        )
        if (rows == 0) throw WriteFailedException("update calendar id=$id")
    }

    /** Store the description in CAL_SYNC1, or clear it when blank/absent. */
    private fun ContentValues.putDescription(description: String?) {
        val text = description?.trim().orEmpty()
        if (text.isEmpty()) {
            putNull(CalendarProjection.DESCRIPTION_COLUMN)
        } else {
            put(CalendarProjection.DESCRIPTION_COLUMN, text)
        }
    }

    override fun deleteCalendar(id: Long) {
        val deleted = resolver.delete(
            ContentUris.withAppendedId(localCalendarsUri(), id),
            null, null,
        )
        if (deleted == 0) throw WriteFailedException("delete calendar id=$id")
    }

    /**
     * Addressed by appended id on the plain (non-sync-adapter) Calendars URI, one
     * calendar per call. Both parts are load-bearing:
     * `CalendarProvider2.updateInTransaction` skips the dirty marking and the
     * `checkNextAlarm()` reschedule unless the selection is `_id=…`, and the
     * plain URI is what makes the write apply to synced calendars too.
     */
    override fun setCalendarVisible(id: Long, visible: Boolean) {
        val values = ContentValues().apply {
            put(CalendarContract.Calendars.VISIBLE, if (visible) 1 else 0)
        }
        val rows = resolver.update(
            ContentUris.withAppendedId(CalendarContract.Calendars.CONTENT_URI, id),
            values, null, null,
        )
        if (rows == 0) throw WriteFailedException("set calendar visibility id=$id")
    }

    override fun isCalendarVisible(id: Long): Boolean? {
        if (!hasCalendarPermission()) return null
        return resolver.query(
            ContentUris.withAppendedId(CalendarContract.Calendars.CONTENT_URI, id),
            arrayOf(CalendarContract.Calendars.VISIBLE),
            null, null, null,
        )?.use { if (it.moveToFirst()) it.getInt(0) != 0 else null }
    }

    override fun canWriteCalendars(): Boolean =
        context.hasPermission(Manifest.permission.WRITE_CALENDAR)

    override fun createManagedCalendar(displayName: String, color: Int, type: SpecialDateType): Long =
        insertLocalCalendar(displayName, color, "create managed calendar") {
            // The marker that identifies this as our special-dates calendar,
            // independent of the (user-editable) display name. CAL_SYNC1 already
            // holds the description, so the marker lives in CAL_SYNC2.
            put(MANAGED_MARKER_COLUMN, markerFor(type))
        }

    override fun findManagedCalendars(): List<ManagedCalendarRow> = resolver.query(
        CalendarContract.Calendars.CONTENT_URI,
        arrayOf(CalendarContract.Calendars._ID, MANAGED_MARKER_COLUMN),
        "${CalendarContract.Calendars.ACCOUNT_TYPE} = ? AND " +
            "${CalendarContract.Calendars.ACCOUNT_NAME} = ? AND " +
            "$MANAGED_MARKER_COLUMN IS NOT NULL",
        arrayOf(CalendarContract.ACCOUNT_TYPE_LOCAL, LOCAL_ACCOUNT_NAME),
        null,
    )?.use { c ->
        buildList {
            while (c.moveToNext()) {
                val type = typeForMarker(c.getString(1)) ?: continue
                add(ManagedCalendarRow(id = c.getLong(0), type = type))
            }
        }
    } ?: emptyList()

    override fun queryManagedEvents(calendarId: Long): List<ManagedEventRow> = resolver.query(
        CalendarContract.Events.CONTENT_URI,
        arrayOf(
            CalendarContract.Events._ID,
            CalendarContract.Events.UID_2445,
            CalendarContract.Events.TITLE,
            CalendarContract.Events.DTSTART,
            CalendarContract.Events.RRULE,
        ),
        // Only our own mirror events (UID prefix), so a user event that somehow
        // landed in this calendar (e.g. an .ics import) is never seen as
        // "existing but not desired" and deleted by the diff.
        "${CalendarContract.Events.CALENDAR_ID} = ? AND " +
            "${CalendarContract.Events.DELETED} = 0 AND " +
            "${CalendarContract.Events.UID_2445} LIKE ?",
        arrayOf(calendarId.toString(), "$MANAGED_UID_PREFIX%"),
        null,
    )?.use { c ->
        buildList {
            while (c.moveToNext()) {
                val uid = c.getString(1)?.takeIf { it.isNotEmpty() } ?: continue
                add(
                    ManagedEventRow(
                        eventId = c.getLong(0),
                        uid = uid,
                        title = c.getString(2).orEmpty(),
                        dtStartMillis = c.getLong(3),
                        rrule = c.getString(4)?.takeIf { it.isNotEmpty() },
                    ),
                )
            }
        }
    } ?: emptyList()

    override fun insertManagedEvent(form: EventForm, uid: String, allDayReminderTimeMinutes: Int): Long {
        // Deterministic UID = the reconciliation key. A re-sync reads it back
        // (queryManagedEvents) and diffs on it, so a contact never doubles.
        val times = form.toWriteTimes(ZoneId.systemDefault())
        val values = buildEventInsertValues(form, uid, times)
        val eventId = resolver.insert(CalendarContract.Events.CONTENT_URI, values.toContentValues())
            ?.let(ContentUris::parseId)
            ?: throw WriteFailedException("insert managed event into calendar id=${form.calendarId}")
        // Seeded once, then never re-touched by sync — so a user who moves a
        // birthday reminder keeps their change. Encoded against the upcoming
        // occurrence, not the ancient DTSTART anchor (wrong timezone offset).
        insertReminderRows(
            eventId,
            managedAllDayReminderMinutes(utcDate(times.dtStartMillis), form.reminders, allDayReminderTimeMinutes),
        )
        return eventId
    }

    override fun updateManagedFields(eventId: Long, values: Map<String, Any?>) {
        if (values.isEmpty()) return
        updateEventRow(eventId, values.toContentValues(), "update managed event id=$eventId")
    }

    override fun applyManagedCalendarReminders(
        calendarId: Long,
        allDayReminderTimeMinutes: Int,
        minutes: List<Int>,
    ) {
        // Only our own mirror events, so a stray user event in this calendar
        // isn't all-day-re-encoded or stripped of its own reminders.
        queryManagedEvents(calendarId).forEach { event ->
            // Managed events are all-day: DTSTART is a UTC midnight anchor.
            reconcileReminders(
                event.eventId,
                managedAllDayReminderMinutes(utcDate(event.dtStartMillis), minutes, allDayReminderTimeMinutes),
            )
        }
    }

    override fun instances(beginMillis: Long, endMillis: Long): List<EventInstance> {
        val listed = queryInstances(beginMillis, endMillis, null, null)
        // A provider that does expand cancelled events already listed them.
        val shown = listed.mapTo(HashSet()) { it.eventId }
        val cancelled = queryCancelledOneOffs(beginMillis, endMillis).filter { it.eventId !in shown }
        return if (cancelled.isEmpty()) listed else (listed + cancelled).sortedBy { it.start }
    }

    /** Cancelled one-off events overlapping the window, which AOSP leaves out of Instances (#388). */
    private fun queryCancelledOneOffs(beginMillis: Long, endMillis: Long): List<EventInstance> {
        val selection = "${CalendarContract.Events.STATUS} = ${CalendarContract.Events.STATUS_CANCELED} AND " +
            "${CalendarContract.Events.DELETED} = 0 AND " +
            "${CalendarContract.Events.RRULE} IS NULL AND ${CalendarContract.Events.RDATE} IS NULL AND " +
            "${CalendarContract.Events.ORIGINAL_ID} IS NULL AND " +
            "${CalendarContract.Events.ORIGINAL_SYNC_ID} IS NULL AND " +
            "${CalendarContract.Events.DTSTART} < ? AND " +
            "COALESCE(${CalendarContract.Events.DTEND}, ${CalendarContract.Events.DTSTART}) >= ?"
        return resolver.query(
            CalendarContract.Events.CONTENT_URI,
            CancelledEventProjection.COLUMNS,
            selection,
            arrayOf(endMillis.toString(), beginMillis.toString()),
            null,
        )?.use { c -> c.mapRowsNotNull { toCancelledOneOff() } } ?: emptyList()
    }

    override fun eventInstances(eventId: Long, beginMillis: Long, endMillis: Long): List<EventInstance> =
        // The series' own rows plus its exceptions, so an occurrence edited on
        // its own is still one of the series' occurrences.
        queryInstances(
            beginMillis,
            endMillis,
            "(${CalendarContract.Instances.EVENT_ID} = ? OR ${CalendarContract.Instances.ORIGINAL_ID} = ?)",
            arrayOf(eventId.toString(), eventId.toString()),
        )

    private fun queryInstances(
        beginMillis: Long,
        endMillis: Long,
        extraSelection: String?,
        args: Array<String>?,
    ): List<EventInstance> {
        ensureObserversRegistered()
        // Hide deleted occurrences (cancelled exceptions, #47) but keep a cancelled
        // event of its own (#388); NULL status is a normal event. DELETED: #364.
        val visible = "(${CalendarContract.Instances.STATUS} IS NULL OR " +
            "${CalendarContract.Instances.STATUS} != ${CalendarContract.Events.STATUS_CANCELED} OR " +
            "(${CalendarContract.Instances.ORIGINAL_ID} IS NULL AND " +
            "${CalendarContract.Instances.ORIGINAL_SYNC_ID} IS NULL)) AND " +
            "${CalendarContract.Events.DELETED} = 0"
        return resolver.query(
            instancesUri(beginMillis, endMillis),
            InstanceProjection.COLUMNS,
            if (extraSelection == null) visible else "$visible AND $extraSelection",
            args,
            CalendarContract.Instances.BEGIN + " ASC",
        )?.use { c -> c.mapRowsNotNull { toEventInstance() } } ?: emptyList()
    }

    override fun activityGroupMembers(calendarId: Long, groupId: java.util.UUID): List<Long> =
        activityMarkedRows(calendarId, groupId, detached = false)

    override fun activityDetachedOccurrences(calendarId: Long, groupId: java.util.UUID): List<Long> =
        activityMarkedRows(calendarId, groupId, detached = true)

    override fun activityExceptionRows(calendarId: Long, groupId: java.util.UUID): List<Long> {
        val selection = "${CalendarContract.Events.CALENDAR_ID} = ? AND " +
            "${CalendarContract.Events.DELETED} = 0 AND " +
            "(${CalendarContract.Events.ORIGINAL_ID} IS NOT NULL OR ${CalendarContract.Events.ORIGINAL_SYNC_ID} IS NOT NULL) AND " +
            "${CalendarContract.Events.DESCRIPTION} LIKE ?"
        return resolver.query(
            CalendarContract.Events.CONTENT_URI,
            arrayOf(CalendarContract.Events._ID, CalendarContract.Events.DESCRIPTION),
            selection, arrayOf(calendarId.toString(), "%$groupId%"), null,
        )?.use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val parsed = de.jeanlucmakiola.calendula.domain.parseActivityGroupDescription(cursor.getString(1).orEmpty())
                    if (parsed.groupId == groupId) add(cursor.getLong(0))
                }
            }
        } ?: throw WriteFailedException("query activity exception rows in calendar id=$calendarId")
    }

    private fun activityMarkedRows(calendarId: Long, groupId: java.util.UUID, detached: Boolean): List<Long> {
        val selection = "${CalendarContract.Events.CALENDAR_ID} = ? AND " +
            "${CalendarContract.Events.DELETED} = 0 AND " +
            "${CalendarContract.Events.ORIGINAL_ID} IS NULL AND " +
            "${CalendarContract.Events.ORIGINAL_SYNC_ID} IS NULL AND " +
            "${CalendarContract.Events.DESCRIPTION} LIKE ?"
        return resolver.query(
            CalendarContract.Events.CONTENT_URI,
            arrayOf(CalendarContract.Events._ID, CalendarContract.Events.DESCRIPTION),
            selection, arrayOf(calendarId.toString(), "%$groupId%"), null,
        )?.use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val description = cursor.getString(1).orEmpty()
                    val parsed = de.jeanlucmakiola.calendula.domain.parseActivityGroupDescription(description)
                    if (parsed.groupId == groupId && (parsed.originalOccurrenceMillis != null) == detached) {
                        add(cursor.getLong(0))
                    }
                }
            }
        } ?: throw WriteFailedException("query activity group in calendar id=$calendarId")
    }

    override fun activitySeriesSafety(eventId: Long): ActivitySeriesSafety {
        val row = querySeriesRow(eventId)
        val exceptionSelection = if (row.syncId == null) {
            "${CalendarContract.Events.ORIGINAL_ID} = ?"
        } else {
            "(${CalendarContract.Events.ORIGINAL_ID} = ? OR " +
                "(${CalendarContract.Events.ORIGINAL_SYNC_ID} = ? AND ${CalendarContract.Events.CALENDAR_ID} = ?))"
        }
        val args = if (row.syncId == null) arrayOf(eventId.toString()) else {
            arrayOf(eventId.toString(), row.syncId, row.calendarId.toString())
        }
        val hasExceptionRows = resolver.query(
            CalendarContract.Events.CONTENT_URI,
            arrayOf(CalendarContract.Events._ID),
            "$exceptionSelection AND ${CalendarContract.Events.DELETED} = 0",
            args,
            null,
        )?.use { it.moveToFirst() }
            ?: throw WriteFailedException("query activity exceptions for event id=$eventId")
        return ActivitySeriesSafety(
            hasExceptions = hasExceptionRows || !row.exdate.isNullOrBlank(),
            hasAdditionalDates = !row.rdate.isNullOrBlank(),
        )
    }

    override fun searchEvents(query: String): List<SearchCandidate> {
        ensureObserversRegistered()
        val tokens = EventSearch.tokenize(query).take(MAX_SEARCH_TOKENS)
        if (tokens.isEmpty()) return emptyList()
        // Only a pre-filter: EventSearch re-checks every token, including the
        // ones the cap above dropped.
        val patterns = tokens.map { likePatterns(it) }
        val match = patterns.joinToString(" AND ") { variants ->
            variants.joinToString(" OR ", prefix = "(", postfix = ")") {
                "${CalendarContract.Events.TITLE} LIKE ? ESCAPE '\\' OR " +
                    "${CalendarContract.Events.DESCRIPTION} LIKE ? ESCAPE '\\' OR " +
                    "${CalendarContract.Events.EVENT_LOCATION} LIKE ? ESCAPE '\\'"
            }
        }
        val args = patterns
            .flatMap { variants -> variants.flatMap { pattern -> List(3) { pattern } } }
            .toTypedArray()
        val selection = "($match) AND " +
            "${CalendarContract.Events.DELETED} = 0 AND " +
            "${CalendarContract.Events.ORIGINAL_ID} IS NULL AND " +
            "${CalendarContract.Events.ORIGINAL_SYNC_ID} IS NULL"
        return resolver.query(
            CalendarContract.Events.CONTENT_URI,
            SearchProjection.COLUMNS,
            selection,
            args,
            CalendarContract.Events.DTSTART + " DESC",
        )?.use { c ->
            val reader = CursorColumnReader(c)
            val out = ArrayList<SearchCandidate>(c.count)
            while (c.moveToNext()) {
                val description = reader.getString(SearchProjection.IDX_DESCRIPTION)
                val base = reader.toSearchResult() ?: continue
                // A recurring master's DTSTART is the series start; date the row
                // by its nearest occurrence instead.
                val event = if (base.isRecurring) {
                    nearestOccurrenceMillis(base.eventId)?.let { (begin, end) ->
                        base.copy(
                            start = begin.toKotlinInstantFromEpochMillis(),
                            end = end.toKotlinInstantFromEpochMillis(),
                        )
                    } ?: base
                } else {
                    base
                }
                // The raw title, so matching can't catch on the placeholder an
                // untitled event is drawn with.
                val activity = de.jeanlucmakiola.calendula.domain.parseActivityGroupDescription(description.orEmpty())
                out += SearchCandidate(
                    event = if (activity.groupId != null) {
                        event.copy(isRecurring = true)
                    } else {
                        event
                    },
                    description = description?.let { activity.text },
                    title = reader.getString(SearchProjection.IDX_TITLE),
                    isActivity = activity.groupId != null,
                )
            }
            out
        } ?: emptyList()
    }

    /**
     * One token as the `LIKE` patterns to OR together. SQLite folds case for
     * ASCII only, so a token with cased non-ASCII letters is also queried lower-,
     * upper- and title-cased, which is how "ärzte" reaches "Ärzte". Wildcarding
     * those letters away instead would make "москва" `%______%` — a full scan.
     */
    private fun likePatterns(token: String): List<String> {
        if (token.none { it.code > 127 && (it.isUpperCase() || it.isLowerCase()) }) {
            return listOf(likePattern(token))
        }
        val lower = token.lowercase()
        return listOf(token, lower, token.uppercase(), lower.replaceFirstChar(Char::uppercaseChar))
            .distinct()
            .map(::likePattern)
    }

    private fun likePattern(token: String): String {
        val sb = StringBuilder("%")
        for (c in token) {
            // A literal wildcard from the query matches itself.
            if (c == '%' || c == '_' || c == '\\') sb.append('\\')
            sb.append(c)
        }
        return sb.append('%').toString()
    }

    /**
     * The occurrence of [eventId] nearest to now: the soonest upcoming one
     * within [OCCURRENCE_WINDOW_MILLIS] ahead, else the most recent past one
     * within the same window behind. Null when neither exists (e.g. a series
     * that only starts further out than the window) — the caller then keeps the
     * series-start DTSTART. Returns (begin, end) epoch millis.
     */
    private fun nearestOccurrenceMillis(eventId: Long): Pair<Long, Long>? {
        val now = System.currentTimeMillis()
        return occurrenceInWindow(eventId, now, now + OCCURRENCE_WINDOW_MILLIS, soonestFirst = true)
            ?: occurrenceInWindow(eventId, now - OCCURRENCE_WINDOW_MILLIS, now, soonestFirst = false)
    }

    private fun occurrenceInWindow(
        eventId: Long,
        beginMillis: Long,
        endMillis: Long,
        soonestFirst: Boolean,
    ): Pair<Long, Long>? {
        val order = CalendarContract.Instances.BEGIN + if (soonestFirst) " ASC" else " DESC"
        return resolver.query(
            instancesUri(beginMillis, endMillis),
            arrayOf(CalendarContract.Instances.BEGIN, CalendarContract.Instances.END),
            "${CalendarContract.Instances.EVENT_ID} = ?",
            arrayOf(eventId.toString()),
            order,
        )?.use { c ->
            if (!c.moveToFirst()) null else c.getLong(0) to c.getLong(1)
        }
    }

    override fun eventDetail(eventId: Long, allDayReminderTimeMinutes: Int): EventDetail? {
        val attendees = queryAttendees(eventId)
        val reminders = queryReminders(eventId)
        return resolver.query(
            eventUri(eventId),
            EventDetailProjection.COLUMNS,
            null, null, null,
        )?.use { c ->
            if (!c.moveToFirst()) null
            else CursorColumnReader(c).toEventDetailCore(
                attendees, reminders, allDayReminderTimeMinutes,
            )
        }
    }

    override fun publishedEventColors(calendarId: Long): List<EventColorOption> {
        val account = calendarAccount(calendarId) ?: return emptyList()
        return resolver.query(
            CalendarContract.Colors.CONTENT_URI,
            arrayOf(CalendarContract.Colors.COLOR_KEY, CalendarContract.Colors.COLOR),
            CalendarContract.Colors.ACCOUNT_NAME + " = ? AND " +
                CalendarContract.Colors.ACCOUNT_TYPE + " = ? AND " +
                CalendarContract.Colors.COLOR_TYPE + " = ?",
            arrayOf(
                account.name,
                account.type,
                CalendarContract.Colors.TYPE_EVENT.toString(),
            ),
            null,
        )?.use { c ->
            c.mapRows { EventColorOption(key = getString(0).orEmpty(), argb = getInt(1)) }
        }
            ?.filter { it.key.isNotEmpty() }
            ?: emptyList()
    }

    override fun exportableEvents(
        calendarIds: Set<Long>?,
        allDayReminderTimeMinutes: Int,
    ): List<IcsEvent> {
        // Only the local calendars the app owns and can write — synced calendars
        // already have a backup (their server). Exclude the managed special-dates
        // mirror calendars: their events are derived from contacts, not authored
        // here, and re-materialise from the contact sync — backing them up would
        // just duplicate them on restore. A non-null [calendarIds] narrows the
        // export to the user's chosen subset. Map id → display name for the
        // X-CALENDULA-CALENDAR tag a restore uses to fan back out.
        val names = calendars()
            .filter {
                it.isLocal && it.canModifyContents && !it.isManaged &&
                    (calendarIds == null || it.id in calendarIds)
            }
            .associate { it.id to it.displayName }
        if (names.isEmpty()) return emptyList()

        val idList = names.keys.joinToString(",")
        return resolver.query(
            CalendarContract.Events.CONTENT_URI,
            EventExportProjection.COLUMNS,
            // Skip soft-deleted rows and exception rows (modified occurrences /
            // cancellations) — v1 exports masters + one-offs only.
            "${CalendarContract.Events.CALENDAR_ID} IN ($idList) AND " +
                "${CalendarContract.Events.DELETED} = 0 AND " +
                "${CalendarContract.Events.ORIGINAL_ID} IS NULL",
            null,
            CalendarContract.Events.DTSTART + " ASC",
        )?.use { c ->
            c.mapRows {
                val eventId = getLong(EventExportProjection.IDX_ID)
                val calendarId = getLong(EventExportProjection.IDX_CALENDAR_ID)
                toIcsEvent(
                    reminderMinutes = queryReminders(eventId).map { it.minutes },
                    calendarName = names[calendarId],
                    allDayReminderTimeMinutes = allDayReminderTimeMinutes,
                )
            }
        } ?: emptyList()
    }

    override fun existingUids(calendarId: Long): Set<String> = resolver.query(
        CalendarContract.Events.CONTENT_URI,
        arrayOf(CalendarContract.Events.UID_2445),
        // DELETED rows linger until a sync adapter purges them; counting those
        // as present would make a re-import skip everything the user has since
        // deleted, reporting "all duplicates" and importing nothing.
        "${CalendarContract.Events.CALENDAR_ID} = ? AND " +
            "${CalendarContract.Events.UID_2445} IS NOT NULL AND " +
            "${CalendarContract.Events.DELETED} = 0",
        arrayOf(calendarId.toString()),
        null,
    )?.use { c ->
        buildSet { while (c.moveToNext()) c.getString(0)?.takeIf { it.isNotEmpty() }?.let(::add) }
    } ?: emptySet()

    override fun insertImportedEvent(
        event: ParsedIcsEvent,
        calendarId: Long,
        allDayReminderTimeMinutes: Int,
        colorPalette: List<EventColorOption>,
    ): Long {
        val values = buildImportedEventValues(
            event = event,
            calendarId = calendarId,
            // Preserve the file's UID so a re-import dedups against it; mint one
            // only when the source event carried none.
            uid = event.uid?.takeIf { it.isNotBlank() } ?: mintUid(),
            palette = colorPalette,
        )
        val uri = resolver.insert(CalendarContract.Events.CONTENT_URI, values.toContentValues())
            ?: throw WriteFailedException("import event into calendar id=$calendarId")
        val eventId = ContentUris.parseId(uri)
        val zone = ZoneId.systemDefault()
        // An all-day reminder is stored the same way a hand-created one is, so it
        // fires at the time the user picked rather than at UTC midnight — sampled
        // where it will actually fire, not at an ancient recurrence anchor
        // (see [importedAllDayReminderDate]).
        val reminderDate = if (event.isAllDay) {
            importedAllDayReminderDate(
                startDate = utcDate(event.start.toEpochMilliseconds()),
                recurrenceRule = event.recurrenceRule,
                today = LocalDate.now(zone),
            )
        } else {
            null
        }
        event.semanticReminderMinutes().forEach { minutes ->
            val providerMinutes = if (reminderDate != null) {
                toProviderAllDayMinutes(
                    semanticMinutes = minutes,
                    startDate = reminderDate,
                    zone = zone,
                    timeOfDayMinutes = allDayReminderTimeMinutes,
                )
            } else {
                minutes
            }
            insertReminderRow(eventId, providerMinutes)
        }
        return eventId
    }

    /** The account a calendar belongs to, for scoping a `Colors` lookup. */
    private fun calendarAccount(calendarId: Long): CalendarAccount? = resolver.query(
        ContentUris.withAppendedId(CalendarContract.Calendars.CONTENT_URI, calendarId),
        arrayOf(
            CalendarContract.Calendars.ACCOUNT_NAME,
            CalendarContract.Calendars.ACCOUNT_TYPE,
        ),
        null, null, null,
    )?.use { c ->
        if (c.moveToFirst()) {
            CalendarAccount(name = c.getString(0).orEmpty(), type = c.getString(1).orEmpty())
        } else {
            null
        }
    }

    private data class CalendarAccount(val name: String, val type: String)

    /**
     * The raw provider `MINUTES` to store for one of [form]'s reminders: an
     * all-day reminder is shifted to fire at [allDayReminderTimeMinutes] local
     * (see [toProviderAllDayMinutes]); a timed reminder is its lead time as-is.
     */
    private fun providerReminderMinutes(
        form: EventForm,
        minutes: Int,
        allDayReminderTimeMinutes: Int,
    ): Int = if (form.isAllDay) {
        toProviderAllDayMinutes(
            semanticMinutes = minutes,
            startDate = form.start.date.toJavaLocalDate(),
            zone = ZoneId.systemDefault(),
            timeOfDayMinutes = allDayReminderTimeMinutes,
        )
    } else {
        minutes
    }

    /** [form]'s reminders as the distinct raw provider offsets to store. */
    private fun encodedReminders(form: EventForm, allDayReminderTimeMinutes: Int): List<Int> =
        form.reminders
            .map { providerReminderMinutes(form, it, allDayReminderTimeMinutes) }
            .distinct()

    override fun insertEvent(form: EventForm, allDayReminderTimeMinutes: Int): Long {
        // A globally-unique UID so a later .ics backup/restore can identify
        // the event and not duplicate it on re-import (the provider leaves
        // this null for events it didn't sync). Older rows without one fall
        // back to a stable synthesised UID at export time (deriveIcsUid).
        val values = buildEventInsertValues(
            form,
            uid = mintUid(),
            times = form.toWriteTimes(ZoneId.systemDefault()),
        ) + eventColorColumns(form.colorKey, form.color)
            // A new row has nothing to clear: unset columns inherit the
            // calendar's colour, so only the key/raw values are written.
            .filterValues { it != null }
        val uri = resolver.insert(CalendarContract.Events.CONTENT_URI, values.toContentValues())
            ?: throw WriteFailedException("insert event into calendar id=${form.calendarId}")
        val eventId = ContentUris.parseId(uri)
        seedReminders(eventId, form, allDayReminderTimeMinutes)
        // Guests are best-effort like reminders: a row that fails to attach is
        // logged, not surfaced as a failed create. Calendula never sends an
        // invitation — it only writes the rows; the backend decides delivery.
        insertAttendees(eventId, form.attendees)
        return eventId
    }

    /**
     * Attach [form]'s reminders to a freshly inserted event. Best effort
     * (spec §8): the event exists at this point — a reminder that fails to
     * attach is logged, not surfaced as a failed create.
     */
    private fun seedReminders(eventId: Long, form: EventForm, allDayReminderTimeMinutes: Int) =
        insertReminderRows(eventId, encodedReminders(form, allDayReminderTimeMinutes))

    /** Insert one `METHOD_ALERT` reminder row per raw provider offset. */
    private fun insertReminderRows(eventId: Long, encodedMinutes: List<Int>) {
        encodedMinutes.forEach { insertReminderRow(eventId, it) }
    }

    /**
     * Best effort: the event row is already in, so a reminder that won't attach
     * costs that one alarm, not the event. Throwing would report an event that
     * was created as failed — and an import retry would then skip it as a
     * duplicate.
     */
    private fun insertReminderRow(
        eventId: Long,
        minutes: Int,
        method: Int = CalendarContract.Reminders.METHOD_ALERT,
    ) {
        val reminder = ContentValues().apply {
            put(CalendarContract.Reminders.EVENT_ID, eventId)
            put(CalendarContract.Reminders.MINUTES, minutes)
            put(CalendarContract.Reminders.METHOD, method)
        }
        val attached = try {
            resolver.insert(CalendarContract.Reminders.CONTENT_URI, reminder)
        } catch (e: Exception) {
            Log.w(TAG, "Reminder insert threw for event $eventId", e)
            null
        }
        if (attached == null) Log.w(TAG, "Failed to attach reminder ($minutes min) to event $eventId")
    }

    /**
     * A managed all-day event's reminders, encoded so they fire at
     * [allDayReminderTimeMinutes] on its **upcoming** occurrence. The event's
     * DTSTART is an ancient recurrence anchor (see [nextYearlyOccurrence]); using
     * it directly would sample a stale timezone offset, so the offset is sampled
     * at the next occurrence of the anchor's month/day instead.
     */
    private fun managedAllDayReminderMinutes(
        anchor: LocalDate,
        reminders: List<Int>,
        allDayReminderTimeMinutes: Int,
    ): List<Int> {
        val zone = ZoneId.systemDefault()
        val onDate = nextYearlyOccurrence(anchor.monthValue, anchor.dayOfMonth, LocalDate.now(zone))
        return reminders
            .map { toProviderAllDayMinutes(it, onDate, zone, allDayReminderTimeMinutes) }
            .distinct()
    }

    override fun updateEvent(
        eventId: Long,
        original: EventForm,
        updated: EventForm,
        allDayReminderTimeMinutes: Int,
    ) {
        val row = querySeriesRow(eventId)
        val values = buildEventUpdateValues(
            original = original,
            updated = updated,
            seriesDtStartMillis = row.dtStartMillis,
            seriesExdate = row.exdate,
            zone = ZoneId.systemDefault(),
        )
        if (values.isNotEmpty()) {
            updateEventRow(eventId, values.toContentValues(), "update event id=$eventId")
        }
        // Untouched reminder sets are left alone so unrelated edits can't
        // disturb provider rows the form never knew about. The diff is on the
        // form's semantic minutes; reconcile works in encoded provider minutes.
        if (updated.reminders.toSet() != original.reminders.toSet()) {
            reconcileReminders(eventId, encodedReminders(updated, allDayReminderTimeMinutes))
        }
        // Same untouched-set guard for guests: only reconcile when the form's
        // attendees actually changed, so unrelated edits never disturb the
        // organizer/resource rows the form doesn't model.
        if (updated.attendees.toSet() != original.attendees.toSet()) {
            reconcileAttendees(eventId, updated.attendees)
        }
    }

    override fun moveEvent(
        eventId: Long,
        targetCalendarId: Long,
        original: EventForm,
        updated: EventForm,
        allDayReminderTimeMinutes: Int,
    ): Long {
        // CALENDAR_ID can't be updated in place, so re-create the event on the
        // target calendar and delete the source. Everything that identifies or
        // hangs off the event is copied first; the source row is removed only
        // once the copy (including its exceptions) is complete — a failure
        // anywhere before that rolls the new event back, so the move is
        // all-or-nothing and never leaves a half-copied duplicate.
        val master = queryMoveMaster(eventId)
            ?: throw WriteFailedException("read event to move id=$eventId")
        // Keep the source UID so an .ics backup dedups and a sync adapter can
        // recognise the moved event; mint one only if the source carried none.
        val uid = master.uid?.takeIf { it.isNotEmpty() } ?: mintUid()
        val newEventId = resolver.insert(
            CalendarContract.Events.CONTENT_URI,
            buildMovedMasterValues(master.event, targetCalendarId, uid).toContentValues(),
        )?.let(ContentUris::parseId)
            ?: throw WriteFailedException("insert moved event into calendar id=$targetCalendarId")
        val detached = mutableListOf<Long>()
        try {
            copyReminderRows(fromEventId = eventId, toEventId = newEventId)
            insertAttendees(newEventId, editableAttendees(eventId))
            copyExceptions(eventId, newEventId, targetCalendarId, allDayReminderTimeMinutes, detached, master.event.description)
            // Apply the user's field edits exactly as a same-calendar "all
            // events" save would: the moved master carries the source's values,
            // so the dirty diff against [original] writes only what changed
            // (including a time or rrule edit made in the same save).
            updateEvent(newEventId, original, updated, allDayReminderTimeMinutes)
        } catch (t: Throwable) {
            // Undo the partial copy so a failed move leaves nothing behind; the
            // source is still intact (it's deleted only past this point).
            runCatching { deleteEvent(newEventId) }
            detached.forEach(::rollBackDetached)
            throw t
        }
        deleteEvent(eventId)
        return newEventId
    }

    /** The master row of the event to move, as a verbatim-insert snapshot. */
    private fun queryMoveMaster(eventId: Long): MoveMaster? = resolver.query(
        eventUri(eventId),
        MoveMasterProjection.COLUMNS,
        null, null, null,
    )?.use { c ->
        if (!c.moveToFirst()) return@use null
        val r = CursorColumnReader(c)
        MoveMaster(
            uid = r.getString(MoveMasterProjection.IDX_UID),
            event = MasterEventSnapshot(
                title = r.getString(MoveMasterProjection.IDX_TITLE).orEmpty(),
                isAllDay = r.getInt(MoveMasterProjection.IDX_ALL_DAY) != 0,
                dtStartMillis = r.getLong(MoveMasterProjection.IDX_DTSTART),
                dtEndMillis = r.getLongOrNull(MoveMasterProjection.IDX_DTEND),
                duration = r.getString(MoveMasterProjection.IDX_DURATION),
                rrule = r.getString(MoveMasterProjection.IDX_RRULE)?.takeIf { it.isNotBlank() },
                rdate = r.getString(MoveMasterProjection.IDX_RDATE),
                exdate = r.getString(MoveMasterProjection.IDX_EXDATE),
                timezone = r.getString(MoveMasterProjection.IDX_EVENT_TIMEZONE),
                availability = r.getInt(MoveMasterProjection.IDX_AVAILABILITY),
                accessLevel = r.getInt(MoveMasterProjection.IDX_ACCESS_LEVEL),
                status = r.getIntOrNull(MoveMasterProjection.IDX_STATUS),
                location = r.getString(MoveMasterProjection.IDX_LOCATION),
                description = r.getString(MoveMasterProjection.IDX_DESCRIPTION),
            ),
        )
    }

    private data class MoveMaster(val uid: String?, val event: MasterEventSnapshot)

    /** Copy every stored reminder row (raw offsets and method) onto [toEventId]. */
    private fun copyReminderRows(fromEventId: Long, toEventId: Long) = resolver.query(
        CalendarContract.Reminders.CONTENT_URI,
        arrayOf(CalendarContract.Reminders.MINUTES, CalendarContract.Reminders.METHOD),
        CalendarContract.Reminders.EVENT_ID + " = ?",
        arrayOf(fromEventId.toString()),
        null,
    )?.use { c ->
        while (c.moveToNext()) insertReminderRow(toEventId, minutes = c.getInt(0), method = c.getInt(1))
    } ?: Unit

    /**
     * The event's editable guests as [EventAttendee]s — the rows the move
     * re-creates. Mirrors the edit form's filter: the organizer and resource
     * rows (backend-owned, not user-editable) and any without an email are
     * dropped; the response status resets to "invited" on re-insert.
     */
    private fun editableAttendees(eventId: Long): List<EventAttendee> = queryAttendees(eventId)
        .filter {
            it.relationship != AttendeeRelationship.Organizer && it.type != AttendeeType.Resource
        }
        .mapNotNull { a ->
            a.email?.takeIf { it.isNotBlank() }?.let { email ->
                EventAttendee(email = email, name = a.name, optional = a.type == AttendeeType.Optional)
            }
        }

    /**
     * Carry every exception of the series [fromEventId] over to the moved series
     * [toEventId]. The moved row has no `_sync_id` yet, so exception rows would
     * never attach to it ([deleteOccurrence], [detachOccurrence]): a cancelled
     * occurrence becomes an EXDATE, a modified one an EXDATE plus a standalone
     * event on [targetCalendarId], its id added to [detached] for rollback.
     */
    private fun copyExceptions(
        fromEventId: Long,
        toEventId: Long,
        targetCalendarId: Long,
        allDayReminderTimeMinutes: Int,
        detached: MutableList<Long>,
        parentDescription: String?,
    ) {
        val exceptions = queryExceptionRows(fromEventId)
        if (exceptions.isEmpty()) return
        val zone = TimeZone.currentSystemDefault()
        exceptions.filterNot { it.isCancelled }.forEach { ex ->
            val detail = eventDetail(ex.exceptionEventId, allDayReminderTimeMinutes)
                ?: throw WriteFailedException("read modified occurrence id=${ex.exceptionEventId}")
            val endMillis = ex.dtEndMillis ?: (ex.dtStartMillis + parseRfc2445DurationMillis(ex.duration))
            val form = detail.toEditForm(ex.dtStartMillis, endMillis, zone)
                .copy(calendarId = targetCalendarId, colorKey = null)
            val parentMarker = de.jeanlucmakiola.calendula.domain.parseActivityGroupDescription(parentDescription.orEmpty()).marker
            val notes = de.jeanlucmakiola.calendula.domain.parseActivityGroupDescription(form.description).text
            val linked = if (parentMarker == null) form else form.copy(
                description = de.jeanlucmakiola.calendula.domain.activityGroupDescription(notes, parentMarker),
            )
            val detachedForm = linked
                .toDetachedOccurrence(ex.originalInstanceMillis)
            detached += insertEvent(detachedForm, allDayReminderTimeMinutes)
        }
        val values = querySeriesRow(toEventId).exdateValues(exceptions.map { it.originalInstanceMillis })
        updateEventRow(toEventId, values, "exdate moved exceptions event id=$toEventId")
    }

    /** The series' exception rows (modified + cancelled), oldest occurrence first. */
    private fun queryExceptionRows(seriesEventId: Long): List<ExceptionRowSnapshot> {
        val row = querySeriesRow(seriesEventId)
        val match = if (row.syncId == null) {
            "${CalendarContract.Events.ORIGINAL_ID} = ?"
        } else {
            "(${CalendarContract.Events.ORIGINAL_ID} = ? OR " +
                "(${CalendarContract.Events.ORIGINAL_SYNC_ID} = ? AND ${CalendarContract.Events.CALENDAR_ID} = ?))"
        }
        val args = if (row.syncId == null) arrayOf(seriesEventId.toString()) else {
            arrayOf(seriesEventId.toString(), row.syncId, row.calendarId.toString())
        }
        return resolver.query(
            CalendarContract.Events.CONTENT_URI,
            ExceptionProjection.COLUMNS,
            "$match AND ${CalendarContract.Events.DELETED} = 0",
            args,
            CalendarContract.Events.ORIGINAL_INSTANCE_TIME + " ASC",
        )?.use { c ->
            c.mapRows {
                ExceptionRowSnapshot(
                    exceptionEventId = getLong(ExceptionProjection.IDX_ID),
                    originalInstanceMillis = getLong(ExceptionProjection.IDX_ORIGINAL_INSTANCE_TIME),
                    isCancelled = getIntOrNull(ExceptionProjection.IDX_STATUS) == CalendarContract.Events.STATUS_CANCELED,
                    dtStartMillis = getLong(ExceptionProjection.IDX_DTSTART),
                    dtEndMillis = getLongOrNull(ExceptionProjection.IDX_DTEND),
                    duration = getString(ExceptionProjection.IDX_DURATION),
                )
            }
        } ?: throw WriteFailedException("query exceptions for event id=$seriesEventId")
    }

    override fun updateOccurrence(
        eventId: Long,
        beginMillis: Long,
        original: EventForm,
        form: EventForm,
        allDayReminderTimeMinutes: Int,
    ): Long {
        val row = querySeriesRow(eventId)
        // Not a series, so there is no occurrence to single out: the row *is* the
        // event, and an exception with nothing to be an exception to would leave
        // an orphan holding the edit (the same test deleteOccurrence makes).
        if (!row.recurs) {
            updateEvent(eventId, original, form, allDayReminderTimeMinutes)
            return eventId
        }
        // EXDATE needs no _sync_id; a modified exception does.
        if (row.syncId == null) {
            return detachOccurrence(eventId, beginMillis, row, form, allDayReminderTimeMinutes)
        }
        // The provider clones the series row and applies these values on top.
        val values = buildOccurrenceExceptionValues(
            form = form,
            originalInstanceMillis = beginMillis,
            zone = ZoneId.systemDefault(),
        )
        val uri = resolver.insert(
            ContentUris.withAppendedId(CalendarContract.Events.CONTENT_EXCEPTION_URI, eventId),
            values.toContentValues(),
        ) ?: throw WriteFailedException("modify occurrence event id=$eventId begin=$beginMillis")
        val exceptionId = ContentUris.parseId(uri)
        form.colorKey?.let { key ->
            resolver.update(
                eventUri(exceptionId),
                ContentValues().apply { put(CalendarContract.Events.EVENT_COLOR_KEY, key) },
                null, null,
            )
        }
        // Whether the provider copied the parent's reminder rows is its
        // business — reconciling against the actual rows handles both ways.
        reconcileReminders(exceptionId, encodedReminders(form, allDayReminderTimeMinutes))
        reconcileAttendees(exceptionId, form.attendees)
        return exceptionId
    }

    /**
     * "Edit only this event" on a series with **no `_sync_id`**: drop the
     * occurrence from the parent with EXDATE and insert the edited values as a
     * standalone event on the same calendar.
     *
     * A modified exception attaches to its parent only through `ORIGINAL_SYNC_ID`,
     * exactly like the cancelled one [deleteOccurrence] documents; with no
     * `_sync_id` the link never forms and the edit is lost (Codeberg #234).
     * EXDATE plus a standalone row needs no link — what a detached instance
     * degrades to without a `RECURRENCE-ID` to carry it.
     *
     * The detached row keeps no stored link back to its series, so: it no longer
     * travels with it ([moveEvent] copies the master and its `ORIGINAL_ID`
     * children, and this is neither); its EXDATE hole is an absolute instant, so
     * re-timing the whole series brings the occurrence back beside the copy (a
     * #47 delete resurrects the same way); and it is built from the form, not
     * cloned, so `ORGANIZER`, `STATUS` and the attendee rows [reconcileAttendees]
     * preserves are dropped — the same limitation as [moveEvent].
     *
     * Insert first, so a failure leaves the series untouched
     * ([updateEventFromOccurrence]'s discipline); roll the new row back if the
     * EXDATE update then fails, since it would be a visible duplicate. The
     * reverse order risks the worse outcome — an excluded occurrence with no
     * replacement, i.e. an edit that quietly deletes.
     */
    private fun detachOccurrence(
        eventId: Long,
        beginMillis: Long,
        row: SeriesRow,
        form: EventForm,
        allDayReminderTimeMinutes: Int,
    ): Long {
        // Already detached (or deleted) from a stale screen still pointing at the
        // parent: the EXDATE merge would fold the repeat away and still report a
        // changed row, quietly leaving a *second* standalone copy.
        if (exdateContains(row.exdate, beginMillis, row.allDay != 0, row.timezone)) {
            throw NoSuchEventException(eventId)
        }
        // Reminders, guests and colour come along like any new event, and so does
        // a fresh UID — the detached row is a separate event now, and sharing the
        // parent's would collide with it in .ics restore dedup.
        val detachedId = insertEvent(form.toDetachedOccurrence(beginMillis), allDayReminderTimeMinutes)
        // Rows touched, not occurrences excluded — 1 whenever the series row still
        // exists. It catches the row disappearing under us, not an EXDATE the
        // provider's expansion fails to match.
        try {
            updateEventRow(
                eventId,
                row.exdateValues(listOf(beginMillis)),
                "exdate occurrence for edit, event id=$eventId begin=$beginMillis",
            )
        } catch (t: Throwable) {
            rollBackDetached(detachedId)
            throw t
        }
        return detachedId
    }

    /**
     * Undo the standalone row [detachOccurrence] inserted before its EXDATE
     * update failed. Best effort: the caller is already throwing, and the worst
     * case is the duplicate we were avoiding — never a lost occurrence.
     */
    private fun rollBackDetached(detachedId: Long) {
        runCatching { deleteEvent(detachedId) }.onFailure {
            Log.w(TAG, "Failed to roll back detached occurrence $detachedId", it)
        }
    }

    override fun updateEventFromOccurrence(
        eventId: Long,
        beginMillis: Long,
        original: EventForm,
        updated: EventForm,
        allDayReminderTimeMinutes: Int,
    ): Long {
        val row = querySeriesRow(eventId)
        // From the first occurrence on (or with no rule to split) this is
        // just a series update.
        if (row.rrule.isNullOrBlank() || beginMillis <= row.dtStartMillis) {
            updateEvent(eventId, original, updated, allDayReminderTimeMinutes)
            return eventId
        }
        // Insert the new series first: if it fails, the original is untouched.
        val newEventId = insertEvent(updated, allDayReminderTimeMinutes)
        carrySplitExdate(newEventId, row, beginMillis, original, updated)
        truncateSeries(eventId, row, beginMillis)
        return newEventId
    }

    /**
     * Carry the [parent]'s exclusions for occurrences past [beginMillis] onto the
     * series [newEventId] that now owns them, re-timed by the shift the split
     * applied ([shiftedExdate]/[exdateAfter]). [insertEvent] builds the new row
     * from the form, which knows nothing about them, so without this every
     * occurrence the user had deleted from the tail of the series comes back.
     *
     * The whole time/recurrence set rides along with EXDATE for the reason
     * [buildOccurrenceExdateValues] documents: on its own the provider does not
     * read an EXDATE write as a recurrence change, and leaves the instances it
     * expanded on insert standing.
     *
     * A failure rolls the new series back and throws, so the split fails whole
     * rather than landing with the exclusions quietly dropped — the parent is
     * still untruncated at this point, so the event is left exactly as it was.
     */
    private fun carrySplitExdate(
        newEventId: Long,
        parent: SeriesRow,
        beginMillis: Long,
        original: EventForm,
        updated: EventForm,
    ) {
        // Dropping the recurrence in the same save leaves a one-off tail, and an
        // exclusion means nothing on a row that doesn't recur.
        if (updated.rrule.isNullOrBlank()) return
        val carried = shiftedExdate(
            existingExdate = exdateAfter(
                parent.exdate,
                beginMillis,
                original.isAllDay,
                parent.timezone,
            ),
            original = original,
            updated = updated,
            zone = ZoneId.systemDefault(),
        ) ?: return
        val values = querySeriesRow(newEventId).timeColumns().apply {
            put(CalendarContract.Events.EXDATE, carried)
        }
        try {
            updateEventRow(newEventId, values, "carry exdate onto split series id=$newEventId")
        } catch (t: Throwable) {
            runCatching { deleteEvent(newEventId) }
            throw t
        }
    }

    override fun deleteEventFromOccurrence(eventId: Long, beginMillis: Long) {
        val row = querySeriesRow(eventId)
        // From the first occurrence on = the whole series; also the fallback
        // when there is no RRULE to truncate.
        if (row.rrule.isNullOrBlank() || beginMillis <= row.dtStartMillis) {
            deleteEvent(eventId)
            return
        }
        truncateSeries(eventId, row, beginMillis)
    }

    /**
     * End [row]'s series just before the occurrence at [beginMillis]. The
     * provider regenerates an event's cached instances only from the values
     * carried by the update itself — an RRULE-only update leaves the old
     * instances standing (observed on-device: the truncated occurrence kept
     * showing) — so the entire time-related set travels together, with only
     * the RRULE actually changing.
     */
    private fun truncateSeries(eventId: Long, row: SeriesRow, beginMillis: Long) {
        requireNotNull(row.rrule) { "truncateSeries needs a recurring row" }
        val values = row.timeColumns().apply {
            put(
                CalendarContract.Events.RRULE,
                rruleTruncatedAt(row.rrule, untilUtcMillis = row.truncationCutoff(beginMillis)),
            )
        }
        updateEventRow(eventId, values, "truncate series event id=$eventId begin=$beginMillis")
    }

    /** The series anchor: every time-related column of the Events row. */
    private fun querySeriesRow(eventId: Long): SeriesRow = resolver.query(
        eventUri(eventId),
        arrayOf(
            CalendarContract.Events.DTSTART,
            CalendarContract.Events.RRULE,
            CalendarContract.Events.EVENT_TIMEZONE,
            CalendarContract.Events.DURATION,
            CalendarContract.Events.ALL_DAY,
            CalendarContract.Events._SYNC_ID,
            CalendarContract.Events.EXDATE,
            CalendarContract.Events.RDATE,
            CalendarContract.Events.CALENDAR_ID,
            CalendarContract.Events.ORIGINAL_ID,
            CalendarContract.Events.ORIGINAL_SYNC_ID,
        ),
        null, null, null,
    )?.use { c ->
        if (c.moveToFirst()) {
            SeriesRow(
                dtStartMillis = c.getLong(0),
                rrule = c.getString(1),
                timezone = c.getString(2),
                duration = c.getString(3),
                allDay = c.getInt(4),
                syncId = c.getString(5),
                exdate = c.getString(6),
                rdate = c.getString(7),
                calendarId = c.getLong(8),
                originalId = if (c.isNull(9)) null else c.getLong(9),
                originalSyncId = c.getString(10),
            )
        } else {
            null
        }
    } ?: throw WriteFailedException("read series row of event id=$eventId")

    private data class SeriesRow(
        val dtStartMillis: Long,
        val rrule: String?,
        val timezone: String?,
        val duration: String?,
        val allDay: Int,
        /** Null on a local calendar (and before a synced event's first push). */
        val syncId: String? = null,
        val exdate: String? = null,
        val rdate: String? = null,
        val calendarId: Long = 0L,
        val originalId: Long? = null,
        val originalSyncId: String? = null,
    ) {
        /**
         * Whether this row expands into more than itself. RDATE counts as much as
         * RRULE: a sync adapter may list the occurrences instead of naming a rule,
         * and the provider expands either — as does the read side, which marks
         * such a row recurring too.
         */
        val recurs: Boolean get() = !rrule.isNullOrBlank() || !rdate.isNullOrBlank()

        /**
         * The time/recurrence set a series write carries together: the provider
         * re-expands instances only from what the update itself holds.
         */
        fun timeColumns(): ContentValues = ContentValues().apply {
            put(CalendarContract.Events.DTSTART, dtStartMillis)
            put(CalendarContract.Events.RRULE, rrule)
            put(CalendarContract.Events.DURATION, duration)
            put(CalendarContract.Events.EVENT_TIMEZONE, timezone)
            put(CalendarContract.Events.ALL_DAY, allDay)
        }

        /** This row's columns with [occurrences] added to EXDATE ([buildOccurrencesExdateValues]). */
        fun exdateValues(occurrences: List<Long>): Map<String, Any?> = buildOccurrencesExdateValues(
            existingExdate = exdate,
            occurrences = occurrences,
            dtStartMillis = dtStartMillis,
            rrule = rrule,
            rdate = rdate,
            duration = duration,
            timezone = timezone,
            allDay = allDay,
        )

        /** UNTIL cutoff for ending the series before the occurrence at [beginMillis]. */
        fun truncationCutoff(beginMillis: Long): Long = previousLocalDayEndUtcMillis(
            beginMillis = beginMillis,
            zone = runCatching { ZoneId.of(timezone ?: "UTC") }.getOrDefault(ZoneOffset.UTC),
        )
    }

    /**
     * Make the event's reminder rows match [targetMinutes] — the raw provider
     * offsets to store (already encoded via [encodedReminders], so all-day shifts
     * are baked in and the diff matches the stored rows). Rows with other offsets
     * are deleted, missing ones inserted as best-effort ALERTs (like insertEvent).
     * Rows whose minutes survive keep their method.
     */
    private fun reconcileReminders(eventId: Long, targetMinutes: List<Int>) {
        val target = targetMinutes.toSet()
        val existing = queryReminders(eventId).map { it.minutes }.toSet()
        (existing - target).forEach { minutes ->
            resolver.delete(
                CalendarContract.Reminders.CONTENT_URI,
                CalendarContract.Reminders.EVENT_ID + " = ? AND " +
                    CalendarContract.Reminders.MINUTES + " = ?",
                arrayOf(eventId.toString(), minutes.toString()),
            )
        }
        insertReminderRows(eventId, (target - existing).toList())
    }

    private fun EventAttendee.key(): String = emailKey(email)

    /** Distinct guests by email; blanks dropped (we key and write on the address). */
    private fun List<EventAttendee>.distinctByEmail(): List<EventAttendee> {
        val seen = HashSet<String>()
        return filter { it.email.isNotBlank() && seen.add(it.key()) }
    }

    private fun attendeeValues(eventId: Long, attendee: EventAttendee): ContentValues =
        ContentValues().apply {
            put(CalendarContract.Attendees.EVENT_ID, eventId)
            put(CalendarContract.Attendees.ATTENDEE_EMAIL, attendee.email.trim())
            attendee.name.trim().takeIf { it.isNotEmpty() }
                ?.let { put(CalendarContract.Attendees.ATTENDEE_NAME, it) }
            // A plain guest — never the organizer (we don't fabricate scheduling
            // identity; the backend owns that). Invited = awaiting their reply.
            put(
                CalendarContract.Attendees.ATTENDEE_RELATIONSHIP,
                CalendarContract.Attendees.RELATIONSHIP_ATTENDEE,
            )
            put(CalendarContract.Attendees.ATTENDEE_TYPE, attendee.providerType())
            put(
                CalendarContract.Attendees.ATTENDEE_STATUS,
                CalendarContract.Attendees.ATTENDEE_STATUS_INVITED,
            )
        }

    private fun EventAttendee.providerType(): Int = if (optional) {
        CalendarContract.Attendees.TYPE_OPTIONAL
    } else {
        CalendarContract.Attendees.TYPE_REQUIRED
    }

    /** Best-effort attendee inserts (like reminders); emails are never logged. */
    private fun insertAttendees(eventId: Long, attendees: List<EventAttendee>) {
        attendees.distinctByEmail().forEach { attendee ->
            if (resolver.insert(
                    CalendarContract.Attendees.CONTENT_URI,
                    attendeeValues(eventId, attendee),
                ) == null
            ) {
                Log.w(TAG, "Failed to attach a guest to event $eventId")
            }
        }
    }

    private data class AttendeeRow(
        val id: Long,
        val email: String,
        val relationship: Int,
        val type: Int,
    ) {
        val key: String get() = emailKey(email)
    }

    private fun queryAttendeeRows(eventId: Long): List<AttendeeRow> = resolver.query(
        CalendarContract.Attendees.CONTENT_URI,
        arrayOf(
            CalendarContract.Attendees._ID,
            CalendarContract.Attendees.ATTENDEE_EMAIL,
            CalendarContract.Attendees.ATTENDEE_RELATIONSHIP,
            CalendarContract.Attendees.ATTENDEE_TYPE,
        ),
        CalendarContract.Attendees.EVENT_ID + " = ?",
        arrayOf(eventId.toString()),
        null,
    )?.use { c ->
        buildList {
            while (c.moveToNext()) {
                add(
                    AttendeeRow(
                        id = c.getLong(0),
                        email = c.getString(1).orEmpty(),
                        relationship = c.getInt(2),
                        type = c.getInt(3),
                    ),
                )
            }
        }
    } ?: emptyList()

    /**
     * Make the event's *editable* guest rows match [attendees]. Only rows we
     * own — has an email, not the organizer, not a resource — are reconciled;
     * everything else the backend put there is left untouched. Matched rows keep
     * their response status (only the required/optional type is updated if it
     * changed); dropped rows are deleted; new guests inserted. Calendula sends
     * nothing — the backend decides if anyone is notified on sync.
     */
    private fun reconcileAttendees(eventId: Long, attendees: List<EventAttendee>) {
        val target = attendees.distinctByEmail()
        val targetByKey = target.associateBy { it.key() }
        val editable = queryAttendeeRows(eventId).filter {
            it.email.isNotBlank() &&
                it.relationship != CalendarContract.Attendees.RELATIONSHIP_ORGANIZER &&
                it.type != CalendarContract.Attendees.TYPE_RESOURCE
        }
        val editableKeys = editable.map { it.key }.toSet()
        editable.forEach { row ->
            val want = targetByKey[row.key]
            if (want == null) {
                resolver.delete(
                    CalendarContract.Attendees.CONTENT_URI,
                    CalendarContract.Attendees._ID + " = ?",
                    arrayOf(row.id.toString()),
                )
            } else if (row.type != want.providerType()) {
                resolver.update(
                    CalendarContract.Attendees.CONTENT_URI,
                    ContentValues().apply {
                        put(CalendarContract.Attendees.ATTENDEE_TYPE, want.providerType())
                    },
                    CalendarContract.Attendees._ID + " = ?",
                    arrayOf(row.id.toString()),
                )
            }
        }
        insertAttendees(eventId, target.filterNot { it.key() in editableKeys })
    }

    private fun eventUri(eventId: Long): Uri =
        ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId)

    /** Update the Events row [eventId]; [what] names the write when no row was touched. */
    private fun updateEventRow(eventId: Long, values: ContentValues, what: String) {
        if (resolver.update(eventUri(eventId), values, null, null) == 0) throw WriteFailedException(what)
    }

    private fun updateEventRow(eventId: Long, values: Map<String, Any?>, what: String) =
        updateEventRow(eventId, values.toContentValues(), what)

    private fun Map<String, Any?>.toContentValues(): ContentValues =
        ContentValues().also { cv ->
            forEach { (column, value) ->
                when (value) {
                    null -> cv.putNull(column)
                    is String -> cv.put(column, value)
                    is Long -> cv.put(column, value)
                    is Int -> cv.put(column, value)
                    // Only the type, never the value — a cell value can be event content.
                    else -> error("Unsupported value type for column '$column': ${value::class.simpleName}")
                }
            }
        }

    override fun deleteEvent(eventId: Long) {
        val deleted = resolver.delete(
            eventUri(eventId),
            null, null,
        )
        if (deleted == 0) throw WriteFailedException("delete event id=$eventId")
    }

    override fun deleteOccurrence(eventId: Long, beginMillis: Long) {
        val row = querySeriesRow(eventId)
        if (row.originalId != null || !row.originalSyncId.isNullOrBlank()) {
            // Removing an existing modified exception would resurrect its
            // original occurrence. Keep the link and turn it into a cancelled
            // exception instead.
            updateEventRow(
                eventId,
                mapOf(CalendarContract.Events.STATUS to CalendarContract.Events.STATUS_CANCELED),
                "cancel modified occurrence event id=$eventId",
            )
            return
        }
        // Not a series, so the row *is* the event: an exclusion would put a
        // recurrence set on a one-off, an exception would leave an orphan.
        if (!row.recurs) {
            deleteEvent(eventId)
            return
        }
        if (row.syncId == null) {
            // No _sync_id — a local calendar, or a synced event not pushed yet.
            // A cancelled exception can only attach to its parent through
            // ORIGINAL_SYNC_ID, so with none the link never forms and the
            // provider's expansion of the *parent* collapses, taking every other
            // occurrence with it (#47 on a local calendar). EXDATE needs no link.
            // Calendula's own contact special-date calendars are local and hold
            // yearly series, so this path is reached in normal use.
            updateEventRow(
                eventId,
                row.exdateValues(listOf(beginMillis)),
                "exdate occurrence event id=$eventId begin=$beginMillis",
            )
            return
        }
        // A cancelled exception row hides exactly this occurrence; the sync
        // adapter turns it into an EXDATE/cancelled VEVENT upstream. It carries
        // the full time set (DTSTART + DURATION + zone) so the provider derives a
        // single instance rather than cloning the master's RRULE — the same trap
        // the edit path documents (Codeberg #16).
        val values = buildOccurrenceCancelValues(
            originalInstanceMillis = beginMillis,
            dtStartMillis = beginMillis,
            duration = row.duration,
            timezone = row.timezone,
            allDay = row.allDay,
        )
        val uri = ContentUris.withAppendedId(
            CalendarContract.Events.CONTENT_EXCEPTION_URI, eventId,
        )
        resolver.insert(uri, values.toContentValues())
            ?: throw WriteFailedException("cancel occurrence event id=$eventId begin=$beginMillis")
    }

    override fun registerChangeListener(listener: () -> Unit) {
        val obs = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                listener()
            }
        }
        synchronized(observerLock) {
            observers[listener] = obs
            // Attach now if we already hold the permission; otherwise it stays
            // pending and re-attaches on the first read after the grant.
            registerObserverLocked(obs)
        }
    }

    override fun unregisterChangeListener(listener: () -> Unit) {
        synchronized(observerLock) {
            observers.remove(listener)?.let { obs ->
                if (registeredObservers.remove(obs)) resolver.unregisterContentObserver(obs)
            }
        }
    }

    private fun queryAttendees(eventId: Long): List<Attendee> = resolver.query(
        CalendarContract.Attendees.CONTENT_URI,
        AttendeeProjection.COLUMNS,
        CalendarContract.Attendees.EVENT_ID + " = ?",
        arrayOf(eventId.toString()),
        null,
    )?.use { c -> c.mapRows { toAttendee() } } ?: emptyList()

    private fun queryReminders(eventId: Long): List<Reminder> = resolver.query(
        CalendarContract.Reminders.CONTENT_URI,
        ReminderProjection.COLUMNS,
        CalendarContract.Reminders.EVENT_ID + " = ?",
        arrayOf(eventId.toString()),
        null,
    )?.use { c -> c.mapRows { toReminder() } } ?: emptyList()

    /** A fresh globally-unique `UID_2445`, for an event that carries none of its own. */
    private fun mintUid(): String = "${UUID.randomUUID()}@calendula"

    /** The `CAL_SYNC2` marker value identifying a managed calendar's [type]. */
    private fun markerFor(type: SpecialDateType): String = when (type) {
        SpecialDateType.Birthday -> "$MANAGED_MARKER_PREFIX:birthday"
        SpecialDateType.Anniversary -> "$MANAGED_MARKER_PREFIX:anniversary"
        SpecialDateType.Custom -> "$MANAGED_MARKER_PREFIX:custom"
    }

    /** Inverse of [markerFor]; null for a value that isn't one of ours. */
    private fun typeForMarker(marker: String?): SpecialDateType? =
        SpecialDateType.entries.firstOrNull { markerFor(it) == marker }

    private companion object {
        const val TAG = "CalendarDataSource"

        /** Normalised key an attendee is matched/deduped on (case-insensitive email). */
        fun emailKey(email: String): String = email.trim().lowercase()

        /**
         * Shared account for every app-created local calendar, so they group
         * together (by account) in the filter sheet and calendar manager.
         */
        const val LOCAL_ACCOUNT_NAME = "Calendula"

        /**
         * Column and namespace for the special-dates marker (shared with the
         * calendar projection, which reads it into [CalendarSource.isManaged]).
         * CAL_SYNC1 already holds the local-calendar description, so it uses CAL_SYNC2.
         */
        val MANAGED_MARKER_COLUMN: String = CalendarProjection.MANAGED_MARKER_COLUMN
        const val MANAGED_MARKER_PREFIX = CalendarProjection.MANAGED_MARKER_PREFIX

        /**
         * How far ahead/behind a search looks for a recurring event's nearest
         * occurrence (~2 years). Wide enough for everyday series; a series that
         * next fires beyond it falls back to its series-start date.
         */
        const val OCCURRENCE_WINDOW_MILLIS = 2L * 365 * 24 * 60 * 60 * 1000

        /**
         * Tokens the SQL pre-filter is built from. Bounds the statement for a
         * pasted paragraph; the ranker still requires every token, so a capped
         * search returns fewer rows to check, never more hits.
         */
        const val MAX_SEARCH_TOKENS = 8
    }
}
