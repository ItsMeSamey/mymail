package app.smallthings.email.legacy.ui.settings.general

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.smallthings.email.compat.feature.launcher.FeatureLauncherActivity
import app.smallthings.email.compat.feature.launcher.FeatureLauncherTarget
import com.eygraber.uri.toKmpUri
import app.smallthings.email.android.BuildConfig
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import app.smallthings.email.core.logging.LogcatExporter
import app.smallthings.email.core.logging.SyncDebugLogExporter
import app.smallthings.email.legacy.logging.Log

private const val TAG = "GeneralSettingsViewModel"

class GeneralSettingsViewModel(
    private val logcatExporter: LogcatExporter,
    private val syncDebugLogExporter: SyncDebugLogExporter,
) : ViewModel() {
    private var snackbarJob: Job? = null
    private val uiStateFlow = MutableStateFlow<GeneralSettingsUiState>(GeneralSettingsUiState.Idle)
    val uiState: Flow<GeneralSettingsUiState> = uiStateFlow

    fun exportLogs(contentUri: Uri) {
        if (!BuildConfig.FEATURE_DEBUG) return
        viewModelScope.launch {
            setExportingState()
            try {
                logcatExporter.export(contentUri)
                showSnackbar(GeneralSettingsUiState.Success)
            } catch (e: Exception) {
                Log.e(TAG, e, "Failed to write log to URI: %s", contentUri)
                showSnackbar(GeneralSettingsUiState.Failure)
            }
        }
    }

    fun fileExport(contentUri: String) {
        if (!BuildConfig.FEATURE_DEBUG) return
        viewModelScope.launch {
            setExportingState()
            try {
                syncDebugLogExporter.export(contentUri.toKmpUri())
                showSnackbar(GeneralSettingsUiState.Success)
            } catch (e: Exception) {
                Log.e(TAG, e, "Failed to write log to URI")
                showSnackbar(GeneralSettingsUiState.Failure)
            }
        }
    }

    fun showExportSnackbar(isSuccess: Boolean) {
        if (!BuildConfig.FEATURE_DEBUG) return
        viewModelScope.launch {
            setExportingState()
            try {
                if (isSuccess) {
                    showSnackbar(GeneralSettingsUiState.Success)
                } else {
                    showSnackbar(GeneralSettingsUiState.Failure)
                }
            } catch (e: Exception) {
                Log.e(TAG, e, "Failed to write log to URI")
                showSnackbar(GeneralSettingsUiState.Failure)
            }
        }
    }

    private fun setExportingState() {
        // If an export was triggered before and the success/failure Snackbar is still showing, cancel the coroutine
        // that resets the state to Idle after SNACKBAR_DURATION
        snackbarJob?.cancel()
        snackbarJob = null

        sendUiState(GeneralSettingsUiState.Exporting)
    }

    private fun showSnackbar(uiState: GeneralSettingsUiState) {
        snackbarJob?.cancel()
        snackbarJob = viewModelScope.launch {
            sendUiState(uiState)
            delay(SNACKBAR_DURATION)
            sendUiState(GeneralSettingsUiState.Idle)
            snackbarJob = null
        }
    }

    private fun sendUiState(uiState: GeneralSettingsUiState) {
        uiStateFlow.value = uiState
    }

    fun onOpenSecretDebugScreen(context: Context) {
        if (BuildConfig.FEATURE_DEBUG) {
            FeatureLauncherActivity.launch(
                context = context,
                target = FeatureLauncherTarget.SecretDebugSettingsNotification,
            )
        }
    }

    companion object {
        const val DEFAULT_FILENAME = "compat-logs.txt"
        const val SNACKBAR_DURATION = 3000L
    }
}

sealed interface GeneralSettingsUiState {
    val isExportLogsMenuEnabled: Boolean
    val snackbarState: SnackbarState

    object Idle : GeneralSettingsUiState {
        override val isExportLogsMenuEnabled = true
        override val snackbarState = SnackbarState.Hidden
    }

    object Exporting : GeneralSettingsUiState {
        override val isExportLogsMenuEnabled = false
        override val snackbarState = SnackbarState.Hidden
    }

    object Success : GeneralSettingsUiState {
        override val isExportLogsMenuEnabled = true
        override val snackbarState = SnackbarState.ExportLogSuccess
    }

    object Failure : GeneralSettingsUiState {
        override val isExportLogsMenuEnabled = true
        override val snackbarState = SnackbarState.ExportLogFailure
    }
}

enum class SnackbarState {
    Hidden,
    ExportLogSuccess,
    ExportLogFailure,
}
