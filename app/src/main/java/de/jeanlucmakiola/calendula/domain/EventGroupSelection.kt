package de.jeanlucmakiola.calendula.domain

/** Selection is keyed by occurrence, so two dates of one recurring event remain distinct. */
data class EventGroupSelection private constructor(val events: List<EventInstance>) {
    fun contains(event: EventInstance): Boolean = events.any { it.eventId == event.eventId && it.start == event.start }

    /** Returns null for the last deselection; read-only events cannot join. */
    fun toggle(event: EventInstance, canEdit: Boolean): EventGroupSelection? {
        if (contains(event)) return events.filterNot { it.eventId == event.eventId && it.start == event.start }
            .takeIf { it.isNotEmpty() }?.let(::EventGroupSelection)
        if (!canEdit) return this
        return EventGroupSelection(events + event)
    }

    companion object {
        fun start(event: EventInstance, canEdit: Boolean): EventGroupSelection? =
            if (canEdit) EventGroupSelection(listOf(event)) else null
    }
}
