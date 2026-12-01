package de.jeanlucmakiola.calendula.ui.common

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.jeanlucmakiola.calendula.R
import de.jeanlucmakiola.floret.components.SnackChip
import de.jeanlucmakiola.floret.components.SnackChipHeight
import de.jeanlucmakiola.floret.components.SnackChipMargin
import de.jeanlucmakiola.floret.locale.currentLocale
import de.jeanlucmakiola.floret.locale.localizedDateFormatter
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale

/** How long the confirmation chip stays up, matching a short snackbar. */
private const val CHIP_MILLIS = 4_000L

/** How long an *undone* move stays up — shorter, since it offers nothing to act on. */
private const val UNDONE_CHIP_MILLIS = 1_600L

/** What the chip currently reads, kept past the outcome it was built from. */
private data class ChipContent(val message: String, val undo: MoveUndo?)

/** The FAB's own band at the bottom end, which the chip must not run into. */
private val FAB_BAND = 88.dp

/**
 * The two surfaces a drag-and-drop reschedule needs on top of the calendar: the
 * recurring-scope prompt, and the confirmation chip carrying Undo. None of the
 * calendar screens sets a `snackbarHost`, so this hosts its own confirmation as
 * a pill on the FAB's band, leaving the calendar visible behind it.
 */
@Composable
fun EventMoveHost(
    viewModel: RescheduleViewModel,
    modifier: Modifier = Modifier,
    actionFailure: String? = null,
    onActionFailureShown: () -> Unit = {},
) {
    val prompt by viewModel.scopePrompt.collectAsStateWithLifecycle()
    val outcome by viewModel.outcome.collectAsStateWithLifecycle()
    val undoTick by viewModel.undoStarted.collectAsStateWithLifecycle()
    val writeInFlight by viewModel.inFlight.collectAsStateWithLifecycle()
    val locale = currentLocale()
    val use24Hour = LocalUse24HourFormat.current

    prompt?.let { pending ->
        val title = stringResource(if (pending.oneOffActivity) R.string.event_edit_multiple_title else if (pending.resize) R.string.event_resize_recurring_title else R.string.event_move_recurring_title)
        val reason = stringResource(R.string.event_move_occurrence_only).takeIf { pending.occurrenceOnly }
        if (pending.isActivity) {
            WeeklyActivityScopeDialog(
                title = title,
                onSelect = { scope, selectedOnly -> viewModel.moveWithScope(scope, selectedOnly) },
                onDismiss = viewModel::cancelScope,
                allowSeries = !pending.occurrenceOnly,
                oneOff = pending.oneOffActivity,
                reason = reason,
            )
        } else {
            RecurringScopeDialog(
                title = title,
                onSelect = { viewModel.moveWithScope(it) },
                onDismiss = viewModel::cancelScope,
                allowSeries = !pending.occurrenceOnly,
                reason = reason,
            )
        }
    }

    val moved = outcome as? MoveOutcome.Moved
    val movedLabel = moved?.let { formatMovedTo(it.startMillis, it.isAllDay, use24Hour, locale) }
    val resizedLabel = moved?.endMillis?.let { end ->
        "$movedLabel–${formatTime(end, use24Hour, locale)}"
    }
    // A failed selection action (#141) shares the chip rather than stacking on it.
    val message = when (outcome) {
        null -> actionFailure
        is MoveOutcome.Moved -> if (resizedLabel != null) {
            stringResource(R.string.event_resize_done, resizedLabel)
        } else {
            stringResource(R.string.event_move_done, movedLabel.orEmpty())
        }
        MoveOutcome.Undone -> stringResource(R.string.event_move_undone)
        MoveOutcome.WriteDenied -> stringResource(R.string.event_move_write_denied)
        MoveOutcome.Gone -> stringResource(R.string.event_move_gone)
        MoveOutcome.Stale -> stringResource(R.string.event_move_stale)
        MoveOutcome.Skipped -> stringResource(R.string.event_move_skipped)
        MoveOutcome.QueueFull -> stringResource(R.string.event_move_queue_full)
        MoveOutcome.BlockedSeriesEnd -> stringResource(R.string.event_move_blocked_series_end)
        MoveOutcome.BlockedCancelledSeries -> stringResource(R.string.event_move_blocked_cancelled_series)
        MoveOutcome.ActivityUnsafe -> stringResource(R.string.weekly_activity_exceptions)
        MoveOutcome.ActivityNeedsReview -> stringResource(R.string.weekly_recovery_title)
        MoveOutcome.Failed -> stringResource(R.string.event_move_failed)
    }

    // Held past the outcome being consumed so the chip has something to draw
    // while it springs back out. Updated in composition rather than from an
    // effect, which would land a frame late and open the chip on stale text.
    val shown = remember { mutableStateOf(ChipContent("", null)) }
    if (message != null && (shown.value.message != message || shown.value.undo != moved?.undo)) {
        shown.value = ChipContent(message, moved?.undo)
    }
    val content = shown.value
    // Restarted by the undo tick and held while a write is in flight: an undo
    // tapped in the last moments of the window leaves the outcome at Moved on
    // purpose, and this timer would otherwise fire mid-undo and close the chip
    // just before the same chip has to say "undone".
    LaunchedEffect(outcome, undoTick, writeInFlight) {
        if (outcome == null || writeInFlight) return@LaunchedEffect
        delay(if (outcome == MoveOutcome.Undone) UNDONE_CHIP_MILLIS else CHIP_MILLIS)
        viewModel.consumeOutcome()
    }
    // A failure waits for the chip to be free, then has its own turn.
    LaunchedEffect(actionFailure, outcome == null) {
        if (actionFailure == null || outcome != null) return@LaunchedEffect
        delay(CHIP_MILLIS)
        onActionFailureShown()
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val chipMaxWidth = maxWidth - FAB_BAND
        // A FAB-height band at the bottom start with the FAB's own margin, so
        // the chip lines up beside the bottom-end FAB.
        Box(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .navigationBarsPadding()
                .padding(start = SnackChipMargin, bottom = SnackChipMargin)
                .height(SnackChipHeight),
            contentAlignment = Alignment.CenterStart,
        ) {
            // The action goes away while a write runs: undo() refuses a second
            // write anyway, so offering it would be a button that does nothing.
            val undo = content.undo?.takeIf { !writeInFlight }
            SnackChip(
                visible = outcome != null || actionFailure != null,
                message = content.message,
                maxWidth = chipMaxWidth,
                actionLabel = stringResource(R.string.event_move_undo).takeIf { undo != null },
                onAction = undo?.let { { viewModel.undo(it) } },
            )
        }
    }
}

/**
 * "Fri, 7 Aug, 09:00" — the day, plus the time for a timed event. All-day events
 * are read back on the UTC calendar day they are anchored to (#65, #82).
 */
private fun formatMovedTo(
    startMillis: Long,
    isAllDay: Boolean,
    use24Hour: Boolean,
    locale: Locale,
): String {
    val zone: ZoneId = if (isAllDay) ZoneOffset.UTC else ZoneId.systemDefault()
    val skeleton = when {
        isAllDay -> "EEEdMMM"
        use24Hour -> "EEEdMMMHm"
        else -> "EEEdMMMhm"
    }
    return localizedDateFormatter(locale, skeleton)
        .format(Instant.ofEpochMilli(startMillis).atZone(zone))
}

/** "10:30" — the end of a resized event, read in the device zone like its start. */
private fun formatTime(millis: Long, use24Hour: Boolean, locale: Locale): String =
    timeOfDayFormatter(use24Hour, locale).format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()))
