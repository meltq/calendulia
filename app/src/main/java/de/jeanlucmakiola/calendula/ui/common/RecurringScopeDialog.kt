package de.jeanlucmakiola.calendula.ui.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Modifier
import de.jeanlucmakiola.calendula.R
import de.jeanlucmakiola.calendula.domain.RecurringWriteScope
import de.jeanlucmakiola.floret.components.OptionCard

/**
 * How far a write to a recurring event should reach: this occurrence, it and
 * everything after (a series split), or the whole series. Shared by the edit
 * screen's save and a drag-and-drop reschedule; one of the two carve-outs from
 * the full-screen picker rule.
 *
 * [allowOccurrence] drops "only this event" (an exception row can't carry its own
 * rule); [allowSeries] drops the two wider options, for a rule whose days can't
 * be recalculated from one moved occurrence — [reason] then says why.
 */
@Composable
fun RecurringScopeDialog(
    title: String,
    onSelect: (RecurringWriteScope) -> Unit,
    onDismiss: () -> Unit,
    allowOccurrence: Boolean = true,
    allowSeries: Boolean = true,
    reason: String? = null,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (reason != null) {
                    Text(
                        text = reason,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (allowOccurrence) {
                    OptionCard(
                        label = stringResource(R.string.event_delete_option_occurrence),
                        onClick = { onSelect(RecurringWriteScope.ThisEvent) },
                    )
                }
                if (allowSeries) {
                    OptionCard(
                        label = stringResource(R.string.event_delete_option_following),
                        onClick = { onSelect(RecurringWriteScope.ThisAndFollowing) },
                    )
                    OptionCard(
                        label = stringResource(R.string.event_delete_option_series),
                        onClick = { onSelect(RecurringWriteScope.AllEvents) },
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.dialog_cancel)) }
        },
    )
}

/** Scope chooser for an activity comprising multiple recurring series. */
@Composable
fun WeeklyActivityScopeDialog(
    title: String,
    onSelect: (RecurringWriteScope, Boolean) -> Unit,
    onDismiss: () -> Unit,
    allowOccurrence: Boolean = true,
    allowSeries: Boolean = true,
    reason: String? = null,
    allowSelectedSchedule: Boolean = true,
    oneOff: Boolean = false,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
                if (reason != null) Text(reason, style = MaterialTheme.typography.bodyMedium)
                if (allowOccurrence) {
                    OptionCard(
                        label = stringResource(if (oneOff) R.string.event_multiple_only_this else R.string.event_delete_option_occurrence),
                        onClick = { onSelect(RecurringWriteScope.ThisEvent, false) },
                    )
                }
                if (allowSeries) {
                    if (!oneOff) OptionCard(label = stringResource(R.string.weekly_activity_following_all), onClick = { onSelect(RecurringWriteScope.ThisAndFollowing, false) })
                    OptionCard(label = stringResource(if (oneOff) R.string.event_multiple_all else R.string.weekly_activity_all_all), onClick = { onSelect(RecurringWriteScope.AllEvents, false) })
                    if (allowSelectedSchedule && !oneOff) {
                        OptionCard(label = stringResource(R.string.weekly_activity_following_one), onClick = { onSelect(RecurringWriteScope.ThisAndFollowing, true) })
                        OptionCard(label = stringResource(R.string.weekly_activity_all_one), onClick = { onSelect(RecurringWriteScope.AllEvents, true) })
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.dialog_cancel)) } },
    )
}
