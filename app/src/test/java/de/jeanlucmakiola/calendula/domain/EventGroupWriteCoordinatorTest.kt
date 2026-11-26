package de.jeanlucmakiola.calendula.domain

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.CancellationException
import org.junit.jupiter.api.Test

class EventGroupWriteCoordinatorTest {
    private class Storage : EventGroupWriteStorage {
        var value: EventGroupWriteJournal? = null
        override suspend fun read() = value
        override suspend fun write(journal: EventGroupWriteJournal?) { value = journal }
    }
    private val before = listOf(GroupEventSpan(1, 0, 30), GroupEventSpan(2, 40, 100))
    private val edits = planEventGroupEdit(before, EventGroupLayout.move(before, 15))

    @Test fun `unchanged occurrences are checked but not written`() = runTest {
        val checked = mutableListOf<Long>()
        val written = mutableListOf<Long>()
        val backend = object : EventGroupWriteBackend {
            override suspend fun current(instanceId: Long): GroupEventSpan {
                checked += instanceId
                return before.first { it.instanceId == instanceId }
            }
            override suspend fun write(change: EventGroupEdit): GroupEventSpan {
                written += change.before.instanceId
                return change.after
            }
        }
        val changes = planEventGroupEdit(before, EventGroupLayout.pack(before))
        val result = EventGroupWriteCoordinator(backend, Storage()).apply(changes) as EventGroupWriteResult.Complete
        assertThat(checked).containsExactly(1L, 2L).inOrder()
        assertThat(written).containsExactly(2L)
        assertThat(result.changes).hasSize(1)
    }

    @Test fun `completed writes retain provider assigned exception IDs`() = runTest {
        val backend = object : EventGroupWriteBackend {
            override suspend fun current(instanceId: Long) = before.first { it.instanceId == instanceId }
            override suspend fun write(change: EventGroupEdit) = change.after.copy(eventId = change.after.eventId + 100)
        }
        val result = EventGroupWriteCoordinator(backend, Storage()).apply(edits) as EventGroupWriteResult.Complete
        assertThat(result.changes.map { it.after.eventId }).containsExactly(101L, 102L).inOrder()
    }

    @Test fun `cancellation leaves an in-flight record for review`() = runTest {
        val backend = object : EventGroupWriteBackend {
            override suspend fun current(instanceId: Long) = before.first { it.instanceId == instanceId }
            override suspend fun write(change: EventGroupEdit): GroupEventSpan { throw CancellationException("interrupted") }
        }
        val storage = Storage()
        try { EventGroupWriteCoordinator(backend, storage).apply(edits) } catch (_: CancellationException) { }
        assertThat(storage.value).isEqualTo(EventGroupWriteJournal(edits, completed = 0, inFlight = true))
    }

    @Test fun `preflight prevents every write when any occurrence changed`() = runTest {
        var writes = 0
        val backend = object : EventGroupWriteBackend {
            override suspend fun current(instanceId: Long) = before.first { it.instanceId == instanceId }.let { if (instanceId == 2L) it.copy(end = 101) else it }
            override suspend fun write(change: EventGroupEdit): GroupEventSpan { writes++; return change.after }
        }
        assertThat(EventGroupWriteCoordinator(backend, Storage()).apply(edits)).isEqualTo(EventGroupWriteResult.ChangedExternally)
        assertThat(writes).isEqualTo(0)
    }

    @Test fun `failure identifies completed and uncertain writes`() = runTest {
        val backend = object : EventGroupWriteBackend {
            override suspend fun current(instanceId: Long) = before.first { it.instanceId == instanceId }
            override suspend fun write(change: EventGroupEdit): GroupEventSpan { if (change.before.instanceId == 2L) error("provider failed"); return change.after }
        }
        val storage = Storage()
        val coordinator = EventGroupWriteCoordinator(backend, storage)
        assertThat(coordinator.apply(edits)).isEqualTo(EventGroupWriteResult.Partial(listOf(edits[0]), edits[1]))
        assertThat(storage.value).isEqualTo(EventGroupWriteJournal(edits, completed = 1, inFlight = true))
        assertThat(coordinator.apply(edits)).isEqualTo(EventGroupWriteResult.PreviousWritePending)
        assertThat(coordinator.pending()).isEqualTo(storage.value)
        coordinator.acknowledgeReviewed()
        assertThat(coordinator.pending()).isNull()
    }
}
