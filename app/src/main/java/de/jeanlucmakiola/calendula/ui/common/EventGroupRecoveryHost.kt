package de.jeanlucmakiola.calendula.ui.common

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.jeanlucmakiola.calendula.R
import de.jeanlucmakiola.floret.locale.currentLocale
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Keeps an interrupted group operation visible until the user reviews it. */
@Composable
fun EventGroupRecoveryHost(viewModel: EventGroupEditViewModel) {
    val pending by viewModel.pending.collectAsStateWithLifecycle()
    val journal = pending ?: return
    val formatter = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT).withLocale(currentLocale()).withZone(ZoneId.systemDefault())
    AlertDialog(
        onDismissRequest = {},
        title = { Text(stringResource(R.string.event_group_recovery_title)) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.event_group_recovery_summary, journal.completed, journal.changes.size))
                journal.changes.forEachIndexed { index, change ->
                    val status = when {
                        index < journal.completed -> R.string.weekly_recovery_completed
                        index == journal.completed && journal.inFlight -> R.string.weekly_recovery_uncertain
                        else -> R.string.weekly_recovery_pending
                    }
                    Text(stringResource(R.string.event_group_recovery_item, stringResource(status), change.before.eventId,
                        formatter.format(Instant.ofEpochSecond(change.before.start * 60)), formatter.format(Instant.ofEpochSecond(change.after.start * 60))))
                }
            }
        },
        confirmButton = { TextButton(onClick = viewModel::acknowledgeReviewed) { Text(stringResource(R.string.weekly_recovery_reviewed)) } },
    )
}
