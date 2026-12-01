package de.jeanlucmakiola.calendula.ui.common

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import de.jeanlucmakiola.calendula.R
import de.jeanlucmakiola.calendula.BuildConfig
import de.jeanlucmakiola.calendula.data.calendar.CalendarRepository
import de.jeanlucmakiola.calendula.data.calendar.NoSuchEventException
import de.jeanlucmakiola.calendula.data.calendar.ActivityGroupUnsafeException
import de.jeanlucmakiola.calendula.data.calendar.ActivityWriteResult
import de.jeanlucmakiola.calendula.data.calendar.ActivityOperationPendingException
import de.jeanlucmakiola.calendula.data.calendar.deleteWeeklyActivity
import de.jeanlucmakiola.calendula.data.ics.IcsExporter
import de.jeanlucmakiola.calendula.domain.EventDetail
import de.jeanlucmakiola.calendula.domain.RecurringWriteScope
import de.jeanlucmakiola.calendula.domain.parseActivityGroupDescription
import de.jeanlucmakiola.calendula.domain.ics.IcsWriter
import de.jeanlucmakiola.calendula.domain.ics.toShareIcsEvent
import de.jeanlucmakiola.floret.android.hasPermission
import de.jeanlucmakiola.floret.components.OptionCard
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock

/**
 * Serialise [detail] to a cache `.ics` and return a shareable content Uri for an
 * `ACTION_SEND`, or null when the write fails. Exported as a one-off (see
 * [toShareIcsEvent]). Blocking — call it off the main thread.
 */
fun IcsExporter.stageEventShare(detail: EventDetail): Uri? = runCatching {
    val ics = IcsWriter().writeCalendar(
        events = listOf(detail.toShareIcsEvent()),
        dtStamp = Clock.System.now(),
    )
    stageShareFile(shareFileName(detail.instance.title), ics)
}.getOrNull()

/** Open the system chooser for a staged `.ics`; false when nothing could take it. */
fun Context.sendEventShare(uri: Uri, chooserTitle: String): Boolean = runCatching {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/calendar"
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    startActivity(Intent.createChooser(send, chooserTitle))
}.isSuccess

/** Delete an event, or as much of its series as [scope] reaches from the occurrence at [beginMillis]. */
suspend fun CalendarRepository.deleteEvent(
    eventId: Long,
    beginMillis: Long,
    scope: RecurringWriteScope,
    selectedScheduleOnly: Boolean = false,
) {
    // A modified occurrence often has no RRULE of its own, so the ordinary
    // confirmation treats it as a standalone event. Removing its exception row
    // would expose the original occurrence again; cancel the occurrence instead.
    if (scope == RecurringWriteScope.AllEvents) {
        val detail = eventDetail(eventId)
        if (detail.isException && detail.rrule.isNullOrBlank() &&
            parseActivityGroupDescription(detail.description.orEmpty()).groupId == null
        ) {
            deleteOccurrence(eventId, beginMillis)
            return
        }
    }
    val activity = deleteWeeklyActivity(eventId, beginMillis, scope, selectedScheduleOnly)
    when (activity) {
        null -> when (scope) {
            RecurringWriteScope.AllEvents -> deleteEvent(eventId)
            RecurringWriteScope.ThisEvent -> deleteOccurrence(eventId, beginMillis)
            RecurringWriteScope.ThisAndFollowing -> deleteEventFromOccurrence(eventId, beginMillis)
        }
        ActivityWriteResult.Complete -> Unit
        ActivityWriteResult.ChangedExternally -> throw ActivityGroupUnsafeException()
        else -> throw ActivityOperationPendingException()
    }
}


/** How a [tryDeleteEvent] ended. */
enum class DeleteOutcome { Deleted, Gone, NeedsPermission, Failed, ActivityUnsafe, ActivityNeedsReview }

/** Whether this install may read the calendar at all. */
fun Context.canReadCalendar(): Boolean =
    hasPermission(Manifest.permission.READ_CALENDAR)

/** Whether this install may write to the calendar; v1.0 installs only hold read access. */
fun Context.canWriteCalendar(): Boolean =
    hasPermission(Manifest.permission.WRITE_CALENDAR)

/** [deleteEvent], with the provider's failures mapped to a [DeleteOutcome]. */
suspend fun CalendarRepository.tryDeleteEvent(
    eventId: Long,
    beginMillis: Long,
    scope: RecurringWriteScope,
    selectedScheduleOnly: Boolean = false,
): DeleteOutcome {
    if (BuildConfig.DEBUG) Log.d("EventActions", "Delete started (scope=$scope)")
    val outcome = try {
        deleteEvent(eventId, beginMillis, scope, selectedScheduleOnly)
        DeleteOutcome.Deleted
    } catch (e: CancellationException) {
        throw e
    } catch (e: SecurityException) {
        DeleteOutcome.NeedsPermission
    } catch (e: NoSuchEventException) {
        DeleteOutcome.Gone
    } catch (e: ActivityGroupUnsafeException) {
        DeleteOutcome.ActivityUnsafe
    } catch (e: ActivityOperationPendingException) {
        DeleteOutcome.ActivityNeedsReview
    } catch (e: Exception) {
        Log.w("EventActions", "Delete failed (scope=$scope, eventId=$eventId)", e)
        DeleteOutcome.Failed
    }
    if (BuildConfig.DEBUG) Log.d("EventActions", "Delete finished (outcome=$outcome)")
    return outcome
}

