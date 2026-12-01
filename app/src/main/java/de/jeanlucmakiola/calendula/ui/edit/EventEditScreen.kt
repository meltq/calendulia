package de.jeanlucmakiola.calendula.ui.edit

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.ContactsContract
import android.util.Patterns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Notes
import androidx.compose.material.icons.filled.Add
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import de.jeanlucmakiola.calendula.ui.common.orUnnamed
import de.jeanlucmakiola.floret.components.IconInfoCard
import de.jeanlucmakiola.floret.components.SegmentedChoiceCard
import de.jeanlucmakiola.floret.identity.LocalFloretDarkTheme
import kotlinx.coroutines.launch
import de.jeanlucmakiola.calendula.ui.common.sendEventShare
import de.jeanlucmakiola.calendula.ui.common.canWriteCalendar
import de.jeanlucmakiola.calendula.ui.common.rememberWriteAction
import de.jeanlucmakiola.calendula.ui.common.DeleteEventDialog
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.EventAvailable
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.jeanlucmakiola.calendula.R
import de.jeanlucmakiola.calendula.domain.AccessLevel
import de.jeanlucmakiola.calendula.domain.Availability
import de.jeanlucmakiola.calendula.domain.EventStatus
import de.jeanlucmakiola.calendula.domain.CalendarSource
import de.jeanlucmakiola.calendula.domain.EventAttendee
import de.jeanlucmakiola.calendula.domain.EventColorOption
import de.jeanlucmakiola.calendula.domain.EventForm
import de.jeanlucmakiola.calendula.domain.WeeklyActivitySchedule
import de.jeanlucmakiola.calendula.domain.parseActivityGroupDescription
import de.jeanlucmakiola.calendula.data.calendar.ActivityWriteProgress
import de.jeanlucmakiola.calendula.data.calendar.ActivityWriteStepKind
import de.jeanlucmakiola.calendula.domain.startInstant
import de.jeanlucmakiola.calendula.domain.endInstant
import de.jeanlucmakiola.calendula.domain.resolvedZone
import de.jeanlucmakiola.calendula.domain.isPinnedAwayFrom
import de.jeanlucmakiola.calendula.domain.EventFormField
import de.jeanlucmakiola.calendula.domain.zoneDescriptor
import de.jeanlucmakiola.calendula.domain.timeZoneOptionOf
import de.jeanlucmakiola.calendula.domain.EventFormProblem
import de.jeanlucmakiola.calendula.domain.RecurringWriteScope
import de.jeanlucmakiola.calendula.domain.RecurrenceEnd
import de.jeanlucmakiola.calendula.domain.RecurrenceFreq
import de.jeanlucmakiola.calendula.domain.SimpleRecurrence
import de.jeanlucmakiola.calendula.domain.parseSimpleRecurrence
import de.jeanlucmakiola.calendula.domain.toRRule
import de.jeanlucmakiola.floret.identity.animateContentSizeMotion
import de.jeanlucmakiola.floret.identity.collapseExit
import de.jeanlucmakiola.floret.identity.expandEnter
import de.jeanlucmakiola.floret.identity.predictiveBack
import de.jeanlucmakiola.calendula.data.calendar.CalendarColorPalette
import de.jeanlucmakiola.calendula.ui.common.RecurringScopeDialog
import de.jeanlucmakiola.calendula.ui.common.WeeklyActivityScopeDialog
import de.jeanlucmakiola.calendula.ui.common.CalendarPickerGroups
import de.jeanlucmakiola.calendula.ui.common.CalendarDatePickerDialog
import de.jeanlucmakiola.calendula.ui.common.ColorSwatchRow
import de.jeanlucmakiola.calendula.ui.common.TimeZonePickerDialog
import de.jeanlucmakiola.calendula.ui.common.icuTimeZoneRegion
import de.jeanlucmakiola.calendula.ui.common.LocalSoftenColors
import de.jeanlucmakiola.calendula.ui.common.eventAccent
import de.jeanlucmakiola.calendula.ui.common.eventFill
import de.jeanlucmakiola.floret.components.DialogAmountField
import de.jeanlucmakiola.floret.components.DialogUnitDropdown
import de.jeanlucmakiola.calendula.ui.common.eventFormFieldIcon
import de.jeanlucmakiola.calendula.ui.common.eventFormFieldLabel
import de.jeanlucmakiola.floret.components.FullScreenPicker
import de.jeanlucmakiola.floret.components.GroupedRow
import de.jeanlucmakiola.floret.components.GroupedSurface
import de.jeanlucmakiola.floret.components.InlineTextField
import de.jeanlucmakiola.floret.components.OptionCard
import de.jeanlucmakiola.floret.components.OptionPicker
import de.jeanlucmakiola.floret.components.Position
import de.jeanlucmakiola.floret.components.groupedShape as floretGroupedShape
import de.jeanlucmakiola.floret.components.positionOf
import de.jeanlucmakiola.calendula.ui.common.REMINDER_PRESETS
import de.jeanlucmakiola.calendula.ui.common.TimePickerAlert
import de.jeanlucmakiola.floret.reminders.ReminderUnit
import de.jeanlucmakiola.floret.locale.currentLocale
import de.jeanlucmakiola.calendula.ui.common.LocalUse24HourFormat
import de.jeanlucmakiola.calendula.ui.common.formatTimeOfDay
import de.jeanlucmakiola.calendula.ui.common.timeOfDayFormatter
import de.jeanlucmakiola.calendula.ui.common.withRepeatedHourZone
import de.jeanlucmakiola.calendula.ui.common.reminderLeadTimeLabel
import de.jeanlucmakiola.calendula.ui.common.reminderUnitLabel
import de.jeanlucmakiola.calendula.ui.common.nextOccurrencesText
import de.jeanlucmakiola.calendula.ui.common.recurrenceText
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.toJavaDayOfWeek
import kotlinx.datetime.toJavaLocalDate
import kotlinx.datetime.toJavaLocalTime
import kotlinx.datetime.toLocalDateTime
import kotlin.time.toJavaInstant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle as JavaTextStyle
import java.util.Locale
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * Full-screen event form: create (v1.2, from the FAB's anchor date) and edit
 * (v1.3, [editKey] = eventId + the tapped occurrence's begin/end millis).
 * Save validates and writes via the repository — a dirty recurring event
 * first asks how far the change reaches (this occurrence / this and
 * following / whole series) — then closes. The calendar picker offers only
 * writable calendars; when editing, the calendar is fixed.
 *
 * Leaving with unsaved changes asks to save, discard or keep editing (#178).
 * While editing, the overflow menu offers Duplicate (the form as it stands,
 * handed to [onDuplicate] as a new event), Share and Delete.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EventEditScreen(
    initialDateIso: String?,
    onClose: () -> Unit,
    onSaved: () -> Unit,
    editKey: LongArray? = null,
    initialStartMinutes: Int? = null,
    initialDraft: LongArray? = null,
    initialForm: EventForm? = null,
    initialFormSource: ImportSource = ImportSource.File,
    onManageCalendars: (() -> Unit)? = null,
    onDuplicate: ((EventForm) -> Unit)? = null,
    onDeleted: () -> Unit = onSaved,
    onLoadFailed: () -> Unit = onClose,
    leaveRequested: Boolean = false,
    onLeaveDeclined: () -> Unit = {},
    visible: Boolean = true,
    viewModel: EventEditViewModel = hiltViewModel(),
) {
    // Keyed on every input that decides the form, so a second draft or slot on
    // the same day opens its own form even when the composition is kept alive.
    LaunchedEffect(initialDateIso, editKey, initialForm, initialDraft, initialStartMinutes) {
        when {
            // A prefilled open: a single-event .ics for review, or an external
            // ACTION_INSERT intent. The source drives how reminders are seeded.
            initialForm != null -> viewModel.openImported(initialForm, initialFormSource)
            editKey != null -> viewModel.openForEdit(
                eventId = editKey[0],
                beginMillis = editKey[1],
                endMillis = editKey[2],
            )
            // A block drafted on the timeline (#153): its own start and end.
            initialDraft != null -> viewModel.openDraft(
                start = Instant.fromEpochMilliseconds(initialDraft[0]),
                end = Instant.fromEpochMilliseconds(initialDraft[1]),
            )
            else -> {
                val date = initialDateIso?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
                    ?: Clock.System.now().toLocalDateTime(viewModel.zone.value).date
                viewModel.openNew(date, initialStartMinutes)
            }
        }
    }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val loadFailed by viewModel.loadFailed.collectAsStateWithLifecycle()
    val importReminderPrompt by viewModel.importReminderPrompt.collectAsStateWithLifecycle()

    // The form is intentionally forgotten on every close (cancel or save) so
    // the next open starts clean; it survives rotation because openNew /
    // openForEdit no-op while a form is set.
    val close = {
        viewModel.reset()
        onClose()
    }
    val hasUnsavedChanges by viewModel.hasUnsavedChanges.collectAsStateWithLifecycle()
    var showLeavePrompt by rememberSaveable { mutableStateOf(false) }
    var showDeleteDialog by rememberSaveable { mutableStateOf(false) }
    // A running save or delete can't be called back, so leaving waits for it;
    // its result then closes the form or reports why it didn't.
    val requestClose = {
        when {
            state?.saveState == SaveUiState.Saving -> Unit
            hasUnsavedChanges -> showLeavePrompt = true
            else -> close()
        }
    }
    // Something else wants this form's place, e.g. a second share (#306).
    LaunchedEffect(leaveRequested) {
        if (leaveRequested) requestClose()
    }
    // The event vanished before the form could load it — fall back to the
    // detail screen, which shows its own failure state.
    LaunchedEffect(loadFailed) {
        if (loadFailed) {
            viewModel.reset()
            onLoadFailed()
        }
    }

    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    val scope = rememberCoroutineScope()
    // Save keeps its own launcher: its result calls straight into the ViewModel,
    // so a save waiting on the permission dialog survives a rotation.
    val savePermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) viewModel.save()
    }
    val onSaveClick = {
        if (context.canWriteCalendar()) {
            viewModel.save()
        } else {
            savePermissionLauncher.launch(Manifest.permission.WRITE_CALENDAR)
        }
    }
    val shareFailedMessage = stringResource(R.string.event_share_failed)
    val shareChooserTitle = stringResource(R.string.event_share_chooser_title)
    val onShareClick: () -> Unit = {
        scope.launch {
            val uri = viewModel.shareUri()
            val sent = uri != null && context.sendEventShare(uri, shareChooserTitle)
            if (!sent) snackbarHostState.showSnackbar(shareFailedMessage)
        }
    }
    // The copy opens over this form; a form with nothing to lose steps aside.
    val onDuplicateClick = rememberWriteAction {
        viewModel.duplicateForm()?.let { form ->
            onDuplicate?.invoke(form)
            if (!hasUnsavedChanges) close()
        }
    }
    val onDeleteClick = rememberWriteAction { showDeleteDialog = true }

    val saveFailedMessage = stringResource(R.string.event_edit_save_failed)
    val writeDeniedMessage = stringResource(R.string.event_edit_write_denied)
    val deleteFailedMessage = stringResource(R.string.event_delete_failed)
    val deleteDeniedMessage = stringResource(R.string.event_delete_write_denied)
    LaunchedEffect(state?.saveState) {
        when (state?.saveState) {
            SaveUiState.Saved -> {
                viewModel.reset()
                onSaved()
            }
            SaveUiState.Deleted -> {
                viewModel.reset()
                onDeleted()
            }
            SaveUiState.DeleteFailed -> {
                scope.launch { snackbarHostState.showSnackbar(deleteFailedMessage, duration = SnackbarDuration.Long) }
                viewModel.consumeSaveResult()
            }
            SaveUiState.DeleteDenied -> {
                scope.launch { snackbarHostState.showSnackbar(deleteDeniedMessage, duration = SnackbarDuration.Long) }
                viewModel.consumeSaveResult()
            }
            // A failed save leaves the form looking unchanged, so the snackbar is
            // the only sign anything happened — long rather than the default
            // flash (Codeberg #234: it read as "nothing happens at all").
            SaveUiState.Failed -> {
                scope.launch { snackbarHostState.showSnackbar(saveFailedMessage, duration = SnackbarDuration.Long) }
                viewModel.consumeSaveResult()
            }
            SaveUiState.NeedsPermission -> {
                scope.launch { snackbarHostState.showSnackbar(writeDeniedMessage, duration = SnackbarDuration.Long) }
                viewModel.consumeSaveResult()
            }
            // AwaitingScope/AwaitingConflict/Gone render as dialogs below.
            else -> Unit
        }
    }

    // From the inputs, not the loaded state, so the label never flips mid-load.
    val opensForEdit = initialForm == null && editKey != null

    Scaffold(
        modifier = Modifier.predictiveBack(onBack = requestClose, visible = visible),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                // No title — the form's own headline carries the screen,
                // matching the detail screen's bare top bar.
                title = {},
                navigationIcon = {
                    IconButton(onClick = requestClose) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = stringResource(R.string.event_edit_close),
                        )
                    }
                },
                actions = {
                    if (state?.isEditing == true) {
                        EditActionsMenu(
                            canDelete = state?.isManaged == false,
                            canDuplicate = onDuplicate != null,
                            onDuplicate = onDuplicateClick,
                            onShare = onShareClick,
                            onDelete = onDeleteClick,
                        )
                    }
                    Button(
                        onClick = onSaveClick,
                        enabled = state != null && state?.saveState != SaveUiState.Saving,
                        modifier = Modifier.padding(end = 12.dp),
                    ) {
                        Text(
                            stringResource(
                                if (opensForEdit) R.string.event_edit_save else R.string.event_edit_create,
                            ),
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                ),
            )
        },
    ) { innerPadding ->
        state?.let { s ->
            EventEditContent(
                state = s,
                viewModel = viewModel,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                onManageCalendars = onManageCalendars,
            )
        }
    }

    if (showLeavePrompt) {
        UnsavedChangesDialog(
            onSave = {
                showLeavePrompt = false
                onSaveClick()
            },
            onDiscard = {
                showLeavePrompt = false
                close()
            },
            onDismiss = {
                showLeavePrompt = false
                if (leaveRequested) onLeaveDeclined()
            },
        )
    }

    val recurs = viewModel.editedEventRecurs()
    if (showDeleteDialog && recurs != null) {
        DeleteEventDialog(
            isRecurring = recurs,
            isActivity = state?.isWeeklyActivity == true,
            isOneOffActivity = state?.isOneOffActivity == true,
            onConfirmActivity = { deleteScope, selectedOnly ->
                showDeleteDialog = false
                viewModel.delete(deleteScope, selectedOnly)
            },
            onConfirm = { deleteScope ->
                showDeleteDialog = false
                viewModel.delete(deleteScope)
            },
            onDismiss = { showDeleteDialog = false },
        )
    }

    if (state?.saveState == SaveUiState.AwaitingScope) {
        // A changed rule rules out the single occurrence — an exception row
        // can't carry its own rule.
        if (state?.convertingToActivity == true) {
            AlertDialog(
                onDismissRequest = viewModel::consumeSaveResult,
                title = { Text(stringResource(R.string.event_edit_recurring_title)) },
                text = { Text(stringResource(R.string.weekly_schedule_conversion)) },
                confirmButton = { TextButton(onClick = { viewModel.saveWithScope(RecurringWriteScope.AllEvents) }) { Text(stringResource(R.string.dialog_save)) } },
                dismissButton = { TextButton(onClick = viewModel::consumeSaveResult) { Text(stringResource(R.string.dialog_cancel)) } },
            )
        } else if (state?.isWeeklyActivity == true) {
            WeeklyActivityScopeDialog(
                title = stringResource(if (state?.isOneOffActivity == true) R.string.event_edit_multiple_title else R.string.event_edit_recurring_title),
                oneOff = state?.isOneOffActivity == true,
                allowOccurrence = state?.weeklyScheduleChanged != true && state?.recurrenceChanged != true,
                allowSelectedSchedule = state?.weeklySharedFieldsChanged != true && state?.weeklyOtherSchedulesChanged != true,
                onSelect = { scope, selected -> viewModel.saveWithScope(scope, selected) },
                onDismiss = viewModel::consumeSaveResult,
            )
        } else {
            RecurringScopeDialog(
                title = stringResource(R.string.event_edit_recurring_title),
                onSelect = { viewModel.saveWithScope(it) },
                onDismiss = viewModel::consumeSaveResult,
                allowOccurrence = state?.recurrenceChanged != true,
            )
        }
    }

    (state?.saveState as? SaveUiState.ActivityProblem)?.let { problem ->
        val message = when (problem.issue) {
            ActivityEditIssue.Changed -> R.string.weekly_activity_changed
            ActivityEditIssue.Exceptions -> R.string.weekly_activity_exceptions
            ActivityEditIssue.Unsupported -> R.string.weekly_activity_unsupported
            ActivityEditIssue.RecoveryUnavailable -> R.string.weekly_activity_recovery_unavailable
            ActivityEditIssue.DeleteNeedsReview -> R.string.event_delete_review_needed
        }
        AlertDialog(
            onDismissRequest = viewModel::consumeSaveResult,
            title = { Text(stringResource(R.string.weekly_activity_problem_title)) },
            text = { Text(stringResource(message)) },
            confirmButton = { TextButton(onClick = viewModel::consumeSaveResult) { Text(stringResource(R.string.dialog_ok)) } },
        )
    }


    // The event changed externally (sync) while the form was open (v2.0).
    if (state?.saveState is SaveUiState.AwaitingConflict) {
        SaveConflictDialog(
            onOverwrite = viewModel::saveOverwriting,
            onDiscard = close,
            onDismiss = viewModel::consumeSaveResult,
        )
    }

    // ...or was deleted underneath us — nothing left to save onto. Closing
    // through [onSaved] also pops the detail screen, whose occurrence is gone.
    if (state?.saveState == SaveUiState.Gone) {
        AlertDialog(
            onDismissRequest = {},
            title = { Text(stringResource(R.string.event_edit_gone_title)) },
            text = { Text(stringResource(R.string.event_edit_gone_body)) },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.reset()
                    onSaved()
                }) { Text(stringResource(R.string.dialog_ok)) }
            },
        )
    }

    // A .ics import respects the file's reminders, but offers to swap in the
    // configured default rather than silently deciding for the user (#49).
    importReminderPrompt?.let { prompt ->
        ImportReminderPromptDialog(
            currentReminderCount = prompt.currentReminderCount,
            onApply = viewModel::applyImportedReminderDefault,
            onKeep = viewModel::dismissImportedReminderPrompt,
        )
    }
}

