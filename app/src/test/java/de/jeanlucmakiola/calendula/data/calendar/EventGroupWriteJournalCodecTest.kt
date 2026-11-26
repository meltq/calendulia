package de.jeanlucmakiola.calendula.data.calendar

import com.google.common.truth.Truth.assertThat
import de.jeanlucmakiola.calendula.domain.EventGroupEdit
import de.jeanlucmakiola.calendula.domain.EventGroupWriteJournal
import de.jeanlucmakiola.calendula.domain.GroupEventSpan
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class EventGroupWriteJournalCodecTest {
    @Test fun `round trip preserves provider identity and in flight state`() {
        val before = GroupEventSpan(7, 100, 130, eventId = 99)
        val journal = EventGroupWriteJournal(listOf(EventGroupEdit(before, before.copy(start = 110, end = 140))), inFlight = true)
        assertThat(EventGroupWriteJournalCodec.decode(EventGroupWriteJournalCodec.encode(journal))).isEqualTo(journal)
    }

    @Test fun `corrupt journal is rejected`() {
        assertThrows<IllegalArgumentException> { EventGroupWriteJournalCodec.decode("not base64!") }
    }
}
