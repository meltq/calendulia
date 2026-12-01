package de.jeanlucmakiola.calendula.ui.edit

import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import de.jeanlucmakiola.calendula.data.calendar.CalendarRepository
import de.jeanlucmakiola.calendula.data.calendar.NoSuchEventException
import de.jeanlucmakiola.calendula.data.calendar.LoadedWeeklyActivity
import de.jeanlucmakiola.calendula.data.calendar.loadWeeklyActivity
import de.jeanlucmakiola.calendula.data.calendar.ActivityWriteResult
import de.jeanlucmakiola.calendula.data.calendar.ActivityGroupEditException
import de.jeanlucmakiola.calendula.data.calendar.updateWeeklyActivity
import de.jeanlucmakiola.calendula.data.ics.IcsExporter
import de.jeanlucmakiola.calendula.data.prefs.CalendarPrefs
import de.jeanlucmakiola.calendula.data.prefs.SettingsPrefs
import de.jeanlucmakiola.calendula.data.time.ZoneSource
import de.jeanlucmakiola.calendula.data.prefs.firstDayOfWeek
import de.jeanlucmakiola.calendula.data.prefs.resolveDefaultEventDuration
import de.jeanlucmakiola.calendula.data.prefs.resolveDefaultReminder
import de.jeanlucmakiola.calendula.domain.canSaveApartFromSeries
import de.jeanlucmakiola.calendula.domain.AccessLevel
import de.jeanlucmakiola.calendula.domain.Availability
import de.jeanlucmakiola.calendula.domain.EventStatus
import de.jeanlucmakiola.calendula.domain.CalendarSource
import de.jeanlucmakiola.calendula.domain.EditSnapshot
import de.jeanlucmakiola.calendula.domain.EventAttendee
import de.jeanlucmakiola.calendula.domain.EventColorOption
import de.jeanlucmakiola.calendula.domain.EventDetail
import de.jeanlucmakiola.calendula.domain.EventForm
import de.jeanlucmakiola.calendula.domain.nextFullHour
import de.jeanlucmakiola.calendula.domain.toFormTime
import de.jeanlucmakiola.calendula.domain.resolvedZone
import de.jeanlucmakiola.calendula.domain.startInstant
import de.jeanlucmakiola.calendula.domain.withEnd
import de.jeanlucmakiola.calendula.domain.withStart
import de.jeanlucmakiola.calendula.domain.withTimes
import de.jeanlucmakiola.calendula.domain.withTimezone
import de.jeanlucmakiola.calendula.domain.EventFormField
import de.jeanlucmakiola.calendula.domain.RecurringWriteScope
import de.jeanlucmakiola.calendula.domain.atOccurrence
import de.jeanlucmakiola.calendula.domain.isEventTarget
import de.jeanlucmakiola.calendula.domain.populatedFields
import de.jeanlucmakiola.calendula.domain.problems
import de.jeanlucmakiola.calendula.domain.toEditSnapshot
import de.jeanlucmakiola.calendula.domain.toEditForm
import de.jeanlucmakiola.calendula.domain.WeeklyActivitySchedule
import de.jeanlucmakiola.calendula.domain.FormTime
import de.jeanlucmakiola.calendula.domain.restoreRecurringActivityForm
import de.jeanlucmakiola.calendula.domain.recurringActivityForms
import de.jeanlucmakiola.calendula.domain.weeklyActivityTimesOn
import de.jeanlucmakiola.calendula.domain.ONE_OFF_ACTIVITY_RULE
import de.jeanlucmakiola.calendula.domain.parseActivityGroupDescription
import de.jeanlucmakiola.calendula.domain.activityGroupDescription
import de.jeanlucmakiola.calendula.domain.WeeklyActivityStep
import de.jeanlucmakiola.calendula.domain.WeeklyActivityPlanProblem
import de.jeanlucmakiola.calendula.ui.detail.EventDetailViewModel.Companion.NO_OCCURRENCE_TIME
import de.jeanlucmakiola.calendula.ui.common.DeleteOutcome
import de.jeanlucmakiola.calendula.ui.common.tryDeleteEvent
import de.jeanlucmakiola.calendula.ui.common.stageEventShare
import de.jeanlucmakiola.floret.android.stateWhileSubscribed
import de.jeanlucmakiola.floret.di.IoDispatcher
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.plus
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import javax.inject.Inject

private const val TAG = "EventEdit"

/** Any line break, with the whitespace around it, as one match. */
private val LINE_BREAK = Regex("""[ \t]*\R[ \t]*""")

/**
 * Title and location are single-line provider columns that several CalDAV
 * servers (Open-Xchange among them, #331) store as `VARCHAR(255)` and
 * silently truncate past that on sync, with no error surfaced back to the
 * app. 255 is the common floor, so it's what Calendula enforces up front.
 */
internal const val MAX_SINGLE_LINE_FIELD = 255

/**
 * Caps [new] at [max] chars, but only while growing past it — an [old] value
 * that already exceeds [max] (imported, or synced in from elsewhere) may
 * still shrink freely, it just can't grow any further. Never splits a
 * surrogate pair at the cut point.
 */
internal fun capLength(new: String, old: String, max: Int = MAX_SINGLE_LINE_FIELD): String = when {
    new.length <= max || new.length <= old.length -> new
    old.length >= max -> old
    else -> new.take(max).let { if (it.isNotEmpty() && it.last().isHighSurrogate()) it.dropLast(1) else it }
}

/**
 * Where a prefilled [EventEditViewModel.openImported] form came from. The sources
 * want different reminder handling (#49), and differ in whether they own the
 * event's length ([ownsDuration], #54) — one that does is never restretched to the
 * default-duration setting.
 */
enum class ImportSource(internal val ownsDuration: Boolean) {
    /**
     * An external `ACTION_INSERT` intent that named both ends (another app/widget,
     * e.g. Google Maps), or an in-app duplicate. It carries no reminders of its
     * own, so the settings default is applied automatically, exactly like an
     * in-app new event; its span, though, is the caller's.
     */
    Insert(ownsDuration = true),

    /**
     * An `ACTION_INSERT` that named only a start. Reminders behave as for
     * [Insert], but the length is ours to pick, so the default-duration setting
     * applies just like an in-app new event.
     */
    InsertOpenEnded(ownsDuration = false),

    /**
     * A parsed single-event `.ics` file. Its own reminders are respected; the
     * settings default is offered through [EventEditViewModel.importReminderPrompt]
     * rather than silently applied or suppressed. Its span is the file's.
     */
    File(ownsDuration = true),
}

/**
 * A pending offer to swap an imported `.ics` event's reminders for the settings
 * default (#49). [currentReminderCount] is what the file carried (0 or more);
 * [defaultReminders] is what accepting would set.
 */