/** Duplicate, Share and Delete for the event being edited, behind an overflow button. */
@Composable
private fun EditActionsMenu(
    canDelete: Boolean,
    canDuplicate: Boolean,
    onDuplicate: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(
                imageVector = Icons.Default.MoreVert,
                contentDescription = stringResource(R.string.event_edit_more_actions),
            )
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            if (canDuplicate) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.event_detail_duplicate)) },
                    leadingIcon = { Icon(Icons.Default.ContentCopy, contentDescription = null) },
                    onClick = {
                        open = false
                        onDuplicate()
                    },
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(R.string.event_detail_share)) },
                leadingIcon = { Icon(Icons.Default.Share, contentDescription = null) },
                onClick = {
                    open = false
                    onShare()
                },
            )
            // Managed special-dates events have no delete, as on the detail screen.
            if (canDelete) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.event_detail_delete)) },
                    leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null) },
                    onClick = {
                        open = false
                        onDelete()
                    },
                )
            }
        }
    }
}

/**
 * Asked when leaving the form with unsaved changes (#178). Dismissing keeps
 * editing; a form with nothing changed closes without asking.
 */
@Composable
private fun UnsavedChangesDialog(
    onSave: () -> Unit,
    onDiscard: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.event_edit_unsaved_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OptionCard(
                    label = stringResource(R.string.event_edit_unsaved_save),
                    onClick = onSave,
                )
                OptionCard(
                    label = stringResource(R.string.event_edit_unsaved_discard),
                    onClick = onDiscard,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.event_edit_unsaved_keep))
            }
        },
    )
}

/**
 * Offer to apply the settings default reminder to an event opened from a `.ics`
 * file. The file's own reminders are kept unless the user accepts. A plain
 * two-choice confirmation, so an [AlertDialog] (not a full-screen picker).
 */
@Composable
private fun ImportReminderPromptDialog(
    currentReminderCount: Int,
    onApply: () -> Unit,
    onKeep: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onKeep,
        title = { Text(stringResource(R.string.import_reminder_prompt_title)) },
        text = {
            Text(
                if (currentReminderCount == 0) {
                    stringResource(R.string.import_reminder_prompt_body_none)
                } else {
                    pluralStringResource(
                        R.plurals.import_reminder_prompt_body_existing,
                        currentReminderCount,
                        currentReminderCount,
                    )
                },
            )
        },
        confirmButton = {
            TextButton(onClick = onApply) {
                Text(stringResource(R.string.import_reminder_prompt_apply))
            }
        },
        dismissButton = {
            TextButton(onClick = onKeep) {
                Text(stringResource(R.string.import_reminder_prompt_keep))
            }
        },
    )
}

/**
 * Overwrite-or-discard choice when the event changed underneath an open
 * form (no locking; detected by re-reading at save time). "Overwrite" still
 * only writes the fields the user edited — external changes to untouched
 * fields survive either way. Cancelling returns to the form.
 */
