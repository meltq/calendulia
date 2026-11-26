package de.jeanlucmakiola.calendula.ui.common

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import de.jeanlucmakiola.calendula.data.calendar.CalendarEventGroupWriteBackend
import de.jeanlucmakiola.calendula.data.calendar.CalendarRepository
import de.jeanlucmakiola.calendula.data.calendar.PersistentEventGroupWriteStorage
import de.jeanlucmakiola.calendula.data.prefs.CalendarPrefs
import de.jeanlucmakiola.calendula.domain.EventGroupEdit
import de.jeanlucmakiola.calendula.domain.EventInstance
import de.jeanlucmakiola.calendula.domain.RecurringWriteScope
import de.jeanlucmakiola.calendula.domain.EventGroupWriteCoordinator
import de.jeanlucmakiola.calendula.domain.EventGroupWriteJournal
import de.jeanlucmakiola.calendula.domain.EventGroupWriteResult
import de.jeanlucmakiola.calendula.domain.undoEventGroupEdit
import de.jeanlucmakiola.calendula.domain.parseActivityGroupDescription
import de.jeanlucmakiola.calendula.data.time.ZoneSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import javax.inject.Inject

/** Owns the group write and recovery state while the calendar screen is open. */
@HiltViewModel
class EventGroupEditViewModel @Inject constructor(
    private val repository: CalendarRepository,
    prefs: CalendarPrefs,
    private val zoneSource: ZoneSource,
) : ViewModel() {
    private val storage = PersistentEventGroupWriteStorage(prefs)
    private val _result = MutableStateFlow<EventGroupWriteResult?>(null)
    val result = _result.asStateFlow()
    fun clearResult() { _result.value = null }
    private val _pending = MutableStateFlow<EventGroupWriteJournal?>(null)
    val pending = _pending.asStateFlow()
    private val _busy = MutableStateFlow(false)
    val busy = _busy.asStateFlow()
    private val _error = MutableStateFlow(false)
    val error = _error.asStateFlow()
    private val _canUndo = MutableStateFlow(false)
    val canUndo = _canUndo.asStateFlow()
    private var undo: List<EventGroupEdit>? = null
    private var awaitingScope: List<EventGroupEdit>? = null
    private val _scopePrompt = MutableStateFlow(false)
    val scopePrompt = _scopePrompt.asStateFlow()
    private val _deleteResult = MutableStateFlow<Pair<Int, Int>?>(null)
    val deleteResult = _deleteResult.asStateFlow()

    fun clearDeleteResult() { _deleteResult.value = null }

    /** Delete only the selected occurrences, stopping at the first failed write. */
    fun deleteSelected(events: List<EventInstance>) {
        if (_busy.value || _error.value || _pending.value != null || events.isEmpty()) return
        _deleteResult.value = null
        _busy.value = true
        viewModelScope.launch {
            var deleted = 0
            var blockedByPending = false
            try {
                // Initialization reads the journal asynchronously; check it again
                // before deleting so an unfinished edit cannot race this action.
                val pending = storage.read()
                if (pending != null) {
                    _pending.value = pending
                    blockedByPending = true
                    return@launch
                }
                val calendars = repository.calendars().first().associateBy { it.id }
                val valid = events.all { event ->
                    val calendar = calendars[event.calendarId]
                    calendar?.canModifyContents == true && !calendar.isManaged &&
                        repository.eventOccurrences(event.eventId, event.start..event.end).any {
                            it.eventId == event.eventId && it.start == event.start && it.end == event.end
                        }
                }
                if (valid) {
                    for (event in events) {
                        val outcome = repository.tryDeleteEvent(event.eventId, event.start.toEpochMilliseconds(), RecurringWriteScope.ThisEvent)
                        if (outcome != DeleteOutcome.Deleted) break
                        deleted++
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Report the completed count below. */ }
            finally {
                if (deleted > 0) { undo = null; _canUndo.value = false }
                if (!blockedByPending) _deleteResult.value = deleted to events.size
                _busy.value = false
            }
        }
    }

    init { viewModelScope.launch {
        try { _pending.value = storage.read() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { _error.value = true }
    } }

    fun requestApply(changes: List<EventGroupEdit>) {
        if (_busy.value || _error.value || changes.isEmpty()) return
        _result.value = null
        _busy.value = true
        viewModelScope.launch {
            try {
                val recurring = changes.any { change ->
                    val detail = repository.eventDetail(change.before.eventId)
                    !detail.rrule.isNullOrBlank() || detail.isException || parseActivityGroupDescription(detail.description.orEmpty()).groupId != null
                }
                _busy.value = false
                if (recurring) { awaitingScope = changes; _scopePrompt.value = true } else apply(changes)
            } catch (cancelled: CancellationException) { _busy.value = false; throw cancelled }
            catch (_: Exception) { _busy.value = false; _error.value = true }
        }
    }

    fun applyOccurrences() {
        val changes = awaitingScope ?: return
        awaitingScope = null; _scopePrompt.value = false
        apply(changes)
    }

    fun cancelScope() { awaitingScope = null; _scopePrompt.value = false }

    private fun apply(changes: List<EventGroupEdit>) {
        if (_busy.value || _error.value || changes.isEmpty()) return
        _result.value = null
        _busy.value = true
        viewModelScope.launch {
            try {
                val coordinator = EventGroupWriteCoordinator(CalendarEventGroupWriteBackend(repository, changes, zoneSource.current()), storage)
                val outcome = coordinator.apply(changes)
                undo = (outcome as? EventGroupWriteResult.Complete)?.changes?.takeIf { it.isNotEmpty() }
                _canUndo.value = undo != null
                _result.value = outcome
                _pending.value = coordinator.pending()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _error.value = true
            } finally { _busy.value = false }
        }
    }

    fun undo() {
        val changes = undo ?: return
        undo = null
        _canUndo.value = false
        apply(undoEventGroupEdit(changes))
    }

    fun acknowledgeReviewed() {
        if (_busy.value) return
        viewModelScope.launch { storage.write(null); _pending.value = null }
    }
}