data class ImportReminderPrompt(
    val currentReminderCount: Int,
    val defaultReminders: List<Int>,
)

/**
 * Holds the event form being composed. The form's calendar id resolves to
 * (user pick > first active writable calendar); the resolved value is what the UI
 * shows and what gets saved.
 */
@HiltViewModel
class EventEditViewModel @Inject constructor(
    private val repository: CalendarRepository,
    private val prefs: CalendarPrefs,
    private val settingsPrefs: SettingsPrefs,
    private val icsExporter: IcsExporter,
    @IoDispatcher private val io: CoroutineDispatcher,
    private val zoneSource: ZoneSource,
) : ViewModel() {

    /** The zone the form's unpinned times are read in, for the screen to show them in too. */
    val zone: StateFlow<TimeZone> = zoneSource.zone
        .stateIn(viewModelScope, SharingStarted.Eagerly, zoneSource.current())

    private val _form = MutableStateFlow<EventForm?>(null)
    private val _saveState = MutableStateFlow<SaveUiState>(SaveUiState.Idle)
    // Problems stay hidden until the first save attempt, so a half-filled
    // form isn't already shouting errors.
    private val _showProblems = MutableStateFlow(false)
    // Fields added through the "more fields" picker; folds back on reset().
    // openForEdit seeds it with the sections that already hold values.
    private val _revealed = MutableStateFlow<Set<EventFormField>>(emptySet())
    // Set while the form edits an existing event instead of composing a new one.
    private val _editTarget = MutableStateFlow<EditTarget?>(null)
    private val _activity = MutableStateFlow<LoadedWeeklyActivity>(LoadedWeeklyActivity.NotGrouped)
    private val _loadFailed = MutableStateFlow(false)
    // True once the user has hand-edited the reminders on a new event, which
    // freezes the auto-applied default: switching calendars no longer overwrites
    // their choice. Reset with the form.
    private val _remindersTouched = MutableStateFlow(false)
    // Same freeze for the default duration (#54): once the user has set an end
    // time by hand, switching calendars no longer stretches the event.
    private val _durationTouched = MutableStateFlow(false)
    // A one-time offer, raised when a .ics import opens, to replace the file's
    // reminders with the settings default (#49). Null while there's nothing to ask.
    private val _importReminderPrompt = MutableStateFlow<ImportReminderPrompt?>(null)
    // The form as the user received it: the loaded event, or a new form with its
    // prefill and auto-applied defaults. Anything else is an unsaved change.
    private val _baseline = MutableStateFlow<EventForm?>(null)
    // Bumped by reset(), so work started for a closed form never lands on the next.
    private var session = 0

    /** True when the event to edit couldn't be loaded; the screen closes itself. */
    val loadFailed: StateFlow<Boolean> = _loadFailed.asStateFlow()

    /** Pending "apply your default reminder?" offer for a `.ics` import; null when none. */
    val importReminderPrompt: StateFlow<ImportReminderPrompt?> = _importReminderPrompt.asStateFlow()

    /**
     * The event being edited plus everything the form saw at load time.
     * For recurring events the write scope is chosen at save time; the
     * tapped occurrence's [beginMillis]/[endMillis] anchor occurrence-level
     * writes and the conflict re-read. [zone] is pinned at load so a device
     * timezone change mid-edit can't fake a conflict.
     */
    private data class EditTarget(
        val eventId: Long,
        val snapshot: EditSnapshot,
        val beginMillis: Long,
        val endMillis: Long,
        val zone: TimeZone,
        /** The event as loaded, on the tapped occurrence's times — what Share exports. */
        val detail: EventDetail,
    ) {
        val original: EventForm get() = snapshot.form
    }

    private data class LocalInputs(
        val form: EventForm?,
        val saveState: SaveUiState,
        val showProblems: Boolean,
        val revealed: Set<EventFormField>,
        val editTarget: EditTarget?,
    )

    private data class ReminderDefaults(
        val timed: List<Int>,
        val allDay: List<Int>,
        val timedOverrides: Map<Long, List<Int>>,
        val allDayOverrides: Map<Long, List<Int>>,
    ) {
        /** The default reminders for an event on [calendarId] of the given kind. */
        fun resolveFor(calendarId: Long?, isAllDay: Boolean): List<Int> = resolveDefaultReminder(
            timedGlobal = timed,
            allDayGlobal = allDay,
            timedOverrides = timedOverrides,
            allDayOverrides = allDayOverrides,
            calendarId = calendarId,
            isAllDay = isAllDay,
        )
    }

    private data class ExternalInputs(
        val writable: List<CalendarSource>,
        val hidden: Set<Long>,
        val defaultFields: Set<EventFormField>,
        val allowColorOnUnsupported: Boolean,
        val autofocusTitle: Boolean,
    )

    /** Every calendar the provider exposes; the source for both lists below. */
    private val allCalendars: Flow<List<CalendarSource>> =
        repository.calendars().catch { emit(emptyList()) }

    /**
     * The calendars a new event can be saved to ([isEventTarget]): writable,
     * switched on, not a contact-filled mirror, not a non-syncing subscription.
     * New events default to the first eligible calendar.
     *
     * This is the list of *targets*. An event already living in an excluded
     * calendar keeps it — [state] adds it back to the picker.
     */
    private val writableCalendars: Flow<List<CalendarSource>> = allCalendars.map { calendars ->
        calendars.filter { it.isEventTarget }
    }

    /** The target calendar id, resolved exactly as the form shows it. */
    private val resolvedCalendarId: Flow<Long?> = combine(
        _form.map { it?.calendarId },
        writableCalendars,
        prefs.hiddenCalendarIds,
    ) { picked, writable, hidden ->
        picked
            ?: writable.firstOrNull { it.id !in hidden }?.id
    }.distinctUntilChanged()

    /** The resolved calendar's published event palette, refetched when it changes. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val colorPalette: Flow<List<EventColorOption>> = resolvedCalendarId
        .flatMapLatest { id ->
            flow { emit(id?.let { repository.eventColorPalette(it) }.orEmpty()) }
        }
        .flowOn(io)

    val state: StateFlow<EventEditUiState?> = combine(
        combine(_form, _saveState, _showProblems, _revealed, _editTarget, ::LocalInputs),
        combine(
            writableCalendars,
            prefs.hiddenCalendarIds,
            settingsPrefs.defaultFormFields,
            settingsPrefs.allowColorOnUnsupportedCalendars,
            settingsPrefs.autofocusEventTitle,
            ::ExternalInputs,
        ).flowOn(io),
        colorPalette,
        allCalendars,
        combine(settingsPrefs.recentTimeZones.flowOn(io), _activity) { zones, activity -> zones to activity },
    ) { local, external, palette, allCalendars, activityInputs ->
        val (recentTimeZones, activity) = activityInputs
        val form = local.form ?: return@combine null
        val resolvedId = form.calendarId
            ?: external.writable.firstOrNull { it.id !in external.hidden }?.id
        val resolved = form.copy(calendarId = resolvedId)
        val resolvedCalendar = allCalendars.firstOrNull { it.id == resolvedId }
        // Editing an event in a managed calendar locks its synced fields. Keyed
        // off the calendar's durable marker, not a stored id, so it holds after a
        // backup restore too.
        val isManaged = local.editTarget != null && resolvedCalendar?.isManaged == true
        // The event's own calendar is added back whenever it isn't a target
        // (managed, or switched off), so the row keeps naming it and saving can
        // leave the event where it is. A read-only one is still no target.
        val ownCalendar = resolvedCalendar?.takeIf { own ->
            own.canModifyContents && external.writable.none { it.id == own.id }
        }
        val pickerCalendars =
            if (ownCalendar != null) external.writable + ownCalendar else external.writable
        // An all-day event is date-anchored, so a zone is meaningless on it —
        // the field is withheld from both lists rather than shown as a no-op.
        val offerableFields = EventFormField.entries.toSet() -
            if (resolved.isAllDay) setOf(EventFormField.Timezone) else emptySet()
        val visibleFields = (external.defaultFields + local.revealed +
            if (resolved.weeklySchedules.isNotEmpty() && (local.editTarget == null || (activity as? LoadedWeeklyActivity.Ready)?.selected?.marker?.recurrence != null)) setOf(EventFormField.Recurrence) else emptySet()) intersect offerableFields
        EventEditUiState(
            form = resolved,
            calendars = pickerCalendars,
            problems = if (local.showProblems) {
                resolved.problems(zoneSource.current())
            } else {
                emptySet()
            },
            saveState = local.saveState,
            visibleFields = visibleFields,
            hiddenFields = (offerableFields - visibleFields).sorted(),
            recentTimeZones = recentTimeZones,
            isEditing = local.editTarget != null,
            isManaged = isManaged,
            autofocusTitle = external.autofocusTitle,
            // A modified-occurrence exception can't carry its own rule, so
            // the scope dialog drops "only this event" after a rule change.
            recurrenceChanged = local.editTarget != null && resolved.rrule !=
                ((activity as? LoadedWeeklyActivity.Ready)?.selected?.marker?.let { if (it.oneOff) null else it.recurrence }
                    ?: if ((activity as? LoadedWeeklyActivity.Ready)?.selected?.marker?.oneOff == true) null else local.editTarget.original.rrule),
            offerCancelled = local.editTarget?.original?.status == EventStatus.Cancelled,
            colorPalette = palette,
            allowColorOnUnsupportedCalendars = external.allowColorOnUnsupported,
            isWeeklyActivity = activity !is LoadedWeeklyActivity.NotGrouped,
            isRecurrenceAwareActivity = (activity as? LoadedWeeklyActivity.Ready)?.selected?.marker?.recurrence != null,
            isOneOffActivity = (activity as? LoadedWeeklyActivity.Ready)?.selected?.marker?.oneOff == true,
            convertingToActivity = local.editTarget != null && activity is LoadedWeeklyActivity.NotGrouped && resolved.weeklySchedules.isNotEmpty(),
            weeklyActivityConflict = activity is LoadedWeeklyActivity.Conflict,
            weeklyScheduleChanged = activity is LoadedWeeklyActivity.Ready &&
                resolved.weeklySchedules != activity.selected.schedules,
            weeklySharedFieldsChanged = if (activity is LoadedWeeklyActivity.Ready && local.editTarget != null) {
                val original = local.editTarget.original
                resolved.copy(
                    start = original.start, end = original.end, rrule = original.rrule,
                    weeklySchedules = emptyList(),
                ) != original
            } else false,
            weeklyOtherSchedulesChanged = if (activity is LoadedWeeklyActivity.Ready) {
                val selected = activity.selectedMarker.memberId
                resolved.weeklySchedules.count { it.memberId == selected } != 1 ||
                    resolved.weeklySchedules.filterNot { it.memberId == selected } !=
                    activity.selected.schedules.filterNot { it.memberId == selected }
            } else false,
        )
    }
        .stateWhileSubscribed(
            scope = viewModelScope,
            initialValue = null,
        )

    /**
     * Whether leaving now would lose something the user did (#178): the form
     * differs from how it opened, counting the defaults it applied itself.
     */
    val hasUnsavedChanges: StateFlow<Boolean> = combine(_form, _baseline) { form, baseline ->
        form != null && form != baseline
    }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    /**
     * First day of the week for ordering the recurrence weekday toggles — the
     * app's "week starts on" preference, matching the calendar views (Auto
     * falls back to the locale convention).
     */
    val firstDayOfWeek: StateFlow<DayOfWeek> = settingsPrefs.firstDayOfWeek(viewModelScope)

    /**
     * Initialise a fresh form for a new event on [date]. [startMinutes] (minutes
     * from midnight) anchors the start when the form is opened by tapping a slot
     * in the day/week grid; without it the default is the next full hour (today)
     * or 09:00 (any other day). The event opens an hour long and is stretched to
     * the configured default by [applyDefaultDuration], like the reminders.
     * No-op when a form is already open, so user input survives configuration
     * changes; [reset] clears it when the screen closes.
     */
    fun openNew(date: LocalDate, startMinutes: Int? = null) {
        if (_form.value != null) return
        val zone = zoneSource.current()
        val now = Clock.System.now()
        val startAt = when {
            startMinutes != null ->
                LocalDateTime(date, LocalTime(startMinutes / 60, startMinutes % 60)).toInstant(zone)
            date == now.toLocalDateTime(zone).date -> nextFullHour(now)
            else -> LocalDateTime(date, LocalTime(9, 0)).toInstant(zone)
        }
        val endAt = startAt + SettingsPrefs.DEFAULT_EVENT_DURATION.minutes
        open(EventForm(calendarId = null, start = startAt.toFormTime(zone), end = endAt.toFormTime(zone)))
        applyDefaultReminder()
        applyDefaultDuration()
    }

    /**
     * Initialise a fresh form for a block drafted on the timeline (#153), from
     * [start] to [end]. These are the instants the block shows, so a time in the
     * fall-back hour's repeat, or one moved out of the spring-forward gap, opens
     * as drawn (#387). The user chose the length, so the default length doesn't
     * apply. No-op when a form is already open, as [openNew].
     */
    fun openDraft(start: Instant, end: Instant) {
        if (_form.value != null) return
        val zone = zoneSource.current()
        open(EventForm(calendarId = null, start = start.toFormTime(zone), end = end.toFormTime(zone)))
        _durationTouched.value = true
        applyDefaultReminder()
        applyDefaultDuration()
    }

    /**
     * Seed a fresh event from a prefilled [form] — a parsed single-event `.ics`
     * file ([ImportSource.File]) or an external `ACTION_INSERT` intent (another
     * app/widget creating an event, e.g. Google Maps' "add to calendar";
     * [ImportSource.Insert]; #30, #49). [EventForm.calendarId] is null so the
     * calendar still resolves to the first active writable one.
     *
     * Reminders are handled per [source], because the two paths mean different
     * things by "no reminders":
     * - [ImportSource.Insert] carries no reminder semantics, so the settings
     *   default is applied automatically like an in-app new event (a form that
     *   somehow did carry reminders keeps them, frozen).
     * - [ImportSource.File] owns its reminders, so they're frozen as-is; if a
     *   settings default is configured and differs, [importReminderPrompt] offers
     *   to swap it in rather than silently deciding for the user.
     *
     * The length is frozen the same way: a source that named the event's end
     * ([ImportSource.ownsDuration]) keeps it, so the default-duration setting
     * never silently rewrites a span someone else chose; only an
     * [ImportSource.InsertOpenEnded] intent — a start with no end — gets the
     * default applied.
     *
     * No-op when a form is already open, so the prefill survives configuration
     * changes.
     */
    fun openImported(form: EventForm, source: ImportSource) {
        if (_form.value != null || _editTarget.value != null) return
        _revealed.value = form.populatedFields()
        open(form)
        if (source.ownsDuration) _durationTouched.value = true else applyDefaultDuration()
        when (source) {
            ImportSource.Insert, ImportSource.InsertOpenEnded ->
                if (form.reminders.isNotEmpty()) _remindersTouched.value = true
                else applyDefaultReminder()

            ImportSource.File -> {
                // Respect the file's own reminders; never silently overwrite them.
                _remindersTouched.value = true
                maybePromptImportedReminderDefault(form)
            }
        }
    }

    /**
     * Prefill a new event's reminders from the settings default — the all-day
     * default for all-day events, otherwise the resolved calendar's per-calendar
     * override or the global timed default. No-op while editing an existing event
     * or once the user has hand-edited the reminders, so the auto-default never
     * clobbers a manual choice. [calendarId] short-circuits the resolution after a
     * calendar switch; null resolves it as the form does.
     */
    private fun applyDefaultReminder(calendarId: Long? = null) {
        if (_editTarget.value != null || _remindersTouched.value) return
        val opened = session
        viewModelScope.launch {
            val defaults = reminderDefaults()
            val targetId = calendarId ?: resolvedCalendarId.first()
            // Re-check after suspending: bail if the form closed or the user edited.
            if (opened != session) return@launch
            val form = _form.value ?: return@launch
            if (_editTarget.value != null || _remindersTouched.value) return@launch
            val reminders = defaults.resolveFor(targetId, form.isAllDay)
            // The duration default resolves in parallel, so both must compose
            // onto the current form, not a pre-suspend copy.
            applyDefault { it.copy(reminders = reminders) }
            // Surface the section so an auto-applied default is visible and
            // removable, even when Reminders isn't a default-shown field.
            if (reminders.isNotEmpty()) {
                _revealed.value = _revealed.value + EventFormField.Reminders
            }
        }
    }

    /** Snapshot the four settings-default reminder flows into one value. */
    private suspend fun reminderDefaults(): ReminderDefaults = combine(
        settingsPrefs.defaultReminderMinutes,
        settingsPrefs.defaultAllDayReminderMinutes,
        settingsPrefs.perCalendarReminderOverride,
        settingsPrefs.perCalendarAllDayReminderOverride,
    ) { timed, allDay, timedOv, allDayOv ->
        ReminderDefaults(timed, allDay, timedOv, allDayOv)
    }.first()

    /**
     * Stretch a new timed event to the configured default length (#54) — the
     * resolved calendar's per-calendar duration, otherwise the global default —
     * keeping its start put. No-op while editing an existing event, on an all-day
     * event (which is date-anchored), or once the user has set an end time by
     * hand. [calendarId] short-circuits the resolution after a calendar switch;
     * null resolves it as the form does.
     */
    private fun applyDefaultDuration(calendarId: Long? = null) {
        if (_editTarget.value != null || _durationTouched.value) return
        val opened = session
        viewModelScope.launch {
            val global = settingsPrefs.defaultEventDurationMinutes.first()
            val overrides = settingsPrefs.perCalendarEventDuration.first()
            // Only resolve the calendar when an override could actually apply —
            // that read waits on the provider query, and the stretch would then
            // land after the user can already see (and accept) the end time.
            val targetId = when {
                overrides.isEmpty() -> null
                else -> calendarId ?: resolvedCalendarId.first()
            }
            // Re-check after suspending: bail if the form closed or the user edited.
            if (opened != session) return@launch
            if (_editTarget.value != null || _durationTouched.value) return@launch
            if (_form.value?.isAllDay != false) return@launch
            val duration = resolveDefaultEventDuration(global, overrides, targetId)
            applyDefault { form ->
                val zone = form.resolvedZone(zoneSource.current())
                val start = form.startInstant(zone)
                form.withTimes(start, start + duration.minutes, zone)
            }
        }
    }

    /**
     * A `.ics` import respects the file's reminders, but an event opened from a
     * file often has none while the user still expects their configured default.
     * Rather than silently deciding, raise a one-time offer to swap in the
     * settings default — but only when there's a real choice: a default is
     * configured and it isn't already exactly what the file carried.
     */
    private fun maybePromptImportedReminderDefault(form: EventForm) {
        val opened = session
        viewModelScope.launch {
            val targetId = resolvedCalendarId.first()
            val default = reminderDefaults().resolveFor(targetId, form.isAllDay)
            // Bail if the form closed or became an edit while we resolved.
            if (opened != session) return@launch
            val current = _form.value ?: return@launch
            if (_editTarget.value != null) return@launch
            if (default.isEmpty() || default == current.reminders) return@launch
            _importReminderPrompt.value = ImportReminderPrompt(
                currentReminderCount = current.reminders.size,
                defaultReminders = default,
            )
        }
    }

    /** Accept the import prompt: replace the file's reminders with the default. */
    fun applyImportedReminderDefault() {
        val prompt = _importReminderPrompt.value ?: return
        _importReminderPrompt.value = null
        // Already frozen as touched by openImported; this just swaps the values.
        edit { it.copy(reminders = prompt.defaultReminders) }
        _revealed.value = _revealed.value + EventFormField.Reminders
    }

    /** Decline the import prompt: keep the file's own reminders untouched. */
    fun dismissImportedReminderPrompt() {
        _importReminderPrompt.value = null
    }

    /**
     * Load an existing event into the form. [beginMillis]/[endMillis] are the
     * tapped occurrence's own times, like on the detail screen. An external
     * "edit this event" (`ACTION_EDIT`) that names no occurrence passes
     * [NO_OCCURRENCE_TIME]; the row's own DTSTART/DTEND is used then, so the
     * form loads the event's real times instead of the epoch (mirrors the
     * detail screen's #48 fallback). No-op while a form is open, so user edits
     * survive configuration changes.
     */
    fun openForEdit(eventId: Long, beginMillis: Long, endMillis: Long) {
        if (_form.value != null || _editTarget.value != null) return
        val opened = session
        viewModelScope.launch {
            val detail = try {
                repository.eventDetail(eventId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (opened == session) _loadFailed.value = true
                return@launch
            }
            if (opened != session) return@launch
            val zone = zoneSource.current()
            val activity = try {
                repository.loadWeeklyActivity(detail, zone)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (opened == session) _loadFailed.value = true
                return@launch
            }
            if (opened != session) return@launch
            val begin = beginMillis.takeUnless { it == NO_OCCURRENCE_TIME }
                ?: detail.instance.start.toEpochMilliseconds()
            val end = endMillis.takeUnless { it == NO_OCCURRENCE_TIME }
                ?: detail.instance.end.toEpochMilliseconds()
            val snapshot = detail.toEditSnapshot(begin, end, zone)
            _editTarget.value = EditTarget(eventId, snapshot, begin, end, zone, detail.atOccurrence(begin, end))
            _activity.value = activity
            val form = if (activity is LoadedWeeklyActivity.Ready) {
                if (activity.selected.marker.recurrence != null) {
                    restoreRecurringActivityForm(snapshot.form, activity.selected.marker) ?: snapshot.form
                } else snapshot.form.copy(weeklySchedules = activity.selected.schedules)
            } else {
                snapshot.form
            }
            // Sections holding data must show even when not in the defaults.
            _revealed.value = form.populatedFields()
            open(form)
        }
    }

    /** The form as the user has it now, or null when none is open. */
    fun currentForm(): EventForm? = _form.value

    /** Forget the open form; the next [openNew]/[openForEdit] starts clean. */
    fun reset() {
        session++
        _form.value = null
        _baseline.value = null
        _saveState.value = SaveUiState.Idle
        _showProblems.value = false
        _revealed.value = emptySet()
        _editTarget.value = null
        _activity.value = LoadedWeeklyActivity.NotGrouped
        _loadFailed.value = false
        _remindersTouched.value = false
        _durationTouched.value = false
        _importReminderPrompt.value = null
    }

    /** Unfold one optional field, picked in the "more fields" dialog. */
    fun revealField(field: EventFormField) {
        _revealed.value = _revealed.value + field
    }

    // The title field wraps (multi-line) so long titles stay visible (#33), but
    // a title is one logical line: drop any newline the IME's Enter key or a
    // paste would introduce, so it never reaches the provider's TITLE column.
    fun setTitle(value: String) = edit {
        val cleaned = value.replace("\n", "").replace("\r", "")
        it.copy(title = capLength(cleaned, it.title))
    }
    // The location wraps too (#273) but is likewise one logical line. A pasted
    // multi-line address joins the way the contact picker's does (#146), so it
    // never runs together into "12 Main St10115 Berlin".
    fun setLocation(value: String) = edit {
        val cleaned = value.replace(LINE_BREAK, ", ")
        it.copy(location = capLength(cleaned, it.location))
    }
    fun setDescription(value: String) = edit {
        val parsed = parseActivityGroupDescription(it.description)
        it.copy(description = when {
            parsed.marker != null -> activityGroupDescription(value, parsed.marker, parsed.originalOccurrenceMillis)
            parsed.groupId != null -> activityGroupDescription(value, parsed.groupId)
            else -> value
        })
    }
    fun setAllDay(value: Boolean) {
        if (value && _form.value?.weeklySchedules?.isNotEmpty() == true) return
        // Going all-day drops any pinned zone: the times become bare dates that
        // the provider stores UTC-anchored, so a zone could only misrepresent
        // them. Coming back out of all-day leaves the event on the device zone,
        // which is the same thing a fresh event gets.
        // A kept pass of a repeated hour stays, so switching back out of all-day
        // lands where the event was — unless dropping the pin changed the zone.
        edit {
            if (value) it.withTimezone(null, zoneSource.current()).copy(isAllDay = true) else it.copy(isAllDay = false)
        }
        // The default reminder differs for all-day vs timed; re-apply the
        // type-appropriate default unless the user has hand-edited it (guarded).
        applyDefaultReminder()
        // Coming back out of all-day re-applies the default length (guarded);
        // going all-day is a no-op, since dates carry no duration.
        applyDefaultDuration()
    }

    /**
     * Pin the event to [zoneId], or pass null to follow the device. The zone
     * rides along as a recent so the picker can offer it without a search next
     * time — only real picks are remembered, not the device fallback.
     */
    fun setTimezone(zoneId: String?) {
        edit { it.withTimezone(zoneId, zoneSource.current()) }
        if (zoneId != null) {
            viewModelScope.launch { withContext(io) { settingsPrefs.addRecentTimeZone(zoneId) } }
        }
    }

    /**
     * Switching calendars drops any chosen colour: a palette key is
     * account-scoped, and a raw colour may be invalid on the new calendar.
     * The event falls back to the new calendar's colour until re-picked.
     */
    fun setCalendar(id: Long) {
        edit { it.copy(calendarId = id, colorKey = null, color = null) }
        // A fresh event re-inherits the new calendar's default reminder and
        // length unless the user has already hand-edited them (guarded inside).
        applyDefaultReminder(id)
        applyDefaultDuration(id)
    }
    fun setAvailability(value: Availability) = edit { it.copy(availability = value) }
    fun setStatus(value: EventStatus) = edit { it.copy(status = value) }
    fun setAccessLevel(value: AccessLevel) = edit { it.copy(accessLevel = value) }

    /** Pick a palette colour (round-trips via its key); [argb] is its swatch. */
    fun setColorKey(key: String, argb: Int) = edit { it.withActivityExactColor(null).copy(colorKey = key, color = argb) }

    /** Pick a raw colour (local / opted-in calendars), clearing any palette key. */
    fun setColorRaw(argb: Int) = edit { it.withActivityExactColor(argb).copy(colorKey = null, color = argb) }

    /** Clear the colour so the event inherits its calendar's. */
    fun clearColor() = edit { it.withActivityExactColor(null).copy(colorKey = null, color = null) }

    private fun EventForm.withActivityExactColor(argb: Int?): EventForm {
        val parsed = parseActivityGroupDescription(description)
        val marker = parsed.marker ?: return this
        val hex = argb?.let { (it and 0xffffff).toString(16).padStart(6, '0').uppercase() }
        return copy(description = activityGroupDescription(parsed.text, marker.copy(colorHex = hex), parsed.originalOccurrenceMillis))
    }

    /** Bare RRULE value from the recurrence picker; null = does not repeat. */
    fun setRecurrence(rrule: String?) = edit { it.copy(rrule = rrule) }

    fun setWeeklySchedules(schedules: List<WeeklyActivitySchedule>) = edit {
        val recurrenceAware = _activity.value is LoadedWeeklyActivity.NotGrouped || (_activity.value as? LoadedWeeklyActivity.Ready)?.selected?.marker?.recurrence != null
        it.copy(weeklySchedules = schedules, rrule = if (schedules.isEmpty() || recurrenceAware) it.rrule else null)
    }

    fun addReminder(minutes: Int) {
        _remindersTouched.value = true
        edit { it.copy(reminders = (it.reminders + minutes).distinct().sorted()) }
    }

    fun removeReminder(minutes: Int) {
        _remindersTouched.value = true
        edit { it.copy(reminders = it.reminders - minutes) }
    }

    /**
     * Add a guest, keyed on a trimmed lower-cased email so re-adding the same
     * address just refreshes it (no duplicate row). A blank email is ignored —
     * the email is what we write and dedup on.
     */
    fun addAttendee(email: String, name: String = "", optional: Boolean = false) {
        val trimmed = email.trim()
        if (trimmed.isEmpty()) return
        edit { form ->
            val attendee = EventAttendee(email = trimmed, name = name.trim(), optional = optional)
            val rest = form.attendees.filterNot { it.email.equals(trimmed, ignoreCase = true) }
            form.copy(attendees = rest + attendee)
        }
    }

    fun removeAttendee(attendee: EventAttendee) =
        edit { it.copy(attendees = it.attendees.filterNot { a -> a.email.equals(attendee.email, ignoreCase = true) }) }

    /** Flip a guest between required and optional (the per-row role toggle). */
    fun setAttendeeOptional(attendee: EventAttendee, optional: Boolean) = edit { form ->
        form.copy(
            attendees = form.attendees.map { a ->
                if (a.email.equals(attendee.email, ignoreCase = true)) a.copy(optional = optional) else a
            },
        )
    }

    /** Moving the start drags the end along, preserving the duration. */
    fun setStartDate(date: LocalDate) = moveStart { LocalDateTime(date, it.time) }
    fun setStartTime(time: LocalTime) = moveStart { LocalDateTime(it.date, time) }

    // Setting an end by hand is the user picking a length: it freezes the
    // default duration, so a later calendar switch keeps their span (#54).
    fun setEndDate(date: LocalDate) {
        _durationTouched.value = true
        moveEnd { LocalDateTime(date, it.time) }
    }

    fun setEndTime(time: LocalTime) {
        _durationTouched.value = true
        moveEnd { LocalDateTime(it.date, time) }
    }

    /**
     * Validate and write. Saving a dirty recurring event pauses in
     * [SaveUiState.AwaitingScope] until the screen answers via
     * [saveWithScope]; everything else writes directly. Terminal results
     * land in [saveState].
     */
    fun save() {
        val current = state.value ?: return
        if (current.saveState == SaveUiState.Saving) return
        val form = current.form
        if (form.problems(zoneSource.current()).isNotEmpty()) {
            _showProblems.value = true
            return
        }
        val target = _editTarget.value
        if (_activity.value is LoadedWeeklyActivity.Conflict) {
            _saveState.value = SaveUiState.ActivityProblem(ActivityEditIssue.Changed)
            return
        }
        if (target != null && form == _baseline.value) {
            // A pristine form saves as a no-op instead of a write.
            _saveState.value = SaveUiState.Saved
            return
        }
        // Changing the calendar moves the event (copy+delete — CALENDAR_ID can't
        // be updated in place) and is inherently whole-series: an occurrence
        // can't live in a different calendar than its series, so a move skips the
        // scope dialog even for a recurring event.
        val movingCalendar = target != null && form.calendarId != target.original.calendarId
        // Managed events are a yearly series whose editable fields (reminders,
        // notes, location) live on the series row — never offer the scope dialog,
        // which would split the series into an exception the sync then reverts.
        // A cancelled one only saves as the whole series (#388).
        val convertingToActivity = target != null && _activity.value is LoadedWeeklyActivity.NotGrouped && form.weeklySchedules.isNotEmpty()
        if (convertingToActivity && target?.original?.rrule != null) {
            _saveState.value = SaveUiState.AwaitingScope
            return
        }
        if (target != null && !convertingToActivity && (target.original.rrule != null || _activity.value is LoadedWeeklyActivity.Ready) &&
            !current.isManaged && !movingCalendar &&
            form.canSaveApartFromSeries()
        ) {
            _saveState.value = SaveUiState.AwaitingScope
            return
        }
        performSave(form, RecurringWriteScope.AllEvents)
    }

    /** Finish a save parked in [SaveUiState.AwaitingScope]. */
    fun saveWithScope(scope: RecurringWriteScope, selectedScheduleOnly: Boolean = false) {
        val current = state.value ?: return
        if (current.saveState != SaveUiState.AwaitingScope) return
        if (current.isWeeklyActivity && scope == RecurringWriteScope.ThisEvent && (current.weeklyScheduleChanged || current.recurrenceChanged)) return
        if (current.isWeeklyActivity && selectedScheduleOnly &&
            (current.weeklySharedFieldsChanged || current.weeklyOtherSchedulesChanged)
        ) return
        performSave(current.form, scope, selectedScheduleOnly = selectedScheduleOnly)
    }

    /** Finish a save parked in [SaveUiState.AwaitingConflict], overwriting. */
    fun saveOverwriting() {
        val current = state.value ?: return
        val parked = current.saveState as? SaveUiState.AwaitingConflict ?: return
        performSave(current.form, parked.scope, ignoreConflict = true)
    }

    private fun performSave(
        form: EventForm,
        scope: RecurringWriteScope,
        ignoreConflict: Boolean = false,
        selectedScheduleOnly: Boolean = false,
    ) {
        val target = _editTarget.value
        val opened = session
        // A form closed mid-save drops the result rather than handing it to the next one.
        fun settle(result: SaveUiState) {
            if (opened == session) _saveState.value = result
        }
        viewModelScope.launch {
            settle(SaveUiState.Saving)
            // No locking (plan 03, decision 5): right before writing, re-read
            // the event and compare against what the form loaded. An external
            // change parks the save in a conflict dialog instead of silently
            // clobbering the edited fields.
            if (target != null && !ignoreConflict) {
                val fresh = try {
                    repository.eventDetail(target.eventId)
                        .toEditSnapshot(target.beginMillis, target.endMillis, target.zone)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: NoSuchEventException) {
                    settle(SaveUiState.Gone)
                    return@launch
                } catch (e: Exception) {
                    // Can't verify — proceed; a real problem fails the write itself.
                    null
                }
                if (_activity.value is LoadedWeeklyActivity.Ready && fresh == null) {
                    settle(SaveUiState.ActivityProblem(ActivityEditIssue.Changed))
                    return@launch
                }
                if (fresh != null && fresh != target.snapshot) {
                    settle(if (_activity.value is LoadedWeeklyActivity.Ready) {
                        SaveUiState.ActivityProblem(ActivityEditIssue.Changed)
                    } else {
                        SaveUiState.AwaitingConflict(scope)
                    })
                    return@launch
                }
            }
            val result = try {
                if (target == null) {
                    if (form.weeklySchedules.isEmpty()) {
                        repository.createEvent(form)
                    } else if (form.rrule == null) {
                        val times = weeklyActivityTimesOn(form, form.weeklySchedules, form.start.date)
                        if (times.size == 1) {
                            val (start, end) = times.single()
                            repository.createEvent(form.copy(start = FormTime(start), end = FormTime(end), weeklySchedules = emptyList()))
                        } else {
                            val groupId = java.util.UUID.randomUUID()
                            val forms = recurringActivityForms(form.copy(rrule = ONE_OFF_ACTIVITY_RULE), form.weeklySchedules,
                                groupId, zone = form.resolvedZone(zoneSource.current()), oneOff = true)
                            val written = repository.writeActivity(requireNotNull(form.calendarId), groupId, zoneSource.current().id,
                                forms.map(WeeklyActivityStep::Create))
                            if (!handleActivityWrite(written)) {
                                settle(_saveState.value)
                                return@launch
                            }
                        }
                    } else {
                        val groupId = java.util.UUID.randomUUID()
                        val forms = recurringActivityForms(
                            form, form.weeklySchedules, groupId, zone = form.resolvedZone(zoneSource.current()),
                        )
                        val written = repository.writeActivity(
                            requireNotNull(form.calendarId), groupId, zoneSource.current().id,
                            forms.map(WeeklyActivityStep::Create),
                        )
                        if (!handleActivityWrite(written)) {
                            settle(_saveState.value)
                            return@launch
                        }
                    }
                    prefs.setLastUsedCalendarId(requireNotNull(form.calendarId))
                } else if (_activity.value is LoadedWeeklyActivity.NotGrouped && form.weeklySchedules.isNotEmpty()) {
                    val detail = repository.eventDetail(target.eventId)
                    if (detail.isException || (target.original.rrule != null && form.rrule != null && form.start.date != target.original.start.date)) {
                        throw ActivityGroupEditException(WeeklyActivityPlanProblem.UnsupportedDates)
                    }
                    val safety = repository.activitySeriesSafety(target.eventId)
                    if (safety.hasExceptions || safety.hasAdditionalDates) {
                        throw ActivityGroupEditException(WeeklyActivityPlanProblem.ExceptionsNeedReview)
                    }
                    val master = detail.toEditForm(detail.instance.start.toEpochMilliseconds(), detail.instance.end.toEpochMilliseconds(), target.zone)
                    val anchor = if (target.original.rrule != null && form.rrule != null) master.start.date else form.start.date
                    val endsNextDay = form.end.date > form.start.date
                    val endDate = if (endsNextDay) anchor.plus(DatePeriod(days = 1)) else anchor
                    val base = form.copy(start = FormTime(LocalDateTime(anchor, form.start.time)),
                        end = FormTime(LocalDateTime(endDate, form.end.time)), rrule = form.rrule ?: ONE_OFF_ACTIVITY_RULE)
                    val groupId = java.util.UUID.randomUUID()
                    val forms = recurringActivityForms(base, form.weeklySchedules, groupId,
                        zone = base.resolvedZone(zoneSource.current()), oneOff = form.rrule == null)
                    val written = repository.writeActivity(requireNotNull(form.calendarId), groupId, zoneSource.current().id,
                        forms.map(WeeklyActivityStep::Create) + WeeklyActivityStep.Delete(target.eventId, master))
                    if (!handleActivityWrite(written)) {
                        settle(_saveState.value)
                        return@launch
                    }
                } else if (_activity.value is LoadedWeeklyActivity.Ready && scope != RecurringWriteScope.ThisEvent) {
                    val activity = _activity.value as LoadedWeeklyActivity.Ready
                    val freshDetail = repository.eventDetail(target.eventId)
                    val written = requireNotNull(repository.updateWeeklyActivity(
                        freshDetail, target.beginMillis, target.original, form, scope,
                        selectedScheduleOnly, target.zone, expected = activity,
                    ))
                    if (!handleActivityWrite(written)) {
                        settle(_saveState.value)
                        return@launch
                    }
                } else if (form.calendarId != target.original.calendarId) {
                    // Move to the picked calendar (copy+delete), carrying any
                    // field edits made in the same save.
                    repository.moveEvent(
                        eventId = target.eventId,
                        targetCalendarId = requireNotNull(form.calendarId),
                        original = target.original,
                        updated = form,
                    )
                    prefs.setLastUsedCalendarId(requireNotNull(form.calendarId))
                } else {
                    when (scope) {
                        RecurringWriteScope.ThisEvent ->
                            repository.updateOccurrence(
                                target.eventId,
                                target.beginMillis,
                                target.original,
                                form.copy(
                                    start = if ((_activity.value as? LoadedWeeklyActivity.Ready)?.selected?.marker?.recurrence != null && form.start == _baseline.value?.start) target.original.start else form.start,
                                    end = if ((_activity.value as? LoadedWeeklyActivity.Ready)?.selected?.marker?.recurrence != null && form.end == _baseline.value?.end) target.original.end else form.end,
                                    rrule = if ((_activity.value as? LoadedWeeklyActivity.Ready)?.selected?.marker?.recurrence != null) target.original.rrule else form.rrule,
                                    weeklySchedules = emptyList(),
                                ),
                            )
                        RecurringWriteScope.ThisAndFollowing ->
                            repository.updateEventFromOccurrence(
                                eventId = target.eventId,
                                beginMillis = target.beginMillis,
                                original = target.original,
                                updated = form,
                            )
                        RecurringWriteScope.AllEvents ->
                            repository.updateEvent(target.eventId, target.original, form)
                    }
                }
                SaveUiState.Saved
            } catch (e: CancellationException) {
                throw e
            } catch (e: ActivityGroupEditException) {
                SaveUiState.ActivityProblem(when (e.problem) {
                    WeeklyActivityPlanProblem.ExceptionsNeedReview -> ActivityEditIssue.Exceptions
                    null -> ActivityEditIssue.Changed
                    else -> ActivityEditIssue.Unsupported
                })
            } catch (e: SecurityException) {
                SaveUiState.NeedsPermission
            } catch (e: NoSuchEventException) {
                // The event or occurrence is already gone: the same answer the
                // pre-check gives, and better than a bare "couldn't save".
                SaveUiState.Gone
            } catch (e: Exception) {
                // The user only gets a generic snackbar, so without this a failed
                // write leaves nothing to report (Codeberg #234). Scope and event
                // id only — never the form's content.
                Log.w(TAG, "Save failed (scope=$scope, eventId=${target?.eventId})", e)
                SaveUiState.Failed
            }
            settle(result)
        }
    }

    /** Whether the event being edited recurs; null while not editing. */
    fun editedEventRecurs(): Boolean? = _editTarget.value?.let {
        _activity.value !is LoadedWeeklyActivity.NotGrouped || !it.detail.rrule.isNullOrBlank()
    }

    /** The form as it stands, as a fresh one-off event — Duplicate in the edit form (#178). */
    fun duplicateForm(): EventForm? = state.value?.form?.let {
        it.copy(rrule = null, weeklySchedules = emptyList(), description = parseActivityGroupDescription(it.description).text)
    }

    /** A staged `.ics` of the event as saved, or null when it can't be built. */
    suspend fun shareUri(): Uri? {
        val detail = _editTarget.value?.detail ?: return null
        return withContext(io) { icsExporter.stageEventShare(detail) }
    }

    /** Delete the event being edited, as far as [scope] reaches; result lands in [saveState]. */
    fun delete(scope: RecurringWriteScope, selectedScheduleOnly: Boolean = false) {
        val target = _editTarget.value ?: run { _saveState.value = SaveUiState.DeleteFailed; return }
        if (_saveState.value == SaveUiState.Saving) return
        val opened = session
        _saveState.value = SaveUiState.Saving
        viewModelScope.launch {
            val outcome = repository.tryDeleteEvent(target.eventId, target.beginMillis, scope, selectedScheduleOnly)
            if (opened != session) return@launch
            _saveState.value = when (outcome) {
                // Already gone is what a delete wants anyway.
                DeleteOutcome.Deleted, DeleteOutcome.Gone -> SaveUiState.Deleted
                DeleteOutcome.NeedsPermission -> SaveUiState.DeleteDenied
                DeleteOutcome.Failed -> SaveUiState.DeleteFailed
                DeleteOutcome.ActivityUnsafe -> SaveUiState.ActivityProblem(ActivityEditIssue.Exceptions)
                DeleteOutcome.ActivityNeedsReview -> SaveUiState.ActivityProblem(ActivityEditIssue.DeleteNeedsReview)
            }
        }
    }

    /** Reset [saveState] after the screen handled a terminal result. */
    fun consumeSaveResult() {
        _saveState.value = SaveUiState.Idle
    }

    private suspend fun handleActivityWrite(result: ActivityWriteResult): Boolean = when (result) {
        ActivityWriteResult.Complete -> true
        ActivityWriteResult.ChangedExternally -> {
            _saveState.value = SaveUiState.ActivityProblem(ActivityEditIssue.Changed)
            false
        }
        ActivityWriteResult.PreviousWritePending -> {
            _saveState.value = SaveUiState.Idle
            false
        }
        ActivityWriteResult.CorruptJournal -> {
            _saveState.value = SaveUiState.ActivityProblem(ActivityEditIssue.RecoveryUnavailable)
            false
        }
        is ActivityWriteResult.NeedsReview -> {
            _saveState.value = SaveUiState.Idle
            false
        }
    }

    /** Remove the marker from each available series and detached occurrence. */
    fun unlinkActivity() {
        val conflict = _activity.value as? LoadedWeeklyActivity.Conflict ?: return
        val target = _editTarget.value ?: return
        if (_saveState.value == SaveUiState.Saving) return
        _saveState.value = SaveUiState.Saving
        viewModelScope.launch {
            try {
                val calendarId = requireNotNull(target.original.calendarId)
                val ids = (repository.activityGroupMembers(calendarId, conflict.groupId) +
                    repository.activityDetachedOccurrences(calendarId, conflict.groupId) +
                    repository.activityExceptionRows(calendarId, conflict.groupId) + target.eventId).distinct()
                val steps = ids.map { id ->
                    val detail = repository.eventDetail(id)
                    val form = detail.toEditForm(
                        detail.instance.start.toEpochMilliseconds(), detail.instance.end.toEpochMilliseconds(), target.zone,
                    )
                    WeeklyActivityStep.Update(id, form, form.copy(description = parseActivityGroupDescription(form.description).text))
                }
                if (handleActivityWrite(repository.writeActivity(calendarId, conflict.groupId, target.zone.id, steps))) {
                    _saveState.value = SaveUiState.Saved
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: SecurityException) {
                _saveState.value = SaveUiState.NeedsPermission
            } catch (_: Exception) {
                _saveState.value = SaveUiState.ActivityProblem(ActivityEditIssue.Changed)
            }
        }
    }

    private fun moveStart(transform: (LocalDateTime) -> LocalDateTime) = edit { form ->
        form.withStart(transform(form.start.dateTime), form.resolvedZone(zoneSource.current()), opened(form)?.start)
    }

    private fun moveEnd(transform: (LocalDateTime) -> LocalDateTime) = edit { form ->
        form.withEnd(transform(form.end.dateTime), form.resolvedZone(zoneSource.current()), opened(form)?.end)
    }

    /**
     * The event as it was opened, while its times still mean the same instants:
     * picking one of them again keeps its pass of a repeated hour (#387).
     */
    private fun opened(form: EventForm): EventForm? =
        _editTarget.value?.original?.takeIf { it.timezone == form.timezone && !it.isAllDay }

    private fun open(form: EventForm) {
        _form.value = form
        _baseline.value = form
    }

    /** A default the form applied itself; it moves the baseline too, so it's no unsaved change. */
    private inline fun applyDefault(block: (EventForm) -> EventForm) {
        _form.value = _form.value?.let(block)
        _baseline.value = _baseline.value?.let(block)
    }

    /** A change the user made. */
    private inline fun edit(block: (EventForm) -> EventForm) {
        _form.value = _form.value?.let(block)
    }
}
