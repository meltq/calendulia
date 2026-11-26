package de.jeanlucmakiola.calendula.domain

/** A selected occurrence's editable bounds, expressed in timeline minutes. */
data class GroupEventSpan(val instanceId: Long, val start: Long, val end: Long, val eventId: Long = instanceId) {
    val duration: Long get() = end - start
    init { require(end > start) }
}

enum class GroupResizeEdge { Top, Bottom }

/** Pure layout operations; persistence applies the returned bounds as one action. */
object EventGroupLayout {
    fun move(events: List<GroupEventSpan>, minutes: Long): List<GroupEventSpan> =
        events.map { it.copy(start = Math.addExact(it.start, minutes), end = Math.addExact(it.end, minutes)) }

    fun pack(events: List<GroupEventSpan>): List<GroupEventSpan> {
        val ordered = ordered(events)
        var cursor = ordered.first().start
        return ordered.map { event -> event.copy(start = cursor, end = cursor + event.duration).also { cursor = it.end } }
    }

    fun distributeGaps(events: List<GroupEventSpan>): List<GroupEventSpan> {
        val ordered = sequential(events)
        require(ordered.size >= 2)
        val free = ordered.last().end - ordered.first().start - ordered.sumOf { it.duration }
        val gap = free / (ordered.size - 1)
        val remainder = free % (ordered.size - 1)
        var cursor = ordered.first().start
        return ordered.mapIndexed { index, event ->
            event.copy(start = cursor, end = cursor + event.duration).also {
                cursor = it.end + gap + if (index < remainder) 1 else 0
            }
        }
    }

    /** Positive delta adds event time; gaps remain unchanged and the opposite edge stays fixed. */
    fun resize(events: List<GroupEventSpan>, delta: Long, edge: GroupResizeEdge): List<GroupEventSpan> {
        val ordered = sequential(events)
        val durations = ordered.map { it.duration }.toMutableList()
        require(delta >= ordered.size - durations.sum()) { "Every event must retain at least one minute" }
        var remaining = delta
        val active = durations.indices.toMutableSet()
        while (remaining != 0L) {
            val weight = active.sumOf { ordered[it].duration }
            val denominator = java.math.BigInteger.valueOf(weight)
            val shares = active.associateWith {
                java.math.BigInteger.valueOf(remaining).multiply(java.math.BigInteger.valueOf(ordered[it].duration))
                    .divideAndRemainder(denominator)
            }
            val capped = active.filter {
                val share = shares.getValue(it)
                java.math.BigInteger.valueOf(durations[it] - 1).multiply(denominator)
                    .add(share[0].multiply(denominator)).add(share[1]).signum() < 0
            }
            if (capped.isNotEmpty()) {
                capped.forEach { index -> remaining -= 1 - durations[index]; durations[index] = 1; active.remove(index) }
                continue
            }
            val changes = shares.mapValues { (_, share) -> share[0].longValueExact() }.toMutableMap()
            var leftover = remaining - changes.values.sum()
            val ranked = active.sortedWith(compareByDescending<Int> { shares.getValue(it)[1].abs() }.thenBy { it })
            for (index in ranked) {
                if (leftover == 0L) break
                val step = if (leftover > 0) 1L else -1L
                changes[index] = requireNotNull(changes[index]) + step
                leftover -= step
            }
            changes.forEach { (index, change) -> durations[index] += change }
            remaining = 0
        }
        val gaps = ordered.zipWithNext { a, b -> b.start - a.end }
        var cursor = ordered.first().start + if (edge == GroupResizeEdge.Top) -delta else 0
        return ordered.mapIndexed { index, event ->
            event.copy(start = cursor, end = cursor + durations[index]).also { cursor = it.end + gaps.getOrElse(index) { 0 } }
        }
    }

    private fun ordered(events: List<GroupEventSpan>): List<GroupEventSpan> {
        require(events.isNotEmpty() && events.map { it.instanceId }.distinct().size == events.size)
        return events.sortedWith(compareBy<GroupEventSpan> { it.start }.thenBy { it.end }.thenBy { it.instanceId })
    }

    private fun sequential(events: List<GroupEventSpan>): List<GroupEventSpan> = ordered(events).also {
        require(it.zipWithNext().all { (a, b) -> a.end <= b.start }) { "Pack overlapping events before resizing or distributing gaps" }
    }
}
