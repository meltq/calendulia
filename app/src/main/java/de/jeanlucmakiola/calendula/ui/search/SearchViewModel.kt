package de.jeanlucmakiola.calendula.ui.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import de.jeanlucmakiola.calendula.data.calendar.CalendarRepository
import de.jeanlucmakiola.calendula.data.calendar.ActivityOperationPendingException
import de.jeanlucmakiola.calendula.domain.parseActivityGroupDescription
import de.jeanlucmakiola.calendula.domain.EventInstance
import de.jeanlucmakiola.calendula.domain.EventSearch
import de.jeanlucmakiola.calendula.domain.RecurringWriteScope
import de.jeanlucmakiola.calendula.ui.common.deleteEvent
import de.jeanlucmakiola.calendula.domain.SearchResults
import de.jeanlucmakiola.floret.android.stateWhileSubscribed
import de.jeanlucmakiola.floret.di.IoDispatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import javax.inject.Inject

/** Shortest query that triggers a search; one character matches almost everything. */
private const val MIN_QUERY_LENGTH = 2

sealed interface SearchUiState {
    /** No query yet, or one too short to search — show the prompt. */
    data object Idle : SearchUiState

    /** A query ran but matched nothing. */
    data class Empty(val query: String) : SearchUiState

    /** Matches by month — see [de.jeanlucmakiola.calendula.domain.EventSearch]. */
    data class Results(
        val results: SearchResults,
        /** Rows from these are kept out of selection rather than failing later. */
        val readOnlyCalendarIds: Set<Long> = emptySet(),
        /** Search hits that belong to a grouped weekly activity. */
        val activityEventIds: Set<Long> = emptySet(),
    ) : SearchUiState {
        val events: List<EventInstance> get() = results.allHits.map { it.event }

        fun isDeletable(event: EventInstance): Boolean =
            event.calendarId !in readOnlyCalendarIds
    }
}

/** Outcome of deleting the selected results (#80). */
sealed interface BulkDeleteUiState {
    data object Idle : BulkDeleteUiState

    data object Deleting : BulkDeleteUiState

    /** Terminal: [deleted] events went, [failed] wouldn't. */
    data class Done(val deleted: Int, val failed: Int) : BulkDeleteUiState

