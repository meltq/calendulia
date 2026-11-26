package de.jeanlucmakiola.calendula.domain

/** One occurrence's before and after bounds, retained for group undo and conflict checks. */
data class EventGroupEdit(val before: GroupEventSpan, val after: GroupEventSpan)

/** Validate every selected occurrence before any provider write is attempted. */
fun planEventGroupEdit(before: List<GroupEventSpan>, after: List<GroupEventSpan>): List<EventGroupEdit> {
    require(before.isNotEmpty())
    val originals = before.associateBy { it.instanceId }
    val replacements = after.associateBy { it.instanceId }
    require(originals.size == before.size && replacements.size == after.size && originals.keys == replacements.keys)
    return before.map {
        val replacement = replacements.getValue(it.instanceId)
        require(replacement.eventId == it.eventId)
        EventGroupEdit(it, replacement)
    }
}

/** Reverse a fully applied group edit while preserving occurrence identity. */
fun undoEventGroupEdit(changes: List<EventGroupEdit>): List<EventGroupEdit> = changes.map { EventGroupEdit(it.after, it.before) }
