package de.jeanlucmakiola.calendula.data.calendar

import de.jeanlucmakiola.calendula.data.prefs.CalendarPrefs
import de.jeanlucmakiola.calendula.domain.EventGroupEdit
import de.jeanlucmakiola.calendula.domain.EventGroupWriteJournal
import de.jeanlucmakiola.calendula.domain.EventGroupWriteStorage
import de.jeanlucmakiola.calendula.domain.GroupEventSpan
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.Base64
import kotlinx.coroutines.flow.first

/** Separate storage from recurring-activity journals so neither overwrites the other. */
internal class PersistentEventGroupWriteStorage(private val prefs: CalendarPrefs) : EventGroupWriteStorage {
    override suspend fun read(): EventGroupWriteJournal? = prefs.pendingEventGroupWrite.first()?.let(EventGroupWriteJournalCodec::decode)
    override suspend fun write(journal: EventGroupWriteJournal?) = prefs.setPendingEventGroupWrite(journal?.let(EventGroupWriteJournalCodec::encode))
}

internal object EventGroupWriteJournalCodec {
    fun encode(journal: EventGroupWriteJournal): String {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeInt(1); out.writeInt(journal.completed); out.writeBoolean(journal.inFlight); out.writeInt(journal.changes.size)
            journal.changes.forEach { change ->
                listOf(change.before, change.after).forEach { span ->
                    out.writeLong(span.instanceId); out.writeLong(span.eventId); out.writeLong(span.start); out.writeLong(span.end)
                }
            }
        }
        return Base64.getEncoder().encodeToString(bytes.toByteArray())
    }

    fun decode(encoded: String): EventGroupWriteJournal = DataInputStream(ByteArrayInputStream(Base64.getDecoder().decode(encoded))).use { input ->
        require(input.readInt() == 1)
        val completed = input.readInt()
        val inFlight = input.readBoolean()
        val count = input.readInt()
        require(count in 1..10_000 && completed in 0..count && (!inFlight || completed < count))
        fun span(): GroupEventSpan {
            val instanceId = input.readLong(); val eventId = input.readLong(); val start = input.readLong(); val end = input.readLong()
            return GroupEventSpan(instanceId, start, end, eventId)
        }
        val changes = List(count) { EventGroupEdit(span(), span()) }
        require(input.available() == 0 && changes.all { it.before.instanceId == it.after.instanceId })
        EventGroupWriteJournal(changes, completed, inFlight)
    }
}
