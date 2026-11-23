package de.jeanlucmakiola.calendula.data.calendar

import com.google.common.truth.Truth.assertThat
import de.jeanlucmakiola.calendula.domain.ActivityGroupMarker
import de.jeanlucmakiola.calendula.domain.EventForm
import de.jeanlucmakiola.calendula.domain.FormTime
import de.jeanlucmakiola.calendula.domain.WeeklyActivitySchedule
import de.jeanlucmakiola.calendula.domain.WeeklyActivityStep
import de.jeanlucmakiola.calendula.domain.WeeklyActivitySafety
import de.jeanlucmakiola.calendula.domain.parseActivityGroupDescription
import de.jeanlucmakiola.calendula.domain.weeklyActivityForms
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import org.junit.jupiter.api.Test
import java.util.UUID

class ActivityWriteCoordinatorTest {
    private class Storage : ActivityWriteStorage {
        var value: String? = null
        override suspend fun read(): String? = value
        override suspend fun write(value: String?) { this.value = value }
    }

    private class Backend : ActivityWriteBackend {
        val rows = mutableMapOf<Long, EventForm>()
        var nextId = 1L
        var failCreateNumber: Int? = null
        var createCalls = 0
        var failAfterUpdate = false
        var failAfterMove = false
        var exceptionIds = emptySet<Long>()
        var addExceptionAfterUpdate: Long? = null
        override suspend fun current(eventId: Long, zoneId: String) = rows[eventId]
        override suspend fun matching(marker: ActivityGroupMarker, calendarId: Long, zoneId: String, originalOccurrenceMillis: Long?) = rows.values.filter {
            val parsed = parseActivityGroupDescription(it.description)
            it.calendarId == calendarId && parsed.marker == marker && parsed.originalOccurrenceMillis == originalOccurrenceMillis
        }
        override suspend fun safety(eventId: Long) = WeeklyActivitySafety(eventId in exceptionIds, false)
        override suspend fun create(form: EventForm) {
            createCalls++
            if (createCalls == failCreateNumber) error("provider failed before insert")
            rows[nextId++] = form
        }
        override suspend fun update(eventId: Long, original: EventForm, updated: EventForm) {
            rows[eventId] = updated
            addExceptionAfterUpdate?.let { exceptionIds = exceptionIds + it }
            if (failAfterUpdate) error("provider failed after update")
        }
        override suspend fun truncate(eventId: Long, beginMillis: Long) = error("not used")
        override suspend fun delete(eventId: Long) { rows.remove(eventId) }
        override suspend fun move(eventId: Long, original: EventForm, updated: EventForm) {
            rows.remove(eventId)
            rows[nextId++] = updated
            if (failAfterMove) error("provider failed after move")
        }
    }

    private val groupId = UUID.randomUUID()
    private val forms = weeklyActivityForms(
        EventForm(
            calendarId = 10, title = "Routine",
            start = FormTime(LocalDateTime(2026, 11, 23, 22, 0)),
            end = FormTime(LocalDateTime(2026, 11, 23, 22, 30)),
        ),
        listOf(
            WeeklyActivitySchedule(setOf(DayOfWeek.MONDAY), LocalTime(22, 0), LocalTime(22, 30)),
            WeeklyActivitySchedule(setOf(DayOfWeek.SATURDAY), LocalTime(23, 0), LocalTime(23, 30)),
        ),
        groupId,
    )

    @Test
    fun `interrupted update is reconciled without applying it twice`() = runTest {
        val storage = Storage()
        val backend = Backend().apply { rows[42] = forms[0]; failAfterUpdate = true }
        val coordinator = ActivityWriteCoordinator(storage, backend)
        val step = WeeklyActivityStep.Update(42, forms[0], forms[0].copy(title = "Changed"))
        val result = coordinator.start(10, groupId, "UTC", listOf(step))
        assertThat(result).isInstanceOf(ActivityWriteResult.NeedsReview::class.java)
        assertThat(coordinator.pending()!!.inFlight).isTrue()
        backend.failAfterUpdate = false
        assertThat(coordinator.resume()).isEqualTo(ActivityWriteResult.Complete)
        assertThat(backend.rows[42]!!.title).isEqualTo("Changed")
        assertThat(storage.value).isNull()
    }

    @Test
    fun `uncertain create is not repeated when the result cannot be established`() = runTest {
        val storage = Storage()
        val backend = Backend().apply { failCreateNumber = 2 }
        val coordinator = ActivityWriteCoordinator(storage, backend)
        val steps = forms.map { WeeklyActivityStep.Create(it) }
        val result = coordinator.start(10, groupId, "UTC", steps)
        assertThat(result).isInstanceOf(ActivityWriteResult.NeedsReview::class.java)
        assertThat(backend.rows).hasSize(1)
        assertThat(coordinator.resume()).isInstanceOf(ActivityWriteResult.NeedsReview::class.java)
        assertThat(backend.createCalls).isEqualTo(2)
        assertThat(backend.rows).hasSize(1)
        assertThat(coordinator.pending()!!.completed).isEqualTo(1)
    }

    @Test
    fun `preflight notices an externally changed member before any writes`() = runTest {
        val storage = Storage()
        val backend = Backend().apply {
            rows[1] = forms[0]
            rows[2] = forms[1].copy(title = "Changed externally")
        }
        val coordinator = ActivityWriteCoordinator(storage, backend)
        val steps = forms.mapIndexed { index, form -> WeeklyActivityStep.Update(index + 1L, form, form.copy(title = "New")) }
        assertThat(coordinator.start(10, groupId, "UTC", steps)).isEqualTo(ActivityWriteResult.ChangedExternally)
        assertThat(backend.rows[1]!!.title).isEqualTo("Routine")
        assertThat(storage.value).isNull()
    }

    @Test
    fun `an exception arriving after preflight prevents the next schedule rewrite`() = runTest {
        val storage = Storage()
        val backend = Backend().apply {
            rows[1] = forms[0]
            rows[2] = forms[1]
            addExceptionAfterUpdate = 2
        }
        val coordinator = ActivityWriteCoordinator(storage, backend)
        val moved = forms[1].copy(start = forms[1].start.copy(dateTime = LocalDateTime(2026, 11, 28, 21, 0)))
        val steps = listOf(
            WeeklyActivityStep.Update(1, forms[0], forms[0].copy(title = "Changed")),
            WeeklyActivityStep.Update(2, forms[1], moved),
        )
        val result = coordinator.start(10, groupId, "UTC", steps)
        assertThat(result).isInstanceOf(ActivityWriteResult.NeedsReview::class.java)
        assertThat(coordinator.pending()!!.completed).isEqualTo(1)
        assertThat(backend.rows[2]).isEqualTo(forms[1])
    }

    @Test
    fun `an interrupted calendar move is reconciled without duplicating the series`() = runTest {
        val storage = Storage()
        val backend = Backend().apply { rows[42] = forms[0]; failAfterMove = true }
        val coordinator = ActivityWriteCoordinator(storage, backend)
        val step = WeeklyActivityStep.Move(42, forms[0], forms[0].copy(calendarId = 20))
        assertThat(coordinator.start(10, groupId, "UTC", listOf(step)))
            .isInstanceOf(ActivityWriteResult.NeedsReview::class.java)
        backend.failAfterMove = false
        assertThat(coordinator.resume()).isEqualTo(ActivityWriteResult.Complete)
        assertThat(backend.rows.values.map { it.calendarId }).containsExactly(20L)
    }
}
