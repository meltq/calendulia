package de.jeanlucmakiola.calendula.domain

import java.util.UUID
import java.util.Base64
import kotlinx.datetime.LocalDate
import kotlinx.datetime.DayOfWeek

/** A group marker carried in the human-readable description of each series. */
data class ActivityGroupDescription(
    val text: String,
    val groupId: UUID?,
    /** Null for a legacy marker which cannot prove that all members are present. */
    val marker: ActivityGroupMarker? = null,
    /** Original start of a locally detached occurrence, if this is not a master. */
    val originalOccurrenceMillis: Long? = null,
)

/** Identifies a logical activity, one period of it, and an individual series. */
data class ActivityGroupMarker(
    val groupId: UUID,
    val periodId: UUID,
    val memberId: UUID,
    val memberCount: Int,
    /** First date covered by this period, even if no row occurs that day. */
    val startDate: LocalDate,
    /** Exclusive end date of a historical period; null means no end. */
    val endExclusive: LocalDate? = null,
    /** Original activity recurrence, shared by the independently synced members. */
    val recurrence: String? = null,
    /** Encoded default time and weekday overrides shared by this period. */
    val scheduleSpec: String? = null,
    /** Original recurrence anchor when a later period begins after it. */
    val anchorDate: LocalDate? = null,
    val excludedDays: Set<DayOfWeek> = emptySet(),
    /** A logical one-off represented by count-one provider series. */
    val oneOff: Boolean = false,
    /** Exact app-specific RGB color, stored in the synced group marker. */
    val colorHex: String? = null,
) {
    init { require(memberCount in 1..256 && (endExclusive == null || endExclusive > startDate) && (anchorDate == null || anchorDate <= startDate) && (colorHex == null || colorHex.matches(Regex("[0-9A-F]{6}")))) }
}

private const val UUID_PATTERN = "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"

private val activityMarker = Regex(
    "(?:^|\\n)\\[Calendulia group: ($UUID_PATTERN)(?:; period: ($UUID_PATTERN); member: ($UUID_PATTERN); count: ([1-9][0-9]{0,2}); start: (\\d{4}-\\d{2}-\\d{2}); end: (none|\\d{4}-\\d{2}-\\d{2})(?:; recurrence: ([A-Za-z0-9_-]+))?(?:; schedules: ([A-Za-z0-9_-]+))?(?:; anchor: (\\d{4}-\\d{2}-\\d{2}))?(?:; exclude: ([1-7]+))?(?:; occurrence: (-?\\d+))?(?:; oneoff: (1))?(?:; color: ([0-9A-Fa-f]{6}))?)?][ \\t\\r\\n]*\\z",
)

/** Read a marker only at the end, tolerating trailing whitespace added by sync. */
fun parseActivityGroupDescription(description: String): ActivityGroupDescription {
    val match = activityMarker.find(description) ?: return ActivityGroupDescription(description, null)
    val id = try {
        UUID.fromString(match.groupValues[1])
    } catch (_: IllegalArgumentException) {
        return ActivityGroupDescription(description, null)
    }
    val marker = if (match.groupValues[2].isNotEmpty()) {
        if (match.groupValues[4].toInt() > 256) return ActivityGroupDescription(description, null)
        val date = runCatching { LocalDate.parse(match.groupValues[5]) }.getOrNull()
            ?: return ActivityGroupDescription(description, null)
        val end = if (match.groupValues[6] == "none") null else {
            runCatching { LocalDate.parse(match.groupValues[6]) }.getOrNull()
                ?: return ActivityGroupDescription(description, null)
        }
        if (end != null && end <= date) return ActivityGroupDescription(description, null)
        val recurrence = match.groupValues[7].takeIf { it.isNotEmpty() }?.let {
            runCatching { String(Base64.getUrlDecoder().decode(it), Charsets.UTF_8) }.getOrNull()
                ?: return ActivityGroupDescription(description, null)
        }
        if (match.groupValues[12].isNotEmpty() && recurrence != ONE_OFF_ACTIVITY_RULE) return ActivityGroupDescription(description, null)
        val schedules = match.groupValues[8].takeIf { it.isNotEmpty() }?.let {
            runCatching { String(Base64.getUrlDecoder().decode(it), Charsets.UTF_8) }.getOrNull()
                ?: return ActivityGroupDescription(description, null)
        }
        val anchor = match.groupValues[9].takeIf { it.isNotEmpty() }?.let {
            runCatching { LocalDate.parse(it) }.getOrNull() ?: return ActivityGroupDescription(description, null)
        }
        if (anchor != null && anchor > date) return ActivityGroupDescription(description, null)
        val excluded = match.groupValues[10].map { DayOfWeek.entries[it.digitToInt() - 1] }.toSet()
        if (excluded.size != match.groupValues[10].length) return ActivityGroupDescription(description, null)
        ActivityGroupMarker(id, UUID.fromString(match.groupValues[2]), UUID.fromString(match.groupValues[3]), match.groupValues[4].toInt(), date, end, recurrence, schedules, anchor, excluded, match.groupValues[12].isNotEmpty(), match.groupValues[13].takeIf { it.isNotEmpty() }?.uppercase())
    } else {
        null
    }
    val originalOccurrence = match.groupValues[11].takeIf { it.isNotEmpty() }?.toLongOrNull()
    if (match.groupValues[11].isNotEmpty() && originalOccurrence == null) return ActivityGroupDescription(description, null)
    return ActivityGroupDescription(description.substring(0, match.range.first), id, marker, originalOccurrence)
}

/** Append a marker without changing the user's notes. */
fun activityGroupDescription(text: String, groupId: UUID): String =
    if (text.isEmpty()) "[Calendulia group: $groupId]" else "$text\n[Calendulia group: $groupId]"

/** Encode enough identity to detect missing and duplicated series after sync. */
fun activityGroupDescription(text: String, marker: ActivityGroupMarker, originalOccurrenceMillis: Long? = null): String {
    val occurrence = originalOccurrenceMillis?.let { "; occurrence: $it" }.orEmpty()
    val oneOff = if (marker.oneOff) "; oneoff: 1" else ""
    val color = marker.colorHex?.let { "; color: $it" }.orEmpty()
    val recurrence = marker.recurrence?.let { "; recurrence: " + Base64.getUrlEncoder().withoutPadding().encodeToString(it.toByteArray(Charsets.UTF_8)) }.orEmpty()
    val schedules = marker.scheduleSpec?.let { "; schedules: " + Base64.getUrlEncoder().withoutPadding().encodeToString(it.toByteArray(Charsets.UTF_8)) }.orEmpty()
    val anchor = marker.anchorDate?.let { "; anchor: $it" }.orEmpty()
    val excluded = marker.excludedDays.sortedBy { it.ordinal }.joinToString("") { (it.ordinal + 1).toString() }.let { if (it.isEmpty()) "" else "; exclude: $it" }
    val line = "[Calendulia group: ${marker.groupId}; period: ${marker.periodId}; member: ${marker.memberId}; count: ${marker.memberCount}; start: ${marker.startDate}; end: ${marker.endExclusive ?: "none"}$recurrence$schedules$anchor$excluded$occurrence$oneOff$color]"
    return if (text.isEmpty()) line else "$text\n$line"
}

/** Color stored in a verified group marker, as opaque Android ARGB. */
fun activityExactColor(description: String?): Int? = description?.let {
    parseActivityGroupDescription(it).marker?.colorHex?.toLong(16)?.or(0xff000000L)?.toInt()
}
