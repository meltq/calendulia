package de.jeanlucmakiola.calendula.data.calendar

import de.jeanlucmakiola.calendula.domain.EventForm
import de.jeanlucmakiola.calendula.domain.ActivityGroupMarker
import de.jeanlucmakiola.calendula.domain.WeeklyActivityStep
import de.jeanlucmakiola.calendula.domain.WeeklyActivitySafety
import de.jeanlucmakiola.calendula.domain.parseActivityGroupDescription
import de.jeanlucmakiola.calendula.domain.parseSimpleRecurrence
import de.jeanlucmakiola.calendula.domain.resolvedZone
import de.jeanlucmakiola.calendula.domain.startInstant
import de.jeanlucmakiola.calendula.domain.endInstant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID
import kotlinx.datetime.TimeZone

/** What the UI needs to report an interrupted multi-series write. */
data class ActivityWriteProgress(
    val groupId: UUID,
    val completed: Int,
    val total: Int,
    /** The current provider write may have completed before an interruption. */
    val inFlight: Boolean,
    val steps: List<ActivityWriteStepSummary> = emptyList(),
)

enum class ActivityWriteStepKind { Create, Update, Truncate, Delete, Move }

/** The stored series and date for each planned operation, in write order. */
data class ActivityWriteStepSummary(
    val kind: ActivityWriteStepKind,
    val eventId: Long?,
    val start: String,
)

sealed interface ActivityWriteResult {
    data object Complete : ActivityWriteResult
    data object ChangedExternally : ActivityWriteResult
    data object PreviousWritePending : ActivityWriteResult
    data object CorruptJournal : ActivityWriteResult
    data class NeedsReview(val progress: ActivityWriteProgress) : ActivityWriteResult
}

/** A previous group operation must be reviewed before more group writes. */
class ActivityOperationPendingException : IllegalStateException("An activity write needs review")

sealed interface ActivityRecoveryState {
    data object None : ActivityRecoveryState
    data object Corrupt : ActivityRecoveryState
    data class Pending(val progress: ActivityWriteProgress) : ActivityRecoveryState
}

internal interface ActivityWriteStorage {
    suspend fun read(): String?
    suspend fun write(value: String?)
}

internal interface ActivityWriteBackend {
    suspend fun current(eventId: Long, zoneId: String): EventForm?
    suspend fun matching(marker: ActivityGroupMarker, calendarId: Long, zoneId: String, originalOccurrenceMillis: Long? = null): List<EventForm>
    suspend fun safety(eventId: Long): WeeklyActivitySafety
    suspend fun create(form: EventForm)
    suspend fun update(eventId: Long, original: EventForm, updated: EventForm)
    suspend fun truncate(eventId: Long, beginMillis: Long)
    suspend fun delete(eventId: Long)
    suspend fun move(eventId: Long, original: EventForm, updated: EventForm)
}

/**
 * Serializes grouped provider writes and records intent before every operation.
 * A resumed update is repeated only if its saved pre-state still matches; an
 * uncertain create is never retried blindly, because doing so can duplicate it.
 */