@Composable
private fun SaveConflictDialog(
    onOverwrite: () -> Unit,
    onDiscard: () -> Unit,
    onDismiss: () -> Unit,
) {
    FullScreenPicker(
        title = stringResource(R.string.event_edit_conflict_title),
        onDismiss = onDismiss,
    ) {
        Text(
            text = stringResource(R.string.event_edit_conflict_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
        )
        GroupedRow(
            title = stringResource(R.string.event_edit_conflict_overwrite),
            summary = stringResource(R.string.event_edit_conflict_overwrite_hint),
            position = positionOf(0, 2),
            onClick = onOverwrite,
        )
        GroupedRow(
            title = stringResource(R.string.event_edit_conflict_discard),
            summary = stringResource(R.string.event_edit_conflict_discard_hint),
            position = positionOf(1, 2),
            onClick = onDiscard,
        )
    }
}

private enum class PickerTarget { StartDate, StartTime, EndDate, EndTime }

/** A picker card's value over its label, with the drop-down arrow when it opens a picker. */
@Composable
private fun PickerCardBody(
    title: String,
    subtitle: String,
    showArrow: Boolean = true,
    extra: @Composable ColumnScope.() -> Unit = {},
) = PickerCardBody(AnnotatedString(title), subtitle, showArrow, extra)

@Composable
private fun PickerCardBody(
    title: AnnotatedString,
    subtitle: String,
    showArrow: Boolean = true,
    extra: @Composable ColumnScope.() -> Unit = {},
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.titleMedium)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            extra()
        }
        if (showArrow) {
            Icon(
                imageVector = Icons.Default.ArrowDropDown,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * Wrapper for an optional form section: fields added via "more fields"
 * spring open with the expressive spatial spec instead of popping in.
 * (Initially-visible sections render without animating.)
 */
@Composable
private fun OptionalFormSection(
    visible: Boolean,
    content: @Composable ColumnScope.() -> Unit,
) {
    AnimatedVisibility(
        visible = visible,
        enter = expandEnter(),
        exit = collapseExit(),
    ) {
        Column(modifier = Modifier.fillMaxWidth(), content = content)
    }
}

/** The one full-screen picker the form has open, if any. */
private enum class EditSheet { Calendar, Reminder, Recurrence, Visibility, Color, Timezone, Field }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EventEditContent(
    state: EventEditUiState,
    viewModel: EventEditViewModel,
    modifier: Modifier = Modifier,
    onManageCalendars: (() -> Unit)? = null,
) {
    val form = state.form
    val locale = currentLocale()
    val deviceZone by viewModel.zone.collectAsStateWithLifecycle()
    val firstDayOfWeek by viewModel.firstDayOfWeek.collectAsStateWithLifecycle()
    val dark = LocalFloretDarkTheme.current
    // The title, date and recurrence are managed by the special-dates sync, so
    // they're locked here; everything else (reminders, location, notes) is the
    // user's to edit.
    val locked = state.isManaged
    var picker by remember { mutableStateOf<PickerTarget?>(null) }
    var sheet by rememberSaveable { mutableStateOf<EditSheet?>(null) }
    var confirmUnlink by remember { mutableStateOf(false) }
    val requestUnlink = rememberWriteAction { confirmUnlink = true }

    if (confirmUnlink) {
        AlertDialog(
            onDismissRequest = { confirmUnlink = false },
            title = { Text(stringResource(R.string.weekly_activity_unlink_title)) },
            text = { Text(stringResource(R.string.weekly_activity_unlink_warning)) },
            confirmButton = {
                TextButton(onClick = { confirmUnlink = false; viewModel.unlinkActivity() }) {
                    Text(stringResource(R.string.weekly_activity_unlink))
                }
            },
            dismissButton = { TextButton(onClick = { confirmUnlink = false }) { Text(stringResource(R.string.dialog_cancel)) } },
        )
    }

    // Pick a guest from contacts: a one-shot system picker returning the chosen
    // email row (email + display name). No READ_CONTACTS — the result Intent
    // grants temporary read access, so Calendula stays no-network/no-permission.
    val context = LocalContext.current
    val pickContact = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            result.data?.data?.let { uri ->
                readContactEmail(context, uri)?.let { (email, name) ->
                    viewModel.addAttendee(email, name)
                }
            }
        }
    }

    // Pick a postal address from contacts: the same one-shot picker, scoped to
    // address rows, dropping the chosen contact's formatted address into the
    // location field. Same no-permission guarantee as the guest picker above.
    val pickContactAddress = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            result.data?.data?.let { uri ->
                readContactAddress(context, uri)?.let { address ->
                    viewModel.setLocation(address)
                }
            }
        }
    }

    val selectedCalendar = state.calendars.firstOrNull { it.id == form.calendarId }
    // The accent ties the form to the detail screen's design language: the
    // bar under the title takes the target calendar's colour.
    val soften = LocalSoftenColors.current
    val accent = selectedCalendar?.let { eventAccent(it.color, dark, soften) }
        ?: MaterialTheme.colorScheme.primary
    val gap = 12.dp

    // Per-event colour applicability for the resolved calendar:
    //  - palette calendars (Google, …) and local calendars always support it;
    //  - synced calendars with no palette only when the user opted in, and even
    //    then the colour may not survive the calendar's next sync (the warning).
    val isLocalCalendar = selectedCalendar?.isLocal == true
    val colorSupported = state.colorPalette.isNotEmpty() || isLocalCalendar ||
        state.allowColorOnUnsupportedCalendars
    val colorSyncRisk = state.colorPalette.isEmpty() && !isLocalCalendar &&
        state.allowColorOnUnsupportedCalendars

    Column(
        modifier = modifier
            // Shrink the scroll viewport by the keyboard instead of letting
            // the window pan — the title stays anchored and the focused
            // field scrolls into view above the IME.
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 40.dp),
    ) {
        TitleSection(
            state = state,
            onTitleChange = viewModel::setTitle,
            accent = accent,
            calendarName = selectedCalendar?.displayName,
        )

        Spacer(Modifier.height(20.dp))

        WhenCard(
            state = state,
            deviceZone = deviceZone,
            locale = locale,
            onAllDayChange = viewModel::setAllDay,
            onPick = { picker = it },
        )

        if (!form.isAllDay && !state.weeklyActivityConflict) {
            Spacer(Modifier.height(gap))
            WeeklyScheduleEditor(
                form, firstDayOfWeek, locale, EventFormProblem.InvalidWeeklySchedule in state.problems,
                isExisting = state.isWeeklyActivity, onChange = viewModel::setWeeklySchedules,
            )
            if (EventFormProblem.UnsupportedScheduleRecurrence in state.problems) {
                Text(stringResource(R.string.weekly_schedule_unsupported_recurrence), color = MaterialTheme.colorScheme.error)
            }
        }

        if (state.weeklyActivityConflict) {
            Spacer(Modifier.height(gap))
            Text(stringResource(R.string.weekly_activity_changed), color = MaterialTheme.colorScheme.error)
            TextButton(onClick = requestUnlink) { Text(stringResource(R.string.weekly_activity_unlink)) }
        }

        Spacer(Modifier.height(gap))

        // Calendar card — tap anywhere to pick the target calendar. Picking a
        // different one while editing *moves* the event (copy+delete on save,
        // since CALENDAR_ID can't be updated in place). Managed special-dates
        // events stay locked: the contact sync owns their calendar.
        CalendarCard(
            calendar = selectedCalendar,
            accent = accent,
            onClick = { sheet = EditSheet.Calendar }
                .takeIf { state.calendars.isNotEmpty() && !state.isManaged && !state.weeklyActivityConflict },
        )

        // Optional sections: which ones render by default is a setting; the
        // rest unfold behind the "more fields" button below.
        OptionalFormSection(visible = EventFormField.Timezone in state.visibleFields) {
            Spacer(Modifier.height(gap))
            TimezoneCard(form = form, locale = locale, onClick = { sheet = EditSheet.Timezone })
        }

        OptionalFormSection(visible = EventFormField.Location in state.visibleFields) {
            Spacer(Modifier.height(gap))
            LocationCard(
                location = form.location,
                onLocationChange = viewModel::setLocation,
                onPickContact = {
                    runCatching {
                        pickContactAddress.launch(
                            Intent(
                                Intent.ACTION_PICK,
                                ContactsContract.CommonDataKinds.StructuredPostal.CONTENT_URI,
                            ),
                        )
                    }
                },
            )
        }

        OptionalFormSection(visible = EventFormField.Description in state.visibleFields) {
            Spacer(Modifier.height(gap))
            IconInfoCard(
                icon = Icons.AutoMirrored.Filled.Notes,
                iconContentDescription = stringResource(R.string.event_detail_description),
                iconAlignment = Alignment.Top,
                iconTopPadding = ((firstLineHeight() - 24.dp) / 2).coerceAtLeast(0.dp),
            ) {
                InlineTextField(
                    value = parseActivityGroupDescription(form.description).text,
                    onValueChange = viewModel::setDescription,
                    placeholder = stringResource(R.string.event_detail_description),
                    singleLine = false,
                    minLines = 3,
                )
            }
        }

        OptionalFormSection(visible = EventFormField.Reminders in state.visibleFields) {
            Spacer(Modifier.height(gap))
            RemindersSection(
                reminders = form.reminders,
                onRemove = viewModel::removeReminder,
                onAdd = { sheet = EditSheet.Reminder },
            )
        }

        OptionalFormSection(visible = EventFormField.Recurrence in state.visibleFields && (form.weeklySchedules.isEmpty() || state.isRecurrenceAwareActivity || !state.isWeeklyActivity)) {
            Spacer(Modifier.height(gap))
            RecurrenceCard(
                state = state,
                locale = locale,
                onClick = if (locked) null else ({ sheet = EditSheet.Recurrence }),
            )
        }

        OptionalFormSection(visible = EventFormField.Availability in state.visibleFields) {
            Spacer(Modifier.height(gap))
            AvailabilityCard(availability = form.availability, onSelect = viewModel::setAvailability)
        }

        OptionalFormSection(visible = EventFormField.Status in state.visibleFields) {
            Spacer(Modifier.height(gap))
            StatusCard(
                status = form.status,
                offerCancelled = state.offerCancelled,
                onSelect = viewModel::setStatus,
            )
        }

        OptionalFormSection(visible = EventFormField.Visibility in state.visibleFields) {
            Spacer(Modifier.height(gap))
            IconInfoCard(
                icon = Icons.Default.Lock,
                iconContentDescription = null,
                onClick = { sheet = EditSheet.Visibility },
            ) {
                PickerCardBody(
                    title = stringResource(accessLevelLabel(form.accessLevel)),
                    subtitle = stringResource(R.string.event_edit_visibility),
                )
            }
        }

        OptionalFormSection(visible = EventFormField.Color in state.visibleFields) {
            Spacer(Modifier.height(gap))
            ColorCard(
                color = form.color,
                calendarColor = selectedCalendar?.color,
                supported = colorSupported,
                syncRisk = colorSyncRisk,
                onClick = { sheet = EditSheet.Color }.takeIf { colorSupported },
            )
        }

        OptionalFormSection(visible = EventFormField.Attendees in state.visibleFields) {
            Spacer(Modifier.height(gap))
            GuestsSection(
                guests = form.attendees,
                isLocalCalendar = isLocalCalendar,
                viewModel = viewModel,
                onPickContact = {
                    runCatching {
                        pickContact.launch(
                            Intent(
                                Intent.ACTION_PICK,
                                ContactsContract.CommonDataKinds.Email.CONTENT_URI,
                            ),
                        )
                    }
                },
            )
        }

        OptionalFormSection(visible = state.hiddenFields.isNotEmpty()) {
            Spacer(Modifier.height(20.dp))
            TextButton(
                onClick = { sheet = EditSheet.Field },
                modifier = Modifier.align(Alignment.CenterHorizontally),
            ) {
                Icon(
                    imageVector = Icons.Default.Add,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.event_edit_more_fields))
            }
        }
    }

    when (picker) {
        PickerTarget.StartDate -> CalendarDatePickerDialog(
            initial = form.start.date,
            onConfirm = { viewModel.setStartDate(it); picker = null },
            onDismiss = { picker = null },
        )
        PickerTarget.EndDate -> CalendarDatePickerDialog(
            initial = form.end.date,
            onConfirm = { viewModel.setEndDate(it); picker = null },
            onDismiss = { picker = null },
        )
        PickerTarget.StartTime -> TimePickerAlert(
            initial = form.start.time,
            onConfirm = { viewModel.setStartTime(it); picker = null },
            onDismiss = { picker = null },
        )
        PickerTarget.EndTime -> TimePickerAlert(
            initial = form.end.time,
            onConfirm = { viewModel.setEndTime(it); picker = null },
            onDismiss = { picker = null },
        )
        null -> Unit
    }

    sheet?.let { open ->
        EditSheetHost(
            sheet = open,
            state = state,
            viewModel = viewModel,
            firstDayOfWeek = firstDayOfWeek,
            colorSyncRisk = colorSyncRisk,
            onManageCalendars = onManageCalendars,
            onClose = { sheet = null },
        )
    }
}