/**
 * [action], which writes to the calendar, as a handler that asks for
 * `WRITE_CALENDAR` first where the install only holds read access (v1.0
 * installs). A grant continues into [action], also when it returns after a
 * rotation; a refusal runs [onDenied].
 */
@Composable
fun rememberWriteAction(onDenied: () -> Unit = {}, action: () -> Unit): () -> Unit {
    val context = LocalContext.current
    val currentAction by rememberUpdatedState(action)
    val currentDenied by rememberUpdatedState(onDenied)
    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) currentAction() else currentDenied()
    }
    return remember(context, launcher) {
        {
            if (context.canWriteCalendar()) {
                currentAction()
            } else {
                launcher.launch(Manifest.permission.WRITE_CALENDAR)
            }
        }
    }
}

/**
 * Delete confirmation. Recurring events choose between cancelling just the
 * tapped occurrence (default), truncating the series from it onwards, and
 * removing the whole series.
 */
@Composable
fun DeleteEventDialog(
    isRecurring: Boolean,
    onConfirm: (RecurringWriteScope) -> Unit,
    onDismiss: () -> Unit,
    isActivity: Boolean = false,
    isOneOffActivity: Boolean = false,
    onConfirmActivity: ((RecurringWriteScope, Boolean) -> Unit)? = null,
) {
    var scope by rememberSaveable { mutableStateOf(RecurringWriteScope.ThisEvent) }
    var selectedScheduleOnly by rememberSaveable { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringResource(
                    if (isOneOffActivity) R.string.event_delete_multiple_title
                    else if (isRecurring) R.string.event_delete_recurring_title
                    else R.string.event_delete_title,
                ),
            )
        },
        text = {
            if (isRecurring) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
                    OptionCard(
                        label = stringResource(if (isOneOffActivity) R.string.event_multiple_only_this else R.string.event_delete_option_occurrence),
                        onClick = { scope = RecurringWriteScope.ThisEvent; selectedScheduleOnly = false },
                        selected = scope == RecurringWriteScope.ThisEvent,
                    )
                    if (!isOneOffActivity) OptionCard(
                        label = stringResource(if (isActivity) R.string.weekly_activity_following_all else R.string.event_delete_option_following),
                        onClick = { scope = RecurringWriteScope.ThisAndFollowing; selectedScheduleOnly = false },
                        selected = scope == RecurringWriteScope.ThisAndFollowing && !selectedScheduleOnly,
                    )
                    OptionCard(
                        label = stringResource(if (isOneOffActivity) R.string.event_multiple_all else if (isActivity) R.string.weekly_activity_all_all else R.string.event_delete_option_series),
                        onClick = { scope = RecurringWriteScope.AllEvents; selectedScheduleOnly = false },
                        selected = scope == RecurringWriteScope.AllEvents && !selectedScheduleOnly,
                    )
                    if (isActivity && !isOneOffActivity) {
                        OptionCard(
                            label = stringResource(R.string.weekly_activity_following_one),
                            onClick = { scope = RecurringWriteScope.ThisAndFollowing; selectedScheduleOnly = true },
                            selected = scope == RecurringWriteScope.ThisAndFollowing && selectedScheduleOnly,
                        )
                        OptionCard(
                            label = stringResource(R.string.weekly_activity_all_one),
                            onClick = { scope = RecurringWriteScope.AllEvents; selectedScheduleOnly = true },
                            selected = scope == RecurringWriteScope.AllEvents && selectedScheduleOnly,
                        )
                    }
                }
            } else {
                Text(stringResource(R.string.event_delete_body))
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val selected = if (isRecurring) scope else RecurringWriteScope.AllEvents
                    if (isActivity && onConfirmActivity != null) {
                        if (isOneOffActivity && selected == RecurringWriteScope.ThisEvent) onConfirmActivity(RecurringWriteScope.AllEvents, true)
                        else onConfirmActivity(selected, selectedScheduleOnly)
                    }
                    else onConfirm(selected)
                },
            ) {
                Text(
                    text = stringResource(R.string.event_detail_delete),
                    color = MaterialTheme.colorScheme.error,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.dialog_cancel))
            }
        },
    )
}

/** A filesystem-safe `.ics` file name from an event title (or a fallback). */
private fun shareFileName(title: String): String {
    val base = title.trim()
        .replace(Regex("""[^\p{L}\p{Nd} _-]"""), "")
        .replace(' ', '_')
        .take(40)
        .ifBlank { "event" }
    return "$base.ics"
}
