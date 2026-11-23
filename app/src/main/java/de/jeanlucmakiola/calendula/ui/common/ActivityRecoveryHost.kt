package de.jeanlucmakiola.calendula.ui.common

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import de.jeanlucmakiola.calendula.R
import de.jeanlucmakiola.calendula.data.calendar.ActivityRecoveryState
import de.jeanlucmakiola.calendula.data.calendar.ActivityWriteResult
import de.jeanlucmakiola.calendula.data.calendar.CalendarRepository
import de.jeanlucmakiola.calendula.ui.edit.ActivityRecoveryDialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class ActivityRecoveryViewModel @Inject constructor(private val repository: CalendarRepository) : ViewModel() {
    val state = repository.activityRecovery.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ActivityRecoveryState.None)
    private val _retryFailed = MutableStateFlow(false)
    val retryFailed = _retryFailed.asStateFlow()

    fun retry() {
        viewModelScope.launch {
            _retryFailed.value = try {
                repository.resumeActivityWrite() !is ActivityWriteResult.Complete
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                true
            }
        }
    }

    fun acknowledge() {
        viewModelScope.launch { repository.acknowledgeActivityWrite() }
    }
}

/** Show a pending multi-series write from any entry point, including after restart. */
@Composable
fun ActivityRecoveryHost(viewModel: ActivityRecoveryViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val retryFailed by viewModel.retryFailed.collectAsStateWithLifecycle()
    var dismissed by remember { mutableStateOf(false) }
    LaunchedEffect(state) { dismissed = false }
    if (!dismissed) {
        when (val value = state) {
            ActivityRecoveryState.None -> Unit
            ActivityRecoveryState.Corrupt -> AlertDialog(
                onDismissRequest = { dismissed = true },
                title = { Text(stringResource(R.string.weekly_activity_problem_title)) },
                text = { Text(stringResource(R.string.weekly_activity_recovery_unavailable)) },
                confirmButton = { TextButton(onClick = { dismissed = true }) { Text(stringResource(R.string.dialog_ok)) } },
            )
            is ActivityRecoveryState.Pending -> ActivityRecoveryDialog(
                progress = value.progress,
                retryFailed = retryFailed,
                onRetry = viewModel::retry,
                onReviewLater = { dismissed = true },
                onAcknowledge = viewModel::acknowledge,
            )
        }
    }
}
