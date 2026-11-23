package de.jeanlucmakiola.calendula.data.calendar

import de.jeanlucmakiola.calendula.domain.AccessLevel
import de.jeanlucmakiola.calendula.domain.Availability
import de.jeanlucmakiola.calendula.domain.EventAttendee
import de.jeanlucmakiola.calendula.domain.EventForm
import de.jeanlucmakiola.calendula.domain.EventStatus
import de.jeanlucmakiola.calendula.domain.FormTime
import de.jeanlucmakiola.calendula.domain.WeeklyActivityStep
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.UtcOffset
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.Base64
import java.util.UUID

/** Durable write-ahead record. In-flight means a provider write may have landed. */
internal data class ActivityWriteJournal(
    val id: UUID,
    val calendarId: Long,
    val groupId: UUID,
    val zoneId: String,
    val steps: List<WeeklyActivityStep>,
    val nextStep: Int = 0,
    val inFlight: Boolean = false,
)

/** A bounded, versioned encoding kept in app-private preferences. */
internal object ActivityWriteJournalCodec {
    private const val VERSION = 3
    private const val MAX_STRING_BYTES = 16 * 1024 * 1024
    private const val MAX_STEPS = 1000

    fun encode(journal: ActivityWriteJournal): String {
        require(journal.steps.size <= MAX_STEPS && journal.nextStep in 0..journal.steps.size)
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeInt(VERSION)
            out.writeString(journal.id.toString())
            out.writeLong(journal.calendarId)
            out.writeString(journal.groupId.toString())
            out.writeString(journal.zoneId)
            out.writeInt(journal.nextStep)
            out.writeBoolean(journal.inFlight)
            out.writeInt(journal.steps.size)
            journal.steps.forEach { step ->
                when (step) {
                    is WeeklyActivityStep.Create -> {
                        out.writeByte(1)
                        out.writeForm(step.form)
                    }
                    is WeeklyActivityStep.Update -> {
                        out.writeByte(2)
                        out.writeLong(step.eventId)
                        out.writeForm(step.original)
                        out.writeForm(step.updated)
                    }
                    is WeeklyActivityStep.Truncate -> {
                        out.writeByte(3)
                        out.writeLong(step.eventId)
                        out.writeLong(step.beginMillis)
                        out.writeForm(step.original)
                        out.writeForm(step.truncated)
                    }
                    is WeeklyActivityStep.Delete -> {
                        out.writeByte(4)
                        out.writeLong(step.eventId)
                        out.writeForm(step.original)
                        out.writeBoolean(step.allowExceptions)
                    }
                    is WeeklyActivityStep.Move -> {
                        out.writeByte(5)
                        out.writeLong(step.eventId)
                        out.writeForm(step.original)
                        out.writeForm(step.updated)
                    }
                }
            }
        }
        return Base64.getEncoder().encodeToString(bytes.toByteArray())
    }

    fun decode(encoded: String): ActivityWriteJournal {
        val bytes = Base64.getDecoder().decode(encoded)
        require(bytes.size <= MAX_STRING_BYTES * 4) { "Activity journal is too large" }
        return DataInputStream(ByteArrayInputStream(bytes)).use { input ->
            val version = input.readInt()
            require(version in 1..VERSION) { "Unsupported activity journal" }
            val id = UUID.fromString(input.readString())
            val calendarId = input.readLong()
            val groupId = UUID.fromString(input.readString())
            val zoneId = input.readString()
            val nextStep = input.readInt()
            val inFlight = input.readBoolean()
            val count = input.readInt()
            require(count in 0..MAX_STEPS && nextStep in 0..count)
            val steps = List(count) {
                when (input.readUnsignedByte()) {
                    1 -> WeeklyActivityStep.Create(input.readForm())
                    2 -> WeeklyActivityStep.Update(input.readLong(), input.readForm(), input.readForm())
                    3 -> WeeklyActivityStep.Truncate(input.readLong(), input.readLong(), input.readForm(), input.readForm())
                    4 -> WeeklyActivityStep.Delete(input.readLong(), input.readForm(), if (version >= 2) input.readBoolean() else false)
                    5 -> {
                        require(version >= 3)
                        WeeklyActivityStep.Move(input.readLong(), input.readForm(), input.readForm())
                    }
                    else -> error("Unsupported activity journal step")
                }
            }
            require(input.available() == 0) { "Trailing data in activity journal" }
            ActivityWriteJournal(id, calendarId, groupId, zoneId, steps, nextStep, inFlight)
        }
    }

    private fun DataOutputStream.writeString(value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_STRING_BYTES)
        writeInt(bytes.size)
        write(bytes)
    }

    private fun DataInputStream.readString(): String {
        val size = readInt()
        require(size in 0..MAX_STRING_BYTES)
        val bytes = ByteArray(size)
        readFully(bytes)
        return bytes.toString(Charsets.UTF_8)
    }

    private fun DataOutputStream.writeNullable(value: String?) {
        writeBoolean(value != null)
        if (value != null) writeString(value)
    }

    private fun DataInputStream.readNullable(): String? = if (readBoolean()) readString() else null

    private fun DataOutputStream.writeTime(value: FormTime) {
        writeString(value.dateTime.toString())
        writeNullable(value.offset?.toString())
    }

    private fun DataInputStream.readTime(): FormTime =
        FormTime(LocalDateTime.parse(readString()), readNullable()?.let(UtcOffset::parse))

    private fun DataOutputStream.writeForm(form: EventForm) {
        require(form.weeklySchedules.isEmpty())
        writeBoolean(form.calendarId != null)
        if (form.calendarId != null) writeLong(form.calendarId)
        writeString(form.title)
        writeBoolean(form.isAllDay)
        writeTime(form.start)
        writeTime(form.end)
        writeNullable(form.timezone)
        writeString(form.location)
        writeString(form.description)
        writeInt(form.reminders.size)
        form.reminders.forEach(::writeInt)
        writeString(form.availability.name)
        writeString(form.accessLevel.name)
        writeString(form.status.name)
        writeNullable(form.rrule)
        writeNullable(form.colorKey)
        writeBoolean(form.color != null)
        if (form.color != null) writeInt(form.color)
        writeInt(form.attendees.size)
        form.attendees.forEach {
            writeString(it.email)
            writeString(it.name)
            writeBoolean(it.optional)
        }
    }

    private fun DataInputStream.readForm(): EventForm {
        val calendarId = if (readBoolean()) readLong() else null
        val title = readString()
        val allDay = readBoolean()
        val start = readTime()
        val end = readTime()
        val timezone = readNullable()
        val location = readString()
        val description = readString()
        val reminderCount = readInt().also { require(it in 0..1000) }
        val reminders = List(reminderCount) { readInt() }
        val availability = Availability.valueOf(readString())
        val access = AccessLevel.valueOf(readString())
        val status = EventStatus.valueOf(readString())
        val rrule = readNullable()
        val colorKey = readNullable()
        val color = if (readBoolean()) readInt() else null
        val attendeeCount = readInt().also { require(it in 0..10000) }
        val attendees = List(attendeeCount) { EventAttendee(readString(), readString(), readBoolean()) }
        return EventForm(
            calendarId = calendarId, title = title, isAllDay = allDay,
            start = start, end = end, timezone = timezone, location = location,
            description = description, reminders = reminders, availability = availability,
            accessLevel = access, status = status, rrule = rrule, colorKey = colorKey,
            color = color, attendees = attendees,
        )
    }
}