@Composable
private fun WeeklyScheduleEditor(
    form: EventForm,
    firstDay: DayOfWeek,
    locale: Locale,
    invalid: Boolean,
    isExisting: Boolean,
    onChange: (List<WeeklyActivitySchedule>) -> Unit,
) {
    val rows = form.weeklySchedules
    val use24Hour = LocalUse24HourFormat.current
    var picking by remember { mutableStateOf<Pair<Int, Boolean>?>(null) }
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.weekly_schedule_title), modifier = Modifier.weight(1f))
            if (!isExisting) {
                Switch(checked = rows.isNotEmpty(), onCheckedChange = { enabled ->
                    onChange(if (enabled) listOf(WeeklyActivitySchedule(
                        DayOfWeek.entries.toSet(), form.start.time, form.end.time,
                        form.end.date > form.start.date,
                    )) else emptyList())
                })
            }
        }
        if (invalid) Text(stringResource(R.string.weekly_schedule_invalid), color = MaterialTheme.colorScheme.error)
        if (rows.isNotEmpty()) Text(stringResource(R.string.weekly_schedule_multiple_hint), style = MaterialTheme.typography.bodySmall)
        rows.forEachIndexed { index, row ->
            WeekdayToggleRow(
                selected = row.days,
                onToggle = { day ->
                    onChange(rows.mapIndexed { i, value ->
                        value.copy(days = when {
                            i == index && day in value.days -> value.days - day
                            i == index -> value.days + day
                            else -> value.days
                        })
                    })
                },
                locale = locale,
                firstDay = firstDay,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { picking = index to true }) {
                    Text(formatTimeOfDay(row.start.hour, row.start.minute, use24Hour, locale))
                }
                Text("–")
                TextButton(onClick = { picking = index to false }) {
                    Text(formatTimeOfDay(row.end.hour, row.end.minute, use24Hour, locale))
                }
                Spacer(Modifier.weight(1f))
                if (rows.size > 1) {
                    IconButton(onClick = { onChange(rows.filterIndexed { i, _ -> i != index }) }) {
                        Icon(Icons.Default.Delete, contentDescription = stringResource(R.string.weekly_schedule_remove))
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.weekly_schedule_next_day), modifier = Modifier.weight(1f))
                Switch(checked = row.endsNextDay, onCheckedChange = { next ->
                    onChange(rows.mapIndexed { i, value -> if (i == index) value.copy(endsNextDay = next) else value })
                })
            }
        }
        if (rows.isNotEmpty() && rows.size < 32) {
            TextButton(onClick = {
                onChange(rows + WeeklyActivitySchedule(emptySet(), form.start.time, form.end.time))
            }) { Text(stringResource(R.string.weekly_schedule_add)) }
        }
    }
    picking?.let { (index, start) ->
        val row = rows.getOrNull(index)
        if (row != null) TimePickerAlert(
            initial = if (start) row.start else row.end,
            onConfirm = { time ->
                onChange(rows.mapIndexed { i, value ->
                    if (i != index) value else if (start) value.copy(start = time) else value.copy(end = time)
                })
                picking = null
            },
            onDismiss = { picking = null },
        )
    }
}

@Composable
internal fun ActivityRecoveryDialog(
    progress: ActivityWriteProgress,
    retryFailed: Boolean = false,
    onRetry: () -> Unit,
    onReviewLater: () -> Unit,
    onAcknowledge: () -> Unit,
) {
    var confirming by remember { mutableStateOf(false) }
    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text(stringResource(R.string.weekly_recovery_forget_title)) },
            text = { Text(stringResource(R.string.weekly_recovery_forget_warning)) },
            confirmButton = { TextButton(onClick = onAcknowledge) { Text(stringResource(R.string.weekly_recovery_forget)) } },
            dismissButton = { TextButton(onClick = { confirming = false }) { Text(stringResource(R.string.dialog_cancel)) } },
        )
    } else {
        AlertDialog(
            onDismissRequest = onReviewLater,
            title = { Text(stringResource(R.string.weekly_recovery_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Text(stringResource(R.string.weekly_recovery_description, progress.completed, progress.total))
                    if (retryFailed) Text(stringResource(R.string.weekly_recovery_retry_failed), color = MaterialTheme.colorScheme.error)
                    progress.steps.forEachIndexed { index, step ->
                        val status = when {
                            index < progress.completed -> R.string.weekly_recovery_completed
                            index == progress.completed && progress.inFlight -> R.string.weekly_recovery_uncertain
                            else -> R.string.weekly_recovery_pending
                        }
                        val action = when (step.kind) {
                            ActivityWriteStepKind.Create -> R.string.weekly_recovery_create
                            ActivityWriteStepKind.Update -> R.string.weekly_recovery_update
                            ActivityWriteStepKind.Truncate -> R.string.weekly_recovery_truncate
                            ActivityWriteStepKind.Delete -> R.string.weekly_recovery_delete
                            ActivityWriteStepKind.Move -> R.string.weekly_recovery_move
                        }
                        Text(stringResource(R.string.weekly_recovery_step, stringResource(status), stringResource(action), step.start))
                    }
                    TextButton(onClick = { confirming = true }) { Text(stringResource(R.string.weekly_recovery_reviewed)) }
                }
            },
            confirmButton = { TextButton(onClick = onRetry) { Text(stringResource(R.string.weekly_recovery_retry)) } },
            dismissButton = { TextButton(onClick = onReviewLater) { Text(stringResource(R.string.weekly_recovery_later)) } },
        )
    }
}

/**
 * The borderless title over the accent bar, mirroring the detail screen's title
 * instead of a boxed Material text field. Locked events say which calendar owns
 * them.
 */