    /** WRITE_CALENDAR was revoked after [deleted] went; the rest wasn't tried. */
    data class NeedsPermission(val deleted: Int) : BulkDeleteUiState
}

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
@HiltViewModel
class SearchViewModel @Inject constructor(
    private val repository: CalendarRepository,
    @IoDispatcher private val io: CoroutineDispatcher,
) : ViewModel() {

    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()

    /** Bumped after a delete so the same query re-runs against the changed provider. */
    private val _reload = MutableStateFlow(0)

    private val _selection = MutableStateFlow<Set<Long>>(emptySet())

    /** Event ids picked in selection mode; empty means the mode is off. */
    val selection: StateFlow<Set<Long>> = _selection.asStateFlow()

    private val _deleteState = MutableStateFlow<BulkDeleteUiState>(BulkDeleteUiState.Idle)
    val deleteState: StateFlow<BulkDeleteUiState> = _deleteState.asStateFlow()

    val state: StateFlow<SearchUiState> = combine(
        _query.debounce(250L).map { it.trim() }.distinctUntilChanged(),
        _reload,
    ) { q, _ -> q }
        .mapLatest { q ->
            if (q.length < MIN_QUERY_LENGTH) {
                SearchUiState.Idle
            } else {
                val now = Clock.System.now()
                val zone = TimeZone.currentSystemDefault()
                val candidates = repository.searchEvents(q)
                val results = EventSearch.search(
                    candidates = candidates,
                    query = q,
                    now = now,
                    todayStart = now.toLocalDateTime(zone).date.atStartOfDayIn(zone),
                    zone = zone,
                )
                if (results.isEmpty) {
                    SearchUiState.Empty(q)
                } else {
                    SearchUiState.Results(
                        results = results,
                        readOnlyCalendarIds = readOnlyCalendarIds(),
                        activityEventIds = candidates.filter {
                            it.isActivity || parseActivityGroupDescription(it.description.orEmpty()).groupId != null
                        }.map { it.event.eventId }.toSet(),
                    )
                }
            }
        }
        .catch { emit(SearchUiState.Idle) }
        .flowOn(io)
        .stateWhileSubscribed(viewModelScope, SearchUiState.Idle)

    fun setQuery(value: String) {
        if (value != _query.value) _selection.value = emptySet()
        _query.value = value
    }

    /** Toggle one result; the first pick is what turns selection mode on. */
    fun toggleSelection(eventId: Long) {
        val current = _selection.value
        _selection.value = if (eventId in current) current - eventId else current + eventId
    }

    /** Pick every result that lives in a writable calendar. */
    fun selectAll() {
        val results = state.value as? SearchUiState.Results ?: return
        _selection.value = results.events.filter(results::isDeletable).map { it.eventId }.toSet()
    }

    /** Leave selection mode. */
    fun clearSelection() {
        _selection.value = emptySet()
    }

    /** Whether the batch needs a [RecurringWriteScope] decision before it runs. */
    fun selectionHasRecurring(): Boolean {
        val results = state.value as? SearchUiState.Results ?: return false
        val picked = _selection.value
        return results.events.any { it.eventId in picked && (it.isRecurring || it.eventId in results.activityEventIds) }
    }

    fun selectionHasActivity(): Boolean {
        val results = state.value as? SearchUiState.Results ?: return false
        return _selection.value.any { it in results.activityEventIds }
    }

    /**
     * Delete every selected event. [scope] reaches the recurring ones only; a
     * one-off always goes whole. One at a time, so a single failure doesn't take
     * the rest with it — the tally lands in [deleteState].
     */
    fun deleteSelected(scope: RecurringWriteScope) {
        if (_deleteState.value == BulkDeleteUiState.Deleting) return
        val results = state.value as? SearchUiState.Results ?: return
        val picked = _selection.value
        val targets = results.events.filter { it.eventId in picked && results.isDeletable(it) }
        if (targets.isEmpty()) return

        viewModelScope.launch {
            _deleteState.value = BulkDeleteUiState.Deleting
            var deleted = 0
            var failed = 0
            var denied = false
            // Read grouping before deleting anything: a whole-activity write can
            // remove several selected search hits in one operation.
            val groups = mutableMapOf<Long, Pair<Long, java.util.UUID>?>()
            for (event in targets) {
                try {
                    val detail = withContext(io) { repository.eventDetail(event.eventId) }
                    val id = parseActivityGroupDescription(detail.description.orEmpty()).groupId
                    groups[event.eventId] = id?.let { event.calendarId to it }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: SecurityException) {
                    denied = true
                    break
                } catch (_: Exception) {
                    // A later delete rechecks the event and reports the failure.
                    groups[event.eventId] = null
                }
            }
            val completedGroups = mutableMapOf<Pair<Long, java.util.UUID>, Boolean>()
            for (event in if (denied) emptyList() else targets.sortedBy { it.start }) {
                val group = groups[event.eventId].takeUnless { scope == RecurringWriteScope.ThisEvent }
                val previous = group?.let { completedGroups[it] }
                if (previous != null) {
                    if (previous) deleted++ else failed++
                    continue
                }
                try {
                    withContext(io) { deleteOne(event, scope, isActivity = groups[event.eventId] != null) }
                    deleted++
                    if (group != null) completedGroups[group] = true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: SecurityException) {
                    denied = true
                    break
                } catch (e: ActivityOperationPendingException) {
                    failed++
                    break
                } catch (e: Exception) {
                    failed++
                    if (group != null) completedGroups[group] = false
                }
            }
            _selection.value = emptySet()
            _reload.value += 1
            _deleteState.value = if (denied) {
                BulkDeleteUiState.NeedsPermission(deleted = deleted)
            } else {
                BulkDeleteUiState.Done(deleted = deleted, failed = failed)
            }
        }
    }

    /** Reset [deleteState] after the screen showed the outcome. */
    fun consumeDeleteResult() {
        _deleteState.value = BulkDeleteUiState.Idle
    }

    private suspend fun deleteOne(event: EventInstance, scope: RecurringWriteScope, isActivity: Boolean) {
        repository.deleteEvent(
            eventId = event.eventId,
            beginMillis = event.start.toEpochMilliseconds(),
            scope = if (event.isRecurring || isActivity) scope else RecurringWriteScope.AllEvents,
        )
    }

    private suspend fun readOnlyCalendarIds(): Set<Long> =
        repository.calendars().first()
            .filterNot { it.canModifyContents }
            .map { it.id }
            .toSet()
}
