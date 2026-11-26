package de.jeanlucmakiola.calendula.domain

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class EventGroupLayoutTest {
    private val events = listOf(GroupEventSpan(1, 600, 630), GroupEventSpan(2, 645, 705))

    @Test fun `group plan covers every original and undo reverses all changes`() {
        val moved = EventGroupLayout.move(events, -15)
        val plan = planEventGroupEdit(events, moved.reversed())
        assertThat(plan.map { it.after }).containsExactlyElementsIn(moved).inOrder()
        assertThat(undoEventGroupEdit(plan).map { it.after }).containsExactlyElementsIn(events).inOrder()
        assertThrows<IllegalArgumentException> { planEventGroupEdit(events, moved.drop(1)) }
        assertThrows<IllegalArgumentException> { planEventGroupEdit(events, listOf(moved[0], moved[0])) }
    }

    @Test fun `resize removes exactly fifteen minutes proportionally from bottom`() {
        val resized = EventGroupLayout.resize(events, -15, GroupResizeEdge.Bottom)
        assertThat(resized).containsExactly(GroupEventSpan(1, 600, 625), GroupEventSpan(2, 640, 690)).inOrder()
    }

    @Test fun `top resize fixes last end and preserves gaps`() {
        val resized = EventGroupLayout.resize(events, -15, GroupResizeEdge.Top)
        assertThat(resized).containsExactly(GroupEventSpan(1, 615, 640), GroupEventSpan(2, 655, 705)).inOrder()
    }

    @Test fun `pack and distribution preserve durations`() {
        assertThat(EventGroupLayout.pack(events)).containsExactly(GroupEventSpan(1, 600, 630), GroupEventSpan(2, 630, 690)).inOrder()
        val three = events + GroupEventSpan(3, 720, 750)
        val distributed = EventGroupLayout.distributeGaps(three)
        assertThat(distributed.first().start).isEqualTo(600)
        assertThat(distributed.last().end).isEqualTo(750)
        assertThat(distributed[1].start - distributed[0].end).isEqualTo(distributed[2].start - distributed[1].end)
    }

    @Test fun `rounding and minimum duration retain exact total`() {
        val resized = EventGroupLayout.resize(listOf(GroupEventSpan(1, 0, 1), GroupEventSpan(2, 1, 10)), -5, GroupResizeEdge.Bottom)
        assertThat(resized.map { it.duration }).containsExactly(1L, 4L).inOrder()
        assertThrows<IllegalArgumentException> { EventGroupLayout.resize(events, -89, GroupResizeEdge.Bottom) }
    }
}
