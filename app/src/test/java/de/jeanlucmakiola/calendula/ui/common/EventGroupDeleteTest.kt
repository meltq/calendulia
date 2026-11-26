package de.jeanlucmakiola.calendula.ui.common

import com.google.common.truth.Truth.assertThat
import de.jeanlucmakiola.calendula.MainDispatcherExtension
import de.jeanlucmakiola.calendula.data.calendar.FakeCalendarDataSource
import de.jeanlucmakiola.calendula.data.calendar.PersistentEventGroupWriteStorage
import de.jeanlucmakiola.calendula.data.time.FakeZoneSource
import de.jeanlucmakiola.calendula.domain.CalendarSource
import de.jeanlucmakiola.calendula.domain.EventGroupEdit
import de.jeanlucmakiola.calendula.domain.EventGroupWriteJournal
import de.jeanlucmakiola.calendula.domain.GroupEventSpan
import de.jeanlucmakiola.calendula.testEvent
import de.jeanlucmakiola.calendula.testPrefs
import de.jeanlucmakiola.calendula.testRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class EventGroupDeleteTest {
    @JvmField @RegisterExtension val mainDispatcher = MainDispatcherExtension()
    private val dispatcher = mainDispatcher.dispatcher
    private val events = listOf(
        testEvent(id = 1, start = Instant.fromEpochMilliseconds(60_000), end = Instant.fromEpochMilliseconds(120_000)),
        testEvent(id = 2, start = Instant.fromEpochMilliseconds(180_000), end = Instant.fromEpochMilliseconds(240_000)),
    )

    private fun source() = FakeCalendarDataSource().apply {
        calendarsResult = listOf(CalendarSource(id = 1, displayName = "Test", accountName = "local", accountType = "LOCAL",
            color = 0, isVisibleInSystem = true, canModifyContents = true))
        instancesResult = { _, _ -> events }
    }

    @Test fun `deletes each selected occurrence`(@TempDir dir: Path) = runTest(dispatcher) {
        val prefs = testPrefs(dir, CoroutineScope(dispatcher))
        val source = source()
        val vm = EventGroupEditViewModel(testRepository(source, dir, dispatcher, prefs), prefs, FakeZoneSource())
        vm.deleteSelected(events)
        advanceUntilIdle()
        assertThat(source.deletedOccurrences).containsExactly(1L to 60_000L, 2L to 180_000L).inOrder()
        assertThat(vm.deleteResult.value).isEqualTo(2 to 2)
    }

    @Test fun `stale selection prevents every delete`(@TempDir dir: Path) = runTest(dispatcher) {
        val prefs = testPrefs(dir, CoroutineScope(dispatcher))
        val source = source().apply { instancesResult = { _, _ -> events.take(1) } }
        val vm = EventGroupEditViewModel(testRepository(source, dir, dispatcher, prefs), prefs, FakeZoneSource())
        vm.deleteSelected(events)
        advanceUntilIdle()
        assertThat(source.deletedOccurrences).isEmpty()
        assertThat(vm.deleteResult.value).isEqualTo(0 to 2)
    }

    @Test fun `reports completed deletions and stops at first failure`(@TempDir dir: Path) = runTest(dispatcher) {
        val prefs = testPrefs(dir, CoroutineScope(dispatcher))
        val source = source().apply {
            writeError = SecurityException("test provider failure")
            occurrenceDeletesBeforeError = 1
        }
        val vm = EventGroupEditViewModel(testRepository(source, dir, dispatcher, prefs), prefs, FakeZoneSource())
        vm.deleteSelected(events)
        advanceUntilIdle()
        assertThat(source.deletedOccurrences).containsExactly(1L to 60_000L)
        assertThat(vm.deleteResult.value).isEqualTo(1 to 2)
    }

    @Test fun `pending group edit prevents deletion`(@TempDir dir: Path) = runTest(dispatcher) {
        val prefs = testPrefs(dir, CoroutineScope(dispatcher))
        val before = GroupEventSpan(1, 1, 2)
        val pending = EventGroupWriteJournal(listOf(EventGroupEdit(before, before.copy(start = 2, end = 3))))
        PersistentEventGroupWriteStorage(prefs).write(pending)
        val source = source()
        val vm = EventGroupEditViewModel(testRepository(source, dir, dispatcher, prefs), prefs, FakeZoneSource())
        vm.deleteSelected(events)
        advanceUntilIdle()
        assertThat(source.deletedOccurrences).isEmpty()
        assertThat(vm.pending.value).isEqualTo(pending)
    }
}