@Composable
private fun TitleSection(
    state: EventEditUiState,
    onTitleChange: (String) -> Unit,
    accent: Color,
    calendarName: String?,
) {
    val form = state.form
    // Issue #10: on a fresh create form (setting on, nothing typed yet) focus the
    // title and raise the keyboard so the user can type straight away. Keyed on
    // Unit so it runs once per open — not on every keystroke — and guarded so
    // editing or an imported/prefilled form never grabs focus.
    val titleFocusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        if (state.autofocusTitle && !state.isEditing && form.title.isBlank()) {
            runCatching { titleFocusRequester.requestFocus() }
        }
    }
    // Multi-line so long titles wrap instead of scrolling off one line (#33);
    // newlines are stripped in setTitle, so this stays a single logical line —
    // the Enter key just has no effect.
    InlineTextField(
        value = form.title,
        onValueChange = onTitleChange,
        placeholder = stringResource(R.string.event_edit_title_hint),
        textStyle = MaterialTheme.typography.headlineMedium
            .copy(fontWeight = FontWeight.SemiBold),
        singleLine = false,
        enabled = !state.isManaged,
        modifier = Modifier
            .fillMaxWidth()
            // Ease the height change as the title wraps to another line
            // instead of letting the accent bar + cards below jump.
            .animateContentSizeMotion()
            .padding(vertical = 4.dp)
            .focusRequester(titleFocusRequester),
    )
    FieldLengthCounter(
        length = form.title.length,
        max = MAX_SINGLE_LINE_FIELD,
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(10.dp))
    Box(
        modifier = Modifier
            .width(48.dp)
            .height(3.dp)
            .background(accent, RoundedCornerShape(2.dp)),
    )
    if (state.isManaged) {
        Spacer(Modifier.height(10.dp))
        Text(
            text = stringResource(
                R.string.event_edit_managed_hint,
                calendarName?.orUnnamed().orEmpty(),
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * "When" card: the icon centres on the all-day row (header); the start/end rows
 * continue below in the same text column.
 */
@Composable
private fun WhenCard(
    state: EventEditUiState,
    deviceZone: TimeZone,
    locale: Locale,
    onAllDayChange: (Boolean) -> Unit,
    onPick: (PickerTarget) -> Unit,
) {
    val form = state.form
    val locked = state.isManaged
    IconInfoCard(
        icon = Icons.Default.Schedule,
        iconContentDescription = null,
        header = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = stringResource(R.string.event_detail_all_day),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                Switch(
                    checked = form.isAllDay,
                    onCheckedChange = onAllDayChange,
                    enabled = !locked && form.weeklySchedules.isEmpty(),
                )
            }
        },
    ) {
        Spacer(Modifier.height(4.dp))
        val formZone = remember(form.timezone, deviceZone) { form.resolvedZone(deviceZone) }
        val startAt = remember(form.start, formZone) { form.startInstant(formZone) }
        val endAt = remember(form.end, formZone) { form.endInstant(formZone) }
        ScheduleRow(
            label = stringResource(R.string.event_edit_starts),
            dateTime = form.start.dateTime,
            instant = startAt,
            zone = formZone,
            isAllDay = form.isAllDay,
            locale = locale,
            onDateClick = { onPick(PickerTarget.StartDate) },
            onTimeClick = { onPick(PickerTarget.StartTime) },
            enabled = !locked,
        )
        ScheduleRow(
            label = stringResource(R.string.event_edit_ends),
            dateTime = form.end.dateTime,
            instant = endAt,
            zone = formZone,
            isAllDay = form.isAllDay,
            locale = locale,
            onDateClick = { onPick(PickerTarget.EndDate) },
            onTimeClick = { onPick(PickerTarget.EndTime) },
            isError = EventFormProblem.EndBeforeStart in state.problems,
            enabled = !locked,
        )
        if (EventFormProblem.EndBeforeStart in state.problems) {
            Spacer(Modifier.height(2.dp))
            Text(
                text = stringResource(R.string.event_edit_error_end_before_start),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        // A pinned event's local equivalent, shown only when pinned elsewhere.
        val pinnedAway = remember(form.timezone, form.isAllDay, deviceZone) {
            form.isPinnedAwayFrom(deviceZone)
        }
        if (pinnedAway) {
            Spacer(Modifier.height(2.dp))
            Text(
                text = stringResource(
                    R.string.event_edit_timezone_local_time,
                    formatTimeRange(startAt, endAt, deviceZone, locale),
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun CalendarCard(calendar: CalendarSource?, accent: Color, onClick: (() -> Unit)?) {
    IconInfoCard(
        icon = Icons.Default.CalendarMonth,
        iconContentDescription = stringResource(R.string.event_detail_calendar),
        iconTint = accent,
        onClick = onClick,
    ) {
        Text(
            text = calendar?.displayName
                ?.orUnnamed()
                ?: stringResource(R.string.event_edit_error_no_calendar),
            style = MaterialTheme.typography.titleMedium,
            color = if (calendar == null) {
                MaterialTheme.colorScheme.error
            } else {
                Color.Unspecified
            },
        )
        calendar?.accountName?.takeIf { it.isNotBlank() }?.let { account ->
            Text(
                text = account,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun TimezoneCard(form: EventForm, locale: Locale, onClick: () -> Unit) {
    IconInfoCard(
        icon = Icons.Default.Public,
        iconContentDescription = null,
        onClick = onClick,
    ) {
        // Resolved at the event's own start, not at "now": the
        // abbreviation and offset shown ("CEST · GMT+02:00") must be
        // the ones that apply when the event actually happens.
        val pinned = remember(form.timezone, form.start, locale) {
            form.timezone
                ?.let { id -> runCatching { id to TimeZone.of(id) }.getOrNull() }
                ?.let { (id, zone) ->
                    timeZoneOptionOf(
                        id,
                        locale,
                        at = form.startInstant(zone).toJavaInstant(),
                        regionOf = ::icuTimeZoneRegion,
                    )
                }
        }
        PickerCardBody(
            title = pinned?.label ?: stringResource(R.string.event_edit_timezone_device),
            subtitle = pinned?.let { zoneDescriptor(it) }
                ?: stringResource(R.string.event_edit_timezone_device_summary),
        )
    }
}

@Composable
private fun LocationCard(
    location: String,
    onLocationChange: (String) -> Unit,
    onPickContact: () -> Unit,
) {
    IconInfoCard(
        icon = Icons.Default.Place,
        iconContentDescription = stringResource(R.string.event_detail_location),
        iconAlignment = Alignment.Top,
        iconTopPadding = ((firstLineHeight() - 24.dp) / 2).coerceAtLeast(0.dp),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Column(modifier = Modifier.weight(1f)) {
                InlineTextField(
                    value = location,
                    onValueChange = onLocationChange,
                    placeholder = stringResource(R.string.event_detail_location),
                    // A location is as often a meeting URL as an address,
                    // and "Zoom.us/j/123" reads wrong (#146).
                    capitalization = KeyboardCapitalization.None,
                    // Multi-line so a long address or meeting URL wraps and
                    // the card grows instead of scrolling off one line
                    // (#273). The field holds no newlines of its own, so
                    // the IME's action key closes the keyboard rather than
                    // inserting a break setLocation would only fold away.
                    singleLine = false,
                    imeAction = ImeAction.Done,
                    modifier = Modifier
                        .fillMaxWidth()
                        .animateContentSizeMotion()
                        .padding(vertical = 4.dp),
                )
                FieldLengthCounter(
                    length = location.length,
                    max = MAX_SINGLE_LINE_FIELD,
                )
            }
            // The box is exactly one text line tall, so the button
            // centres on the first line without making a single-line
            // card taller than its text; requiredSize keeps the
            // button's own 40dp ripple.
            Box(
                modifier = Modifier.height(firstLineHeight()),
                contentAlignment = Alignment.Center,
            ) {
                IconButton(
                    onClick = onPickContact,
                    modifier = Modifier.requiredSize(40.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.Contacts,
                        contentDescription = stringResource(
                            R.string.event_edit_location_from_contacts,
                        ),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
        }
    }
}

/**
 * A grouped list like guests: each reminder is its own tonal card with
 * connected corners, the last row being "Add reminder".
 */
@Composable
private fun RemindersSection(reminders: List<Int>, onRemove: (Int) -> Unit, onAdd: () -> Unit) {
    val rows = reminders.size + 1
    reminders.forEachIndexed { index, minutes ->
        GroupedItemCard(
            position = positionOf(index, rows),
            icon = Icons.Default.Notifications,
            title = reminderLeadTimeLabel(minutes),
            removeContentDescription = stringResource(R.string.event_edit_remove_reminder),
            onRemove = { onRemove(minutes) },
        )
    }
    AddActionCard(
        label = stringResource(R.string.event_edit_add_reminder),
        position = positionOf(reminders.size, rows),
        onClick = onAdd,
    )
}

@Composable
private fun RecurrenceCard(state: EventEditUiState, locale: Locale, onClick: (() -> Unit)?) {
    IconInfoCard(
        icon = Icons.Default.Repeat,
        iconContentDescription = null,
        onClick = onClick,
    ) {
        PickerCardBody(
            title = state.form.rrule?.let { recurrenceText(it, locale) }
                ?: AnnotatedString(stringResource(R.string.event_edit_recurrence_none)),
            subtitle = stringResource(R.string.event_detail_recurrence),
        )
        if (EventFormProblem.RecurrenceEndsBeforeStart in state.problems) {
            Spacer(Modifier.height(2.dp))
            Text(
                text = stringResource(R.string.event_edit_error_recurrence_ends_before_start),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

@Composable
private fun AvailabilityCard(availability: Availability, onSelect: (Availability) -> Unit) {
    SegmentedChoiceCard(
        icon = Icons.Default.EventAvailable,
        title = stringResource(R.string.event_edit_availability),
        options = listOf(
            Availability.Busy to stringResource(R.string.event_availability_busy),
            Availability.Free to stringResource(R.string.event_availability_free),
        ),
        selected = availability,
        onSelect = onSelect,
    )
}

@Composable
private fun StatusCard(status: EventStatus, offerCancelled: Boolean, onSelect: (EventStatus) -> Unit) {
    SegmentedChoiceCard(
        icon = eventFormFieldIcon(EventFormField.Status),
        title = stringResource(R.string.event_edit_status),
        options = listOfNotNull(
            EventStatus.Confirmed to stringResource(R.string.event_status_confirmed),
            EventStatus.Tentative to stringResource(R.string.event_status_tentative),
            (EventStatus.Cancelled to stringResource(R.string.event_status_cancelled)).takeIf { offerCancelled },
        ),
        selected = status,
        onSelect = onSelect,
    )
}

/**
 * The swatch the event will paint with: its own [color], else the calendar's.
 * The Palette icon takes that colour as a preview.
 */
@Composable
private fun ColorCard(
    color: Int?,
    calendarColor: Int?,
    supported: Boolean,
    syncRisk: Boolean,
    onClick: (() -> Unit)?,
) {
    val swatch = color ?: calendarColor
    IconInfoCard(
        icon = Icons.Default.Palette,
        iconContentDescription = stringResource(R.string.event_edit_color),
        iconTint = if (supported && swatch != null) {
            eventFill(swatch, LocalFloretDarkTheme.current, LocalSoftenColors.current)
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        onClick = onClick,
    ) {
        PickerCardBody(
            title = stringResource(
                when {
                    !supported -> R.string.event_edit_color_unsupported
                    color != null -> R.string.event_edit_color_custom
                    else -> R.string.event_edit_color_default
                },
            ),
            subtitle = stringResource(
                if (supported) R.string.event_edit_color else R.string.event_edit_color_unsupported_hint,
            ),
            showArrow = supported,
        ) {
            if (syncRisk) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = stringResource(R.string.event_edit_color_sync_warning),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * Guests are an inline grouped list: each is a tonal card with a role toggle +
 * remove, and the trailing card is an inline email field — type an address,
 * press Done, it commits. Below sits an honest note — Calendula never sends
 * invitations, so whether a guest is notified is the calendar backend's call.
 */
@Composable
private fun GuestsSection(
    guests: List<EventAttendee>,
    isLocalCalendar: Boolean,
    viewModel: EventEditViewModel,
    onPickContact: () -> Unit,
) {
    val rows = guests.size + 1
    guests.forEachIndexed { index, attendee ->
        GuestCard(
            attendee = attendee,
            position = positionOf(index, rows),
            onToggleOptional = { viewModel.setAttendeeOptional(attendee, it) },
            onRemove = { viewModel.removeAttendee(attendee) },
        )
    }
    AddGuestInlineCard(
        position = positionOf(guests.size, rows),
        onAdd = { viewModel.addAttendee(it) },
        onPickContact = onPickContact,
    )
    Spacer(Modifier.height(8.dp))
    Text(
        text = stringResource(
            if (isLocalCalendar) {
                R.string.event_edit_attendees_note_local
            } else {
                R.string.event_edit_attendees_note_synced
            },
        ),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 4.dp),
    )
}

/** The open [sheet]; each one closes itself through [onClose] once it has applied its pick. */
@Composable
private fun EditSheetHost(
    sheet: EditSheet,
    state: EventEditUiState,
    viewModel: EventEditViewModel,
    firstDayOfWeek: DayOfWeek,
    colorSyncRisk: Boolean,
    onManageCalendars: (() -> Unit)?,
    onClose: () -> Unit,
) {
    val form = state.form
    // Read in the form's own window, not the picker's: the focused field lives
    // there, so this is the controller that can put its keyboard away.
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    when (sheet) {
        EditSheet.Calendar -> {
            // A full-screen picker is a change of place, so the keyboard shouldn't
            // follow it. The field keeps its text; only focus and the IME go.
            LaunchedEffect(Unit) {
                focusManager.clearFocus(force = true)
                keyboardController?.hide()
            }
            CalendarPicker(
                calendars = state.calendars,
                selectedId = form.calendarId,
                onSelect = {
                    viewModel.setCalendar(it)
                    onClose()
                },
                // Close the picker first: it is a Compose Dialog in its own window,
                // always above the activity's content, so the manager would
                // otherwise open behind it and the tap would look dead.
                onManageCalendars = onManageCalendars?.let { openManager ->
                    {
                        onClose()
                        openManager()
                    }
                },
                onDismiss = onClose,
            )
        }
        EditSheet.Reminder -> ReminderPickerDialog(
            alreadyChosen = form.reminders,
            onSelect = { minutes ->
                viewModel.addReminder(minutes)
                onClose()
            },
            onDismiss = onClose,
        )
        EditSheet.Recurrence -> RecurrencePickerDialog(
            current = form.rrule,
            startDate = form.start.date,
            firstDayOfWeek = firstDayOfWeek,
            onSelect = { rrule ->
                viewModel.setRecurrence(rrule)
                onClose()
            },
            onDismiss = onClose,
        )
        EditSheet.Visibility -> VisibilityPickerDialog(
            selected = form.accessLevel,
            onSelect = { level ->
                viewModel.setAccessLevel(level)
                onClose()
            },
            onDismiss = onClose,
        )
        EditSheet.Timezone -> TimeZonePickerDialog(
            selected = form.timezone,
            deviceZoneId = ZoneId.systemDefault().id,
            recents = state.recentTimeZones,
            onSelect = viewModel::setTimezone,
            onDismiss = onClose,
        )
        EditSheet.Color -> ColorPickerDialog(
            palette = state.colorPalette,
            selected = form.color,
            hasExplicitColor = form.color != null,
            syncWarning = colorSyncRisk,
            onPickKey = { key, argb ->
                viewModel.setColorKey(key, argb)
                onClose()
            },
            onPickRaw = { argb ->
                viewModel.setColorRaw(argb)
                onClose()
            },
            onClear = {
                viewModel.clearColor()
                onClose()
            },
            onDismiss = onClose,
        )
        EditSheet.Field -> FieldPickerDialog(
            hiddenFields = state.hiddenFields,
            onSelect = { field ->
                viewModel.revealField(field)
                onClose()
            },
            onDismiss = onClose,
        )
    }
}

/** Picks one hidden optional section to add to the form. */
@Composable
private fun FieldPickerDialog(
    hiddenFields: List<EventFormField>,
    onSelect: (EventFormField) -> Unit,
    onDismiss: () -> Unit,
) {
    FullScreenPicker(
        title = stringResource(R.string.event_edit_more_fields),
        onDismiss = onDismiss,
    ) {
        hiddenFields.forEachIndexed { index, field ->
            GroupedRow(
                title = stringResource(eventFormFieldLabel(field)),
                position = positionOf(index, hiddenFields.size),
                leading = { Icon(imageVector = eventFormFieldIcon(field), contentDescription = null) },
                onClick = { onSelect(field) },
            )
        }
    }
}

/**
 * Reminder picker, two steps: the common lead times as a tappable list
 * (one tap adds and closes), with "Custom" at the bottom switching to an
 * amount-plus-unit editor — only that step needs an Add button.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReminderPickerDialog(
    alreadyChosen: List<Int>,
    onSelect: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    var customMode by rememberSaveable { mutableStateOf(false) }
    var amountText by rememberSaveable { mutableStateOf("") }
    var unit by rememberSaveable { mutableStateOf(ReminderUnit.Minutes) }
    val customMinutes = amountText.toIntOrNull()
        ?.takeIf { it in 1..999 }
        ?.let { it * unit.minutesFactor }

    FullScreenPicker(
        title = stringResource(R.string.event_edit_add_reminder),
        onDismiss = onDismiss,
        actions = {
            // The quick-pick list adds on tap; only the custom step needs Add.
            if (customMode) {
                TextButton(
                    enabled = customMinutes != null && customMinutes !in alreadyChosen,
                    onClick = { customMinutes?.let(onSelect) },
                ) { Text(stringResource(R.string.event_edit_add)) }
            }
        },
    ) {
        if (!customMode) {
            val presets = REMINDER_PRESETS.filterNot { it in alreadyChosen }
            val rowCount = presets.size + 1
            presets.forEachIndexed { index, minutes ->
                GroupedRow(
                    title = reminderLeadTimeLabel(minutes),
                    position = positionOf(index, rowCount),
                    onClick = { onSelect(minutes) },
                )
            }
            GroupedRow(
                title = stringResource(R.string.event_edit_reminder_custom),
                position = positionOf(rowCount - 1, rowCount),
                onClick = { customMode = true },
            )
        } else {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            ) {
                DialogAmountField(
                    value = amountText,
                    onValueChange = { amountText = it },
                    placeholder = "10",
                )
                Spacer(Modifier.width(12.dp))
                DialogUnitDropdown(
                    label = stringResource(reminderUnitLabel(unit)),
                    entries = ReminderUnit.entries.map { stringResource(reminderUnitLabel(it)) },
                    onPick = { unit = ReminderUnit.entries[it] },
                )
            }
        }
    }
}

/** How a custom recurrence ends; mirrors [RecurrenceEnd] in saveable form. */
private enum class RecurrenceEndMode { Never, Until, Count }

/**
 * Recurrence picker, two steps like the reminder picker: the plain
 * frequencies as a tappable list (one tap applies and closes), with "Custom"
 * switching to an interval-plus-unit editor, weekday toggles (weekly only)
 * and an end condition — only that step needs an OK button. A rule the
 * simple shape can't express (ordinal BYDAY etc.) stays untouched unless the
 * user picks something here.
 *
 * Both steps show the rule as *dates* as well as words: every preset row
 * carries the next few occurrences it would produce from [startDate], and the
 * custom step repeats that under its live read-out.
 */
@Composable
private fun RecurrencePickerDialog(
    current: String?,
    startDate: LocalDate,
    firstDayOfWeek: DayOfWeek,
    onSelect: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    val startDay = startDate.dayOfWeek
    val parsed = remember(current) { current?.let(::parseSimpleRecurrence) }
    val isPlainPreset = parsed != null && parsed.interval == 1 &&
        parsed.end == RecurrenceEnd.Never && parsed.byDays.isEmpty()
    var customMode by rememberSaveable { mutableStateOf(false) }
    var intervalText by rememberSaveable { mutableStateOf((parsed?.interval ?: 1).toString()) }
    var freq by rememberSaveable { mutableStateOf(parsed?.freq ?: RecurrenceFreq.Weekly) }
    // The event's start weekday stands in until the user picks days herself.
    var daysMask by rememberSaveable {
        mutableStateOf(
            (parsed?.byDays?.takeIf { it.isNotEmpty() } ?: setOf(startDay)).toMask(),
        )
    }
    var endMode by rememberSaveable {
        mutableStateOf(
            when (parsed?.end) {
                is RecurrenceEnd.Until -> RecurrenceEndMode.Until
                is RecurrenceEnd.Count -> RecurrenceEndMode.Count
                else -> RecurrenceEndMode.Never
            },
        )
    }
    var untilIso by rememberSaveable {
        mutableStateOf((parsed?.end as? RecurrenceEnd.Until)?.date?.toString())
    }
    var countText by rememberSaveable {
        mutableStateOf(((parsed?.end as? RecurrenceEnd.Count)?.times ?: 10).toString())
    }
    var showUntilPicker by rememberSaveable { mutableStateOf(false) }

    val locale = currentLocale()
    val untilDate = untilIso?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
    // remember() must not sit behind the ?. — a slot that appears and disappears
    // as a date is picked breaks Compose's positional memoisation. Format
    // unconditionally and let the null fall through to a null summary.
    val untilSummary = remember(untilDate, locale) {
        untilDate?.let {
            DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
                .withLocale(locale).format(it.toJavaLocalDate())
        }
    }
    // A blank amount field shows its placeholder ("1" / "10") greyed out, so read
    // blank as that default rather than as an error — otherwise simply clearing
    // the field silently greys out OK. Only a real out-of-range value (0) is
    // invalid, and that's the one case the read-out below reports.
    val interval = if (intervalText.isBlank()) 1 else intervalText.toIntOrNull()?.takeIf { it in 1..999 }
    val count = if (countText.isBlank()) 10 else countText.toIntOrNull()?.takeIf { it in 1..999 }
    val customEnd: RecurrenceEnd? = when (endMode) {
        RecurrenceEndMode.Never -> RecurrenceEnd.Never
        RecurrenceEndMode.Until -> untilDate?.let { RecurrenceEnd.Until(it) }
        RecurrenceEndMode.Count -> count?.let { RecurrenceEnd.Count(it) }
    }
    // Kept as the rule object, not just its RRULE text: the read-out and the
    // date list must describe the one thing OK would save.
    val customRule: SimpleRecurrence? = if (interval != null && customEnd != null) {
        SimpleRecurrence(
            freq = freq,
            interval = interval,
            end = customEnd,
            byDays = if (freq == RecurrenceFreq.Weekly) daysMask.toDaySet() else emptySet(),
        )
    } else {
        null
    }
    val customResult: String? = customRule?.toRRule()

    FullScreenPicker(
        title = stringResource(R.string.event_detail_recurrence),
        onDismiss = onDismiss,
        actions = {
            // The preset list applies on tap; only the custom step needs OK.
            if (customMode) {
                TextButton(
                    enabled = customResult != null,
                    onClick = { customResult?.let(onSelect) },
                ) { Text(stringResource(R.string.dialog_ok)) }
            }
        },
    ) {
        if (!customMode) {
            val rowCount = RecurrenceFreq.entries.size + 2
            GroupedRow(
                title = stringResource(R.string.event_edit_recurrence_none),
                position = positionOf(0, rowCount),
                checked = current == null,
                onClick = { onSelect(null) },
            )
            RecurrenceFreq.entries.forEachIndexed { index, entry ->
                GroupedRow(
                    title = stringResource(recurrencePresetLabel(entry)),
                    summary = nextOccurrencesText(SimpleRecurrence(entry), startDate, locale),
                    position = positionOf(index + 1, rowCount),
                    checked = isPlainPreset && parsed?.freq == entry,
                    onClick = { onSelect(SimpleRecurrence(entry).toRRule()) },
                )
            }
            GroupedRow(
                title = stringResource(R.string.event_edit_recurrence_custom),
                position = positionOf(rowCount - 1, rowCount),
                checked = current != null && !isPlainPreset,
                onClick = { customMode = true },
            )
        } else {
            // Section gaps live on each block (not a parent spacedBy) so the
            // weekday card's gap collapses *with* it under AnimatedVisibility —
            // a parent arrangement would leave a residual gap that snaps shut.
            Column(modifier = Modifier.fillMaxWidth()) {
                // A live, human-readable read-out of the rule being built, so the
                // effect of the controls below is never a guess. It renders
                // *[customResult] itself* — the exact string OK would save — so it
                // can never describe a different rule than the one that lands. When
                // the form can't produce a rule, it says why instead of falling
                // back to defaults and quietly disagreeing with the controls.
                // minLines reserves the second line up front: without it the whole
                // stack below shifts a line as the phrase grows with each weekday.
                Text(
                    text = customResult?.let { recurrenceText(it, locale) }
                        ?: AnnotatedString(
                            stringResource(R.string.event_edit_recurrence_incomplete),
                        ),
                    style = MaterialTheme.typography.titleMedium,
                    color = if (customResult != null) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.error
                    },
                    minLines = 2,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                )

                // Rendered even while incomplete (as an empty line), so the
                // controls below don't shift as it comes and goes.
                Text(
                    text = customRule?.let { nextOccurrencesText(it, startDate, locale) }.orEmpty(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                )

                // How often: an interval amount plus a frequency segmented row —
                // all four units on show, no unit hidden behind a dropdown.
                GroupedSurface(
                    position = Position.Alone,
                    modifier = Modifier
                        .padding(top = 16.dp)
                        .padding(horizontal = 16.dp),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = stringResource(R.string.event_edit_recurrence_every),
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Spacer(Modifier.width(12.dp))
                            DialogAmountField(
                                value = intervalText,
                                onValueChange = { intervalText = it },
                                placeholder = "1",
                            )
                        }
                        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                            RecurrenceFreq.entries.forEachIndexed { index, entry ->
                                SegmentedButton(
                                    selected = freq == entry,
                                    onClick = { freq = entry },
                                    shape = SegmentedButtonDefaults.itemShape(
                                        index, RecurrenceFreq.entries.size,
                                    ),
                                    // Drop the default check-icon slot: four segments
                                    // share one row, and its reserved width is what
                                    // pushes longer labels ("Monate", "Wochen") into
                                    // an ellipsis on a compact screen. Selection is
                                    // already carried by the segment's fill.
                                    icon = {},
                                    label = {
                                        Text(
                                            text = stringResource(recurrenceUnitLabel(entry)),
                                            maxLines = 1,
                                        )
                                    },
                                )
                            }
                        }
                    }
                }

                // Weekday picks — only meaningful on a weekly rule. The 16dp gap
                // sits inside the animated block so it grows/shrinks with the card.
                AnimatedVisibility(
                    visible = freq == RecurrenceFreq.Weekly,
                    enter = expandEnter(),
                    exit = collapseExit(),
                ) {
                    GroupedSurface(
                        position = Position.Alone,
                        modifier = Modifier
                            .padding(top = 16.dp)
                            .padding(horizontal = 16.dp),
                    ) {
                        WeekdayToggleRow(
                            selected = daysMask.toDaySet(),
                            onToggle = { day -> daysMask = daysMask xor day.toMaskBit() },
                            locale = locale,
                            firstDay = firstDayOfWeek,
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                }

                // Ends: a connected never / on-a-date / after-N group, the count
                // field folding into the bottom of the run when chosen.
                Column(modifier = Modifier.padding(top = 16.dp)) {
                    Text(
                        text = stringResource(R.string.event_edit_recurrence_ends),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 16.dp, bottom = 8.dp),
                    )
                    GroupedRow(
                        title = stringResource(R.string.event_edit_recurrence_end_never),
                        position = Position.Top,
                        checked = endMode == RecurrenceEndMode.Never,
                        onClick = { endMode = RecurrenceEndMode.Never },
                    )
                    GroupedRow(
                        title = stringResource(R.string.event_edit_recurrence_end_until),
                        summary = untilSummary,
                        position = Position.Middle,
                        checked = endMode == RecurrenceEndMode.Until,
                        onClick = {
                            endMode = RecurrenceEndMode.Until
                            showUntilPicker = true
                        },
                    )
                    GroupedRow(
                        title = stringResource(R.string.event_edit_recurrence_end_count),
                        position = if (endMode == RecurrenceEndMode.Count) {
                            Position.Middle
                        } else {
                            Position.Bottom
                        },
                        checked = endMode == RecurrenceEndMode.Count,
                        onClick = { endMode = RecurrenceEndMode.Count },
                    )
                    // Animated for the same reason the weekday card is: this is the
                    // picker's other collapsible block, and a bare `if` here made
                    // the ends group snap while the card above it glided.
                    AnimatedVisibility(
                        visible = endMode == RecurrenceEndMode.Count,
                        enter = expandEnter(),
                        exit = collapseExit(),
                    ) {
                        GroupedSurface(
                            position = Position.Bottom,
                            modifier = Modifier.padding(horizontal = 16.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(16.dp),
                            ) {
                                DialogAmountField(
                                    value = countText,
                                    onValueChange = { countText = it },
                                    placeholder = "10",
                                )
                                Spacer(Modifier.width(12.dp))
                                Text(
                                    text = stringResource(R.string.event_edit_recurrence_times),
                                    style = MaterialTheme.typography.titleMedium,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showUntilPicker) {
        CalendarDatePickerDialog(
            initial = untilDate
                ?: Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date,
            onConfirm = {
                untilIso = it.toString()
                showUntilPicker = false
            },
            onDismiss = {
                showUntilPicker = false
                // Backing out of the date picker with nothing chosen would leave
                // "on date" selected but dateless — a state that can't be saved and
                // greys out OK with no visible cause. Fall back to "never".
                if (untilIso == null) endMode = RecurrenceEndMode.Never
            },
        )
    }
}

/**
 * One tappable circle per weekday (locale week order), multi-select — the
 * BYDAY picks of a weekly rule. Deselecting every day is allowed; the rule
 * then falls back to the event's start weekday (provider behaviour).
 */
@Composable
private fun WeekdayToggleRow(
    selected: Set<DayOfWeek>,
    onToggle: (DayOfWeek) -> Unit,
    locale: Locale,
    firstDay: DayOfWeek,
    modifier: Modifier = Modifier,
) {
    val days = remember(firstDay) {
        (0 until 7).map { DayOfWeek(((firstDay.isoDayNumber - 1 + it) % 7) + 1) }
    }
    Row(
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = modifier.fillMaxWidth(),
    ) {
        days.forEach { day ->
            val isSelected = day in selected
            Surface(
                onClick = { onToggle(day) },
                shape = CircleShape,
                color = if (isSelected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHighest
                },
                contentColor = if (isSelected) {
                    MaterialTheme.colorScheme.onPrimary
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                modifier = Modifier.size(36.dp).semantics(mergeDescendants = true) {
                    contentDescription = day.toJavaDayOfWeek().getDisplayName(JavaTextStyle.FULL, locale)
                    this.selected = isSelected
                },
            ) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                    Text(
                        text = day.toJavaDayOfWeek().getDisplayName(JavaTextStyle.NARROW, locale),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }
}

/** Weekday sets travel through rememberSaveable as an ISO-day bitmask. */
private fun DayOfWeek.toMaskBit(): Int = 1 shl (isoDayNumber - 1)

private fun Set<DayOfWeek>.toMask(): Int = fold(0) { acc, day -> acc or day.toMaskBit() }

private fun Int.toDaySet(): Set<DayOfWeek> =
    DayOfWeek.entries.filter { this and it.toMaskBit() != 0 }.toSet()


private fun recurrencePresetLabel(freq: RecurrenceFreq): Int = when (freq) {
    RecurrenceFreq.Daily -> R.string.recurrence_daily
    RecurrenceFreq.Weekly -> R.string.recurrence_weekly
    RecurrenceFreq.Monthly -> R.string.recurrence_monthly
    RecurrenceFreq.Yearly -> R.string.recurrence_yearly
}

private fun recurrenceUnitLabel(freq: RecurrenceFreq): Int = when (freq) {
    RecurrenceFreq.Daily -> R.string.recurrence_unit_days
    RecurrenceFreq.Weekly -> R.string.recurrence_unit_weeks
    RecurrenceFreq.Monthly -> R.string.recurrence_unit_months
    RecurrenceFreq.Yearly -> R.string.recurrence_unit_years
}

/**
 * Corner shape for a card at [position] in a grouped run. Delegates to the
 * family primitive with the same radii [GroupedSurface] draws at rest — a local
 * copy had drifted to 20dp, so a card sharing a run with GroupedRows had
 * visibly tighter outer corners than the rows above it.
 */
private fun groupedShape(position: Position): Shape =
    floretGroupedShape(position, full = 22.dp, small = 6.dp)

/** The 2dp gap that visually separates grouped cards (none after the last). */
private fun groupedGap(position: Position): Modifier = when (position) {
    Position.Top, Position.Middle -> Modifier.padding(bottom = 2.dp)
    Position.Bottom, Position.Alone -> Modifier
}

/**
 * One entry in a grouped form list (a guest, a reminder): a leading [icon],
 * a [title] with optional [supporting] line, and a remove button — all on a
 * tonal card whose corners come from its [position] in the run.
 */
@Composable
private fun GroupedItemCard(
    position: Position,
    icon: ImageVector,
    title: String,
    removeContentDescription: String,
    onRemove: () -> Unit,
    supporting: String? = null,
    titleMaxLines: Int = Int.MAX_VALUE,
    trailing: @Composable (() -> Unit)? = null,
) {
    GroupedSurface(position = position) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(24.dp),
            )
            Spacer(Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = titleMaxLines,
                    overflow = TextOverflow.Ellipsis,
                )
                if (supporting != null) {
                    Text(
                        text = supporting,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (trailing != null) {
                Spacer(Modifier.width(8.dp))
                trailing()
            }
            IconButton(onClick = onRemove, modifier = Modifier.size(40.dp)) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = removeContentDescription,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

/**
 * One guest as a grouped-list card: avatar glyph, name/email, a tappable
 * Required/Optional role chip, and remove. The email shows as the supporting
 * line when a name is present, otherwise as the title.
 */
@Composable
private fun GuestCard(
    attendee: EventAttendee,
    position: Position,
    onToggleOptional: (Boolean) -> Unit,
    onRemove: () -> Unit,
) {
    val hasName = attendee.name.isNotBlank()
    GroupedItemCard(
        position = position,
        icon = Icons.Default.Person,
        title = if (hasName) attendee.name else attendee.email,
        supporting = attendee.email.takeIf { hasName },
        titleMaxLines = 1,
        removeContentDescription = stringResource(R.string.event_edit_remove_guest),
        onRemove = onRemove,
        trailing = {
            FilterChip(
                selected = attendee.optional,
                onClick = { onToggleOptional(!attendee.optional) },
                label = {
                    Text(
                        stringResource(
                            if (attendee.optional) {
                                R.string.event_edit_attendee_optional
                            } else {
                                R.string.event_edit_attendee_required
                            },
                        ),
                    )
                },
            )
        },
    )
}

/** The trailing "Add …" action card of a grouped form list (opens a picker). */
@Composable
private fun AddActionCard(label: String, position: Position, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = groupedShape(position),
        modifier = Modifier
            .fillMaxWidth()
            .then(groupedGap(position)),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
            Icon(
                imageVector = Icons.Default.Add,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(24.dp),
            )
            Spacer(Modifier.width(16.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

/**
 * The trailing card of the guests list: an inline email field plus a "from
 * contacts" button. Type an address and press Done (or tap +) to commit a guest;
 * or pick from contacts to fill email + name at once. The field clears after,
 * ready for the next. Matches the form's inline-field input style — no dialog.
 */
@Composable
private fun AddGuestInlineCard(
    position: Position,
    onAdd: (String) -> Unit,
    onPickContact: () -> Unit,
) {
    var text by rememberSaveable { mutableStateOf("") }
    val valid = remember(text) { Patterns.EMAIL_ADDRESS.matcher(text.trim()).matches() }
    fun commit() {
        if (valid) {
            onAdd(text.trim())
            text = ""
        }
    }
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = groupedShape(position),
        modifier = Modifier
            .fillMaxWidth()
            .then(groupedGap(position)),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        ) {
            Icon(
                imageVector = Icons.Default.PersonAdd,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(24.dp),
            )
            Spacer(Modifier.width(16.dp))
            InlineTextField(
                value = text,
                onValueChange = { text = it },
                placeholder = stringResource(R.string.event_edit_add_guest_hint),
                capitalization = KeyboardCapitalization.None,
                keyboardType = KeyboardType.Email,
                imeAction = ImeAction.Done,
                onImeAction = { commit() },
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 8.dp),
            )
            if (valid) {
                IconButton(onClick = { commit() }, modifier = Modifier.size(40.dp)) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = stringResource(R.string.event_edit_add_guest),
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
            IconButton(onClick = onPickContact, modifier = Modifier.size(40.dp)) {
                Icon(
                    imageVector = Icons.Default.Contacts,
                    contentDescription = stringResource(R.string.event_edit_add_guest_from_contacts),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
    }
}

/**
 * Read the email + display name from a contact-pick result URI. No
 * READ_CONTACTS needed: ACTION_PICK grants this URI temporary read access.
 */
private fun readContactEmail(context: Context, uri: Uri): Pair<String, String>? =
    context.contentResolver.query(
        uri,
        arrayOf(
            ContactsContract.CommonDataKinds.Email.ADDRESS,
            ContactsContract.Contacts.DISPLAY_NAME,
        ),
        null, null, null,
    )?.use { cursor ->
        if (!cursor.moveToFirst()) return@use null
        val email = cursor.getString(0).orEmpty().trim()
        val name = cursor.getString(1).orEmpty().trim()
        email.takeIf { it.isNotEmpty() }?.let { it to name }
    }

/**
 * Read the formatted postal address from a contact-pick result URI. No
 * READ_CONTACTS needed: ACTION_PICK grants this URI temporary read access.
 * The provider's formatted address is multi-line; collapse it to one comma-
 * separated line, which is what the location field holds.
 */
private fun readContactAddress(context: Context, uri: Uri): String? =
    context.contentResolver.query(
        uri,
        arrayOf(ContactsContract.CommonDataKinds.StructuredPostal.FORMATTED_ADDRESS),
        null, null, null,
    )?.use { cursor ->
        if (!cursor.moveToFirst()) return@use null
        cursor.getString(0).orEmpty()
            .lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString(", ")
            .takeIf { it.isNotEmpty() }
    }


/**
 * Visibility selector: one card per level, each with its own icon; the
 * current level is highlighted. Tap picks and closes.
 *
 * Every level carries a line saying who this affects — the labels alone don't
 * say that visibility is about what others on a shared calendar see.
 */
@Composable
private fun VisibilityPickerDialog(
    selected: AccessLevel,
    onSelect: (AccessLevel) -> Unit,
    onDismiss: () -> Unit,
) {
    OptionPicker(
        title = stringResource(R.string.event_edit_visibility),
        options = AccessLevel.entries.toList(),
        selected = selected,
        label = { stringResource(accessLevelLabel(it)) },
        summary = { stringResource(accessLevelSummary(it)) },
        onSelect = onSelect,
        onDismiss = onDismiss,
        leading = { Icon(imageVector = accessLevelIcon(it), contentDescription = null) },
    )
}

/**
 * Event-colour picker: just the swatches. A non-empty [palette] (the calendar
 * account's published colours) picks by key so the colour round-trips through
 * sync; otherwise the app's own palette writes a raw colour, with a
 * [syncWarning] when that calendar may not keep it. The "Reset" button (shown
 * only once a colour is set) drops back to the calendar's own colour.
 */
@Composable
private fun ColorPickerDialog(
    palette: List<EventColorOption>,
    selected: Int?,
    hasExplicitColor: Boolean,
    syncWarning: Boolean,
    onPickKey: (String, Int) -> Unit,
    onPickRaw: (Int) -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit,
) {
    val dark = LocalFloretDarkTheme.current
    FullScreenPicker(
        title = stringResource(R.string.event_edit_color),
        onDismiss = onDismiss,
        actions = {
            if (hasExplicitColor) {
                TextButton(onClick = onClear) {
                    Text(stringResource(R.string.event_edit_color_reset))
                }
            }
        },
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
        ) {
            if (palette.isNotEmpty()) {
                // The event's current colour may not be in the curated palette
                // (a thinned near-duplicate, or a raw colour set elsewhere) —
                // append it so the selection ring has a home.
                val swatches = palette.map { it.argb }.let {
                    if (selected != null && selected !in it) it + selected else it
                }
                ColorSwatchRow(
                    colors = swatches,
                    selected = selected,
                    onSelect = { argb ->
                        val option = palette.firstOrNull { it.argb == argb }
                        // The appended current colour has no provider key to
                        // write — it is already the event's colour, so just
                        // close.
                        if (option != null) onPickKey(option.key, option.argb) else onDismiss()
                    },
                    dark = dark,
                )
            } else {
                ColorSwatchRow(
                    colors = CalendarColorPalette.all,
                    selected = selected,
                    onSelect = onPickRaw,
                    dark = dark,
                )
                if (syncWarning) {
                    Text(
                        text = stringResource(R.string.event_edit_color_sync_warning),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

private fun accessLevelIcon(level: AccessLevel): ImageVector = when (level) {
    AccessLevel.Default -> Icons.Default.Tune
    AccessLevel.Public -> Icons.Default.Public
    AccessLevel.Private -> Icons.Default.Lock
    AccessLevel.Confidential -> Icons.Default.VisibilityOff
}

private fun accessLevelLabel(level: AccessLevel): Int = when (level) {
    AccessLevel.Default -> R.string.event_access_default
    AccessLevel.Public -> R.string.event_access_public
    AccessLevel.Private -> R.string.event_access_private
    AccessLevel.Confidential -> R.string.event_access_confidential
}

/** What each level means for people the calendar is shared with. */
private fun accessLevelSummary(level: AccessLevel): Int = when (level) {
    AccessLevel.Default -> R.string.event_access_default_summary
    AccessLevel.Public -> R.string.event_access_public_summary
    AccessLevel.Private -> R.string.event_access_private_summary
    AccessLevel.Confidential -> R.string.event_access_confidential_summary
}

/**
 * "2:00 PM – 3:00 PM" in [zone], honouring the user's 12/24-hour setting. Collapses
 * to one time for an instant event, which shouldn't read as a range against
 * itself. Dates are deliberately absent — the rows above carry them.
 */
@Composable
private fun formatTimeRange(start: Instant, end: Instant, zone: TimeZone, locale: Locale): String {
    val use24Hour = LocalUse24HourFormat.current
    return remember(start, end, zone, locale, use24Hour) {
        fun format(at: Instant) = withRepeatedHourZone(
            formatTimeOfDay(at, zone, use24Hour, locale),
            at,
            zone,
            locale,
        )
        if (start == end) format(start) else "${format(start)} – ${format(end)}"
    }
}

/**
 * A right-aligned "n/max" counter for a capped [InlineTextField] (#331), hidden
 * until [length] gets close enough to [max] to matter — nobody needs to see
 * "12/255" while typing a short title.
 */
@Composable
private fun FieldLengthCounter(length: Int, max: Int, modifier: Modifier = Modifier) {
    AnimatedVisibility(visible = length >= max - 55, modifier = modifier) {
        Text(
            text = "$length/$max",
            style = MaterialTheme.typography.bodySmall,
            color = if (length >= max) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            textAlign = TextAlign.End,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * Height of one [InlineTextField] line: the resolved [TextStyle.lineHeight] plus the
 * field's 4dp vertical padding. In dp, so it tracks the user's font scale
 * instead of assuming the 24sp line of a 1.0 scale (#165).
 */
@Composable
private fun firstLineHeight(
    textStyle: TextStyle = MaterialTheme.typography.titleMedium,
): Dp {
    val lineHeight = textStyle.lineHeight
    if (!lineHeight.isSp) return 32.dp
    return with(LocalDensity.current) { lineHeight.toDp() } + 8.dp
}

/** One schedule row: label, then tappable date and (unless all-day) time. */
@Composable
private fun ScheduleRow(
    label: String,
    dateTime: LocalDateTime,
    instant: Instant,
    zone: TimeZone,
    isAllDay: Boolean,
    locale: Locale,
    onDateClick: () -> Unit,
    onTimeClick: () -> Unit,
    isError: Boolean = false,
    enabled: Boolean = true,
) {
    val dateFormat = remember(locale) {
        DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)
    }
    val use24Hour = LocalUse24HourFormat.current
    val timeFormat = remember(locale, use24Hour) {
        timeOfDayFormatter(use24Hour, locale)
    }
    // Tappable values read as links (primary), like the location on the
    // detail screen; errors flip them to the error colour; a locked (managed)
    // row dims to a plain, non-tappable value.
    val valueColor = when {
        !enabled -> MaterialTheme.colorScheme.onSurfaceVariant
        isError -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.primary
    }
    @Composable
    fun DateAndTime() {
        Text(
            text = dateFormat.format(dateTime.date.toJavaLocalDate()),
            style = MaterialTheme.typography.titleMedium,
            color = valueColor,
            modifier = Modifier
                .clickable(enabled = enabled, onClick = onDateClick)
                .padding(vertical = 8.dp, horizontal = 6.dp),
        )
        if (!isAllDay) {
            val time = remember(dateTime, instant, zone, locale, timeFormat) {
                withRepeatedHourZone(timeFormat.format(dateTime.time.toJavaLocalTime()), instant, zone, locale)
            }
            Text(
                text = time,
                style = MaterialTheme.typography.titleMedium,
                color = valueColor,
                modifier = Modifier
                    .clickable(enabled = enabled, onClick = onTimeClick)
                    .padding(vertical = 8.dp, horizontal = 6.dp),
            )
        }
    }
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        if (maxWidth < 260.dp) {
            Column {
                Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(verticalAlignment = Alignment.CenterVertically) { DateAndTime() }
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    modifier = Modifier.weight(1f),
                )
                DateAndTime()
            }
        }
    }
}

/**
 * Full-screen calendar picker: a scrollable list of every writable calendar,
 * grouped under its owning account like the visibility filter and calendar
 * manager. Replaces the former fixed-height [AlertDialog], which clipped the
 * list past ~9 rows so accounts with many calendars had unreachable entries
 * (#29). Selecting a row calls [onSelect]; the caller closes the picker.
 */
@Composable
private fun CalendarPicker(
    calendars: List<CalendarSource>,
    selectedId: Long?,
    onSelect: (Long) -> Unit,
    onDismiss: () -> Unit,
    onManageCalendars: (() -> Unit)? = null,
) {
    FullScreenPicker(
        title = stringResource(R.string.event_detail_calendar),
        onDismiss = onDismiss,
    ) {
        CalendarPickerGroups(
            calendars = calendars,
            selectedId = selectedId,
            onSelect = onSelect,
            onManageCalendars = onManageCalendars,
        )
    }
}