internal class ActivityWriteCoordinator(
    private val storage: ActivityWriteStorage,
    private val backend: ActivityWriteBackend,
) {
    private val mutex = Mutex()
    private val _running = MutableStateFlow(false)
    val running = _running.asStateFlow()

    suspend fun start(
        calendarId: Long,
        groupId: UUID,
        zoneId: String,
        steps: List<WeeklyActivityStep>,
    ): ActivityWriteResult = mutex.withLock {
        _running.value = true
        try {
            if (storage.read() != null) return@withLock ActivityWriteResult.PreviousWritePending
            if (steps.isEmpty()) return@withLock ActivityWriteResult.Complete
            val journal = ActivityWriteJournal(UUID.randomUUID(), calendarId, groupId, zoneId, steps)
            if (!preflight(journal)) return@withLock ActivityWriteResult.ChangedExternally
            storage.write(ActivityWriteJournalCodec.encode(journal))
            run(journal)
        } finally {
            _running.value = false
        }
    }

    suspend fun pending(): ActivityWriteProgress? = mutex.withLock {
        val encoded = storage.read() ?: return@withLock null
        ActivityWriteJournalCodec.decode(encoded).progress()
    }

    suspend fun resume(): ActivityWriteResult = mutex.withLock {
        _running.value = true
        try {
            val encoded = storage.read() ?: return@withLock ActivityWriteResult.Complete
            val journal = try {
                ActivityWriteJournalCodec.decode(encoded)
            } catch (_: Exception) {
                return@withLock ActivityWriteResult.CorruptJournal
            }
            run(journal)
        } finally {
            _running.value = false
        }
    }

    /** The caller must first tell the user which partial write is being forgotten. */
    suspend fun acknowledgeReviewed() = mutex.withLock { storage.write(null) }

    private suspend fun preflight(journal: ActivityWriteJournal): Boolean {
        val virtual = mutableMapOf<Long, EventForm?>()
        val read = mutableSetOf<Long>()
        suspend fun current(id: Long): EventForm? {
            if (read.add(id)) virtual[id] = backend.current(id, journal.zoneId)
            return virtual[id]
        }
        val newMarkers = mutableSetOf<Triple<Long, ActivityGroupMarker, Long?>>()
        for (step in journal.steps) {
            if (!safeToApply(step)) return false
            when (step) {
                is WeeklyActivityStep.Create -> {
                    val marker = parseActivityGroupDescription(step.form.description).marker ?: return false
                    val calendar = step.form.calendarId ?: return false
                    if (marker.groupId != journal.groupId ||
                        !newMarkers.add(Triple(calendar, marker, null)) || backend.matching(marker, calendar, journal.zoneId).isNotEmpty()
                    ) return false
                }
                is WeeklyActivityStep.Update -> {
                    if (!sameForm(current(step.eventId), step.original, journal.zoneId)) return false
                    virtual[step.eventId] = step.updated
                }
                is WeeklyActivityStep.Truncate -> {
                    if (!sameForm(current(step.eventId), step.original, journal.zoneId)) return false
                    virtual[step.eventId] = step.truncated
                }
                is WeeklyActivityStep.Delete -> {
                    if (!sameForm(current(step.eventId), step.original, journal.zoneId)) return false
                    virtual[step.eventId] = null
                }
                is WeeklyActivityStep.Move -> {
                    val parsed = parseActivityGroupDescription(step.updated.description)
                    val marker = parsed.marker ?: return false
                    val calendar = step.updated.calendarId ?: return false
                    if (marker.groupId != journal.groupId || step.original.calendarId == calendar ||
                        !newMarkers.add(Triple(calendar, marker, parsed.originalOccurrenceMillis)) ||
                        backend.matching(marker, calendar, journal.zoneId, parsed.originalOccurrenceMillis).isNotEmpty() ||
                        !sameForm(current(step.eventId), step.original, journal.zoneId)
                    ) return false
                    virtual[step.eventId] = null
                }
            }
        }
        return true
    }

    private suspend fun run(initial: ActivityWriteJournal): ActivityWriteResult {
        var journal = initial
        while (journal.nextStep < journal.steps.size) {
            val step = journal.steps[journal.nextStep]
            try {
                if (journal.inFlight) {
                    when (reconcile(step, journal)) {
                        Reconcile.Applied -> {
                            val advanced = journal.copy(nextStep = journal.nextStep + 1, inFlight = false)
                            storage.write(ActivityWriteJournalCodec.encode(advanced))
                            journal = advanced
                            continue
                        }
                        Reconcile.NotApplied -> Unit
                        Reconcile.Uncertain -> return ActivityWriteResult.NeedsReview(journal.progress())
                    }
                } else if (!matchesBefore(step, journal)) {
                    return ActivityWriteResult.NeedsReview(journal.progress())
                }
                if (!safeToApply(step)) return ActivityWriteResult.NeedsReview(journal.progress())
                val begun = journal.copy(inFlight = true)
                storage.write(ActivityWriteJournalCodec.encode(begun))
                journal = begun
                when (step) {
                    is WeeklyActivityStep.Create -> backend.create(step.form)
                    is WeeklyActivityStep.Update -> backend.update(step.eventId, step.original, step.updated)
                    is WeeklyActivityStep.Truncate -> backend.truncate(step.eventId, step.beginMillis)
                    is WeeklyActivityStep.Delete -> backend.delete(step.eventId)
                    is WeeklyActivityStep.Move -> backend.move(step.eventId, step.original, step.updated)
                }
                val advanced = journal.copy(nextStep = journal.nextStep + 1, inFlight = false)
                storage.write(ActivityWriteJournalCodec.encode(advanced))
                journal = advanced
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return ActivityWriteResult.NeedsReview(journal.progress())
            }
        }
        storage.write(null)
        return ActivityWriteResult.Complete
    }

    private suspend fun matchesBefore(step: WeeklyActivityStep, journal: ActivityWriteJournal): Boolean = when (step) {
        is WeeklyActivityStep.Create -> {
            val marker = parseActivityGroupDescription(step.form.description).marker
            marker != null && step.form.calendarId != null && backend.matching(marker, step.form.calendarId, journal.zoneId).isEmpty()
        }
        is WeeklyActivityStep.Update -> sameForm(backend.current(step.eventId, journal.zoneId), step.original, journal.zoneId)
        is WeeklyActivityStep.Truncate -> sameForm(backend.current(step.eventId, journal.zoneId), step.original, journal.zoneId)
        is WeeklyActivityStep.Delete -> sameForm(backend.current(step.eventId, journal.zoneId), step.original, journal.zoneId)
        is WeeklyActivityStep.Move -> {
            val parsed = parseActivityGroupDescription(step.updated.description)
            val marker = parsed.marker
            val calendar = step.updated.calendarId
            marker != null && calendar != null && sameForm(backend.current(step.eventId, journal.zoneId), step.original, journal.zoneId) &&
                backend.matching(marker, calendar, journal.zoneId, parsed.originalOccurrenceMillis).isEmpty()
        }
    }

    private enum class Reconcile { Applied, NotApplied, Uncertain }

    private suspend fun safeToApply(step: WeeklyActivityStep): Boolean {
        val eventId = when (step) {
            is WeeklyActivityStep.Create -> return true
            is WeeklyActivityStep.Update -> {
                val a = step.original
                val b = step.updated
                if (a.start == b.start && a.end == b.end && a.rrule == b.rrule && a.timezone == b.timezone) return true
                step.eventId
            }
            is WeeklyActivityStep.Truncate -> step.eventId
            is WeeklyActivityStep.Delete -> if (step.allowExceptions) return true else step.eventId
            is WeeklyActivityStep.Move -> {
                val a = step.original
                val b = step.updated
                if (a.start == b.start && a.end == b.end && a.rrule == b.rrule && a.timezone == b.timezone) return true
                step.eventId
            }
        }
        val state = backend.safety(eventId)
        return !state.hasExceptions && !state.hasAdditionalDates
    }

    private suspend fun reconcile(step: WeeklyActivityStep, journal: ActivityWriteJournal): Reconcile = when (step) {
        is WeeklyActivityStep.Create -> {
            val marker = parseActivityGroupDescription(step.form.description).marker
            val calendar = step.form.calendarId
            val matches = if (marker == null || calendar == null) emptyList() else backend.matching(marker, calendar, journal.zoneId)
            if (matches.size == 1 && sameForm(matches.single(), step.form, journal.zoneId)) Reconcile.Applied else Reconcile.Uncertain
        }
        is WeeklyActivityStep.Update -> compare(backend.current(step.eventId, journal.zoneId), step.original, step.updated, journal.zoneId)
        is WeeklyActivityStep.Truncate -> compare(backend.current(step.eventId, journal.zoneId), step.original, step.truncated, journal.zoneId)
        is WeeklyActivityStep.Delete -> {
            val current = backend.current(step.eventId, journal.zoneId)
            when (current) {
                null -> Reconcile.Applied
                else -> if (sameForm(current, step.original, journal.zoneId)) Reconcile.NotApplied else Reconcile.Uncertain
            }
        }
        is WeeklyActivityStep.Move -> {
            val parsed = parseActivityGroupDescription(step.updated.description)
            val marker = parsed.marker
            val calendar = step.updated.calendarId
            val targets = if (marker == null || calendar == null) emptyList() else {
                backend.matching(marker, calendar, journal.zoneId, parsed.originalOccurrenceMillis)
            }
            val source = backend.current(step.eventId, journal.zoneId)
            when {
                source == null && targets.size == 1 && sameForm(targets.single(), step.updated, journal.zoneId) -> Reconcile.Applied
                sameForm(source, step.original, journal.zoneId) && targets.isEmpty() -> Reconcile.NotApplied
                else -> Reconcile.Uncertain
            }
        }
    }

    private fun compare(current: EventForm?, before: EventForm, after: EventForm, zoneId: String): Reconcile = when {
        sameForm(current, after, zoneId) -> Reconcile.Applied
        sameForm(current, before, zoneId) -> Reconcile.NotApplied
        else -> Reconcile.Uncertain
    }

}

