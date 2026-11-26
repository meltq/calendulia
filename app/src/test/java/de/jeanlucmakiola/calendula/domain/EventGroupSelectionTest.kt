package de.jeanlucmakiola.calendula.domain

import com.google.common.truth.Truth.assertThat
import de.jeanlucmakiola.calendula.testEvent
import kotlin.time.Duration.Companion.days
import org.junit.jupiter.api.Test

class EventGroupSelectionTest {
    @Test fun `selection toggles individual recurring occurrences and rejects read only events`() {
        val first = testEvent(id = 3)
        val later = first.copy(instanceId = 4, start = first.start + 1.days, end = first.end + 1.days)
        val selection = requireNotNull(EventGroupSelection.start(first, canEdit = true))
        assertThat(selection.toggle(later, canEdit = false)).isEqualTo(selection)
        val both = requireNotNull(selection.toggle(later, canEdit = true))
        assertThat(both.events).containsExactly(first, later).inOrder()
        assertThat(requireNotNull(both.toggle(first, canEdit = true)).events).containsExactly(later)
        assertThat(selection.toggle(first, canEdit = true)).isNull()
        assertThat(EventGroupSelection.start(first, canEdit = false)).isNull()
    }
}
