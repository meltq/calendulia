package de.jeanlucmakiola.calendula.ui.common

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.VerticalAlignCenter
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.jeanlucmakiola.calendula.R
import de.jeanlucmakiola.calendula.domain.EventGroupWriteResult

@Composable
fun EventGroupControls(controller: TimelineDragController, viewModel: EventGroupEditViewModel, modifier: Modifier = Modifier) {
    val group = controller.groupSelection
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val result by viewModel.result.collectAsStateWithLifecycle()
    val canUndo by viewModel.canUndo.collectAsStateWithLifecycle()
    val prompt by viewModel.scopePrompt.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()
    val deletion by viewModel.deleteResult.collectAsStateWithLifecycle()
    LaunchedEffect(result) { if (result is EventGroupWriteResult.Complete) controller.deselect() }
    LaunchedEffect(deletion) { if (deletion != null) controller.deselect() }
    deletion?.let { (completed, total) ->
        if (completed < total) AlertDialog(
            onDismissRequest = viewModel::clearDeleteResult,
            title = { Text(stringResource(R.string.event_group_delete_incomplete)) },
            text = { Text(stringResource(R.string.event_group_delete_partial, completed, total)) },
            confirmButton = { TextButton(onClick = viewModel::clearDeleteResult) { Text(stringResource(R.string.dialog_ok)) } },
        )
    }
    if (prompt) {
        AlertDialog(
            onDismissRequest = viewModel::cancelScope,
            title = { Text(stringResource(R.string.event_group_scope_title)) },
            text = { Text(stringResource(R.string.event_group_scope_description)) },
            confirmButton = { TextButton(onClick = viewModel::applyOccurrences) { Text(stringResource(R.string.event_group_scope_occurrences)) } },
            dismissButton = { TextButton(onClick = viewModel::cancelScope) { Text(stringResource(R.string.dialog_cancel)) } },
        )
    }
    if ((group?.events?.size ?: 0) >= 2 && (error || result == EventGroupWriteResult.ChangedExternally)) {
        val dismiss = { if (error) controller.deselect() else viewModel.clearResult() }
        AlertDialog(
            onDismissRequest = dismiss,
            text = { Text(stringResource(if (error) R.string.event_group_error else R.string.event_group_changed)) },
            confirmButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.dialog_ok)) } },
        )
    }
    if ((group?.events?.size ?: 0) >= 2 || (!canUndo && !error && result != EventGroupWriteResult.ChangedExternally)) return
    Surface(modifier = modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 76.dp), shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.onPrimaryContainer, shadowElevation = 6.dp) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
            if (canUndo) TextButton(enabled = !busy, onClick = viewModel::undo) { Text(stringResource(R.string.event_group_undo)) }
            if (error) Text(stringResource(R.string.event_group_error))
            if (result == EventGroupWriteResult.ChangedExternally) Text(stringResource(R.string.event_group_changed))
        }
    }
}

/** Group actions use the same expanding pill as the single-event selection. */
@Composable
fun EventGroupActionBar(controller: TimelineDragController, viewModel: EventGroupEditViewModel) {
    val group = controller.groupSelection ?: return
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val canUndo by viewModel.canUndo.collectAsStateWithLifecycle()
    var menu by remember { mutableStateOf(false) }
    var invalid by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val deleteAction = rememberWriteAction { controller.groupSelection?.events?.let(viewModel::deleteSelected) }
    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text(stringResource(R.string.event_group_delete_title)) },
        text = { Text(stringResource(R.string.event_group_delete_description, group.events.size)) },
        confirmButton = { TextButton(onClick = { confirmDelete = false; deleteAction() }) { Text(stringResource(R.string.event_detail_delete)) } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.dialog_cancel)) } },
    )
    if (invalid) AlertDialog(
        onDismissRequest = { invalid = false },
        text = { Text(stringResource(R.string.event_group_invalid)) },
        confirmButton = { TextButton(onClick = { invalid = false }) { Text(stringResource(R.string.dialog_ok)) } },
    )
    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer, shadowElevation = 6.dp, modifier = Modifier.height(FabSize)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 4.dp)) {
            IconButton(enabled = !busy, onClick = { invalid = !controller.previewGroupPack() }) {
                Icon(Icons.Default.VerticalAlignCenter, contentDescription = stringResource(R.string.event_group_pack))
            }
            IconButton(enabled = !busy, onClick = { invalid = !controller.previewGroupDistribute() }) {
                Icon(Icons.Default.SwapVert, contentDescription = stringResource(R.string.event_group_distribute))
            }
            IconButton(enabled = !busy, onClick = { confirmDelete = true }) {
                Icon(Icons.Default.Delete, contentDescription = stringResource(R.string.event_detail_delete))
            }
            Box {
                IconButton(enabled = !busy, onClick = { menu = true }) {
                    Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.event_group_more))
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.event_group_apply)) }, enabled = controller.groupPreview != null,
                        onClick = { menu = false; controller.groupPreviewPlan()?.let(viewModel::requestApply) })
                    DropdownMenuItem(text = { Text(stringResource(R.string.event_group_clear)) }, onClick = { menu = false; controller.deselect() })
                    if (canUndo) DropdownMenuItem(text = { Text(stringResource(R.string.event_group_undo)) }, onClick = { menu = false; viewModel.undo() })
                }
            }
        }
    }
}