internal fun ActivityWriteJournal.progress() = ActivityWriteProgress(
        groupId, nextStep, steps.size, inFlight,
        steps.map { step ->
            when (step) {
                is WeeklyActivityStep.Create -> ActivityWriteStepSummary(ActivityWriteStepKind.Create, null, step.form.start.dateTime.toString())
                is WeeklyActivityStep.Update -> ActivityWriteStepSummary(ActivityWriteStepKind.Update, step.eventId, step.updated.start.dateTime.toString())
                is WeeklyActivityStep.Truncate -> ActivityWriteStepSummary(ActivityWriteStepKind.Truncate, step.eventId, step.original.start.dateTime.toString())
                is WeeklyActivityStep.Delete -> ActivityWriteStepSummary(ActivityWriteStepKind.Delete, step.eventId, step.original.start.dateTime.toString())
                is WeeklyActivityStep.Move -> ActivityWriteStepSummary(ActivityWriteStepKind.Move, step.eventId, step.updated.start.dateTime.toString())
            }
        },
    )

/** Match provider-normalized sets and equivalent rules without losing time-zone information. */
internal fun sameActivityForm(actual: EventForm?, expected: EventForm, zoneId: String): Boolean {
    if (actual == null || actual.isAllDay != expected.isAllDay) return false
    val deviceZone = TimeZone.of(zoneId)
    val actualZone = actual.resolvedZone(deviceZone)
    val expectedZone = expected.resolvedZone(deviceZone)
    if (actualZone.id != expectedZone.id) return false
    if (actual.isAllDay) {
        if (actual.start.date != expected.start.date || actual.end.date != expected.end.date) return false
    } else if (actual.startInstant(actualZone) != expected.startInstant(expectedZone) ||
        actual.endInstant(actualZone) != expected.endInstant(expectedZone)
    ) return false
    val actualRule = actual.rrule?.let { parseSimpleRecurrence(it, actualZone) }
    val expectedRule = expected.rrule?.let { parseSimpleRecurrence(it, expectedZone) }
    if (actual.rrule != expected.rrule && (actualRule == null || actualRule != expectedRule)) return false
    fun EventForm.normalized() = copy(
        start = expected.start,
        end = expected.end,
        timezone = expected.timezone,
        rrule = expected.rrule,
        reminders = reminders.sorted(),
        attendees = attendees.sortedWith(compareBy({ it.email }, { it.name }, { it.optional })),
        weeklySchedules = emptyList(),
    )
    return actual.normalized() == expected.normalized()
}

private fun sameForm(actual: EventForm?, expected: EventForm, zoneId: String) =
    sameActivityForm(actual, expected, zoneId)
