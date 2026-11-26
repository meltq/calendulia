package de.jeanlucmakiola.calendula.domain

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Provider adapter for conflict-checked occurrence writes. */
interface EventGroupWriteBackend {
    suspend fun current(instanceId: Long): GroupEventSpan?
    /** Returns the actual provider identity after writing (an exception can get a new event ID). */
    suspend fun write(change: EventGroupEdit): GroupEventSpan
}

/** Persist this record before each provider call so interruption remains reviewable. */
data class EventGroupWriteJournal(val changes: List<EventGroupEdit>, val completed: Int = 0, val inFlight: Boolean = false)

interface EventGroupWriteStorage {
    suspend fun read(): EventGroupWriteJournal?
    suspend fun write(journal: EventGroupWriteJournal?)
}

sealed interface EventGroupWriteResult {
    data class Complete(val changes: List<EventGroupEdit>) : EventGroupWriteResult
    data object ChangedExternally : EventGroupWriteResult
    data object PreviousWritePending : EventGroupWriteResult
    /** Completed writes and the write whose outcome needs review. */
    data class Partial(val completed: List<EventGroupEdit>, val uncertain: EventGroupEdit) : EventGroupWriteResult
}

/** Serializes operations and verifies all preconditions before the first write. */
class EventGroupWriteCoordinator(private val backend: EventGroupWriteBackend, private val storage: EventGroupWriteStorage) {
    private val mutex = Mutex()

    /** Return interrupted work for explicit review before any subsequent group edit. */
    suspend fun pending(): EventGroupWriteJournal? = mutex.withLock { storage.read() }

    /** Called only after the user has reviewed the recorded partial operation. */
    suspend fun acknowledgeReviewed() = mutex.withLock { storage.write(null) }

    suspend fun apply(changes: List<EventGroupEdit>): EventGroupWriteResult = mutex.withLock {
        require(changes.isNotEmpty() && changes.map { it.before.instanceId }.distinct().size == changes.size)
        require(changes.all { it.before.instanceId == it.after.instanceId })
        if (storage.read() != null) return@withLock EventGroupWriteResult.PreviousWritePending
        for (change in changes) {
            if (backend.current(change.before.instanceId) != change.before) return@withLock EventGroupWriteResult.ChangedExternally
        }
        // A packed group often leaves its first event in place. Avoid creating
        // recurrence exceptions or otherwise rewriting unchanged occurrences.
        val writes = changes.filter { it.before != it.after }
        if (writes.isEmpty()) return@withLock EventGroupWriteResult.Complete(emptyList())
        val completed = mutableListOf<EventGroupEdit>()
        var journal = EventGroupWriteJournal(writes)
        storage.write(journal)
        for (change in writes) {
            try {
                journal = journal.copy(inFlight = true)
                storage.write(journal)
                val written = backend.write(change)
                require(written.instanceId == change.after.instanceId && written.start == change.after.start && written.end == change.after.end)
                completed += change.copy(after = written)
                journal = journal.copy(changes = completed + writes.drop(completed.size), completed = completed.size, inFlight = false)
                storage.write(journal)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                return@withLock EventGroupWriteResult.Partial(completed.toList(), change)
            }
        }
        storage.write(null)
        EventGroupWriteResult.Complete(completed)
    }
}
