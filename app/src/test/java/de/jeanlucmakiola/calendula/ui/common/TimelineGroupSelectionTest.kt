package de.jeanlucmakiola.calendula.ui.common

import com.google.common.truth.Truth.assertThat
import de.jeanlucmakiola.calendula.testEvent
import org.junit.jupiter.api.Test
import de.jeanlucmakiola.calendula.domain.GroupResizeEdge
import kotlin.time.Instant

class TimelineGroupSelectionTest {
    @Test fun `packing and distributing preview selected event bounds`() {
        val controller = TimelineDragController()
        val first = testEvent(id = 1, start = Instant.fromEpochMilliseconds(0), end = Instant.fromEpochMilliseconds(30 * 60_000L))
        val second = testEvent(id = 2, start = Instant.fromEpochMilliseconds(45 * 60_000L), end = Instant.fromEpochMilliseconds(75 * 60_000L))
        val third = testEvent(id = 3, start = Instant.fromEpochMilliseconds(105 * 60_000L), end = Instant.fromEpochMilliseconds(135 * 60_000L))
        controller.beginGroupSelection(first, true)
        controller.toggleGroupSelection(second, true)
        controller.toggleGroupSelection(third, true)
        assertThat(controller.previewGroupPack()).isTrue()
        assertThat(controller.groupPreview?.map { it.start.toEpochMilliseconds() }).containsExactly(0L, 30 * 60_000L, 60 * 60_000L).inOrder()
        assertThat(controller.previewGroupDistribute()).isTrue()
        assertThat(controller.groupPreview?.last()?.end).isEqualTo(third.end)
        assertThat(controller.groupSelection?.events).containsExactly(first, second, third).inOrder()
    }
    @Test fun `group preview moves and resizes selected occurrences without changing selection`() {
        val controller = TimelineDragController()
        val first = testEvent(id = 1, start = Instant.fromEpochMilliseconds(0), end = Instant.fromEpochMilliseconds(30 * 60_000L))
        val second = testEvent(id = 2, start = Instant.fromEpochMilliseconds(45 * 60_000L), end = Instant.fromEpochMilliseconds(105 * 60_000L))
        controller.beginGroupSelection(first, true)
        controller.toggleGroupSelection(second, true)
        controller.previewGroupMove(15 * 60_000L)
        assertThat(controller.groupPreview?.map { it.start.toEpochMilliseconds() }).containsExactly(15 * 60_000L, 60 * 60_000L).inOrder()
        assertThat(controller.previewGroupResize(-15, GroupResizeEdge.Bottom)).isTrue()
        assertThat(controller.groupPreview?.map { it.end.toEpochMilliseconds() }).containsExactly(25 * 60_000L, 90 * 60_000L).inOrder()
        val plan = requireNotNull(controller.groupPreviewPlan())
        assertThat(plan.map { it.before.duration }).containsExactly(30L, 60L).inOrder()
        assertThat(plan.map { it.after.duration }).containsExactly(25L, 50L).inOrder()
        assertThat(controller.groupSelection?.events).containsExactly(first, second).inOrder()
        controller.cancelGroupPreview()
        assertThat(controller.groupPreview).isNull()
        assertThat(controller.groupPreviewPlan()).isNull()
    }
    @Test fun `controller tracks group membership and clears it with selection`() {
        val controller = TimelineDragController()
        val first = testEvent(id = 1)
        val second = testEvent(id = 2)
        assertThat(controller.beginGroupSelection(first, canEdit = true)).isTrue()
        controller.toggleGroupSelection(second, canEdit = false)
        assertThat(controller.groupSelection?.events).containsExactly(first)
        controller.toggleGroupSelection(second, canEdit = true)
        assertThat(controller.groupSelection?.events).containsExactly(first, second).inOrder()
        controller.deselect()
        assertThat(controller.groupSelection).isNull()
    }
}
