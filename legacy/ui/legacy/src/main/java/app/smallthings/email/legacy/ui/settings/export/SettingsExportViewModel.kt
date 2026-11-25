package app.smallthings.email.legacy.ui.settings.export

import android.net.Uri
import android.os.Bundle
import androidx.core.os.BundleCompat
import androidx.lifecycle.viewModelScope
import app.smallthings.email.legacy.preferences.SettingsExporter
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.ui.contract.mvi.BaseViewModel

private typealias AccountUuid = String
private typealias AccountNumber = Int

private const val TAG = "SettingsExportViewModel"

class SettingsExportViewModel(
    val accountManager: LegacyAccountManager,
    val settingsExporter: SettingsExporter,
    private val logger: Logger,
    private val realtimeMeasurer: RealtimeMeasurer,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : BaseViewModel<SettingsExportContract.State, SettingsExportContract.Event, SettingsExportContract.Effect>(
    initialState = SettingsExportContract.State(),
    durableEffects = true,
) {
    private var contentUri: Uri? = null
    private var accountsMap: Map<AccountNumber, AccountUuid> = emptyMap()
    private var pendingExport: ExportSelection? = null
    private var pickerLaunched = false
    private var restoredSelection: ExportSelection? = null
    private var savedStateHandled = false

    init {
        loadSettingsExportList()
    }

    @Suppress("LongMethod")
    override fun event(event: SettingsExportContract.Event) {
        when (event) {
            is SettingsExportContract.Event.OnSettingsItemSelectionChange -> {
                if (!state.value.isSettingsListEnabled) return
                restoredSelection = null
                updateState { state ->
                    state.copy(
                        settingsList = state.settingsList.map { item ->
                            if (item.stableId != event.itemId) {
                                item
                            } else {
                                when (item) {
                                    is SettingsListItem.GeneralSettings ->
                                        item.copy(selected = event.isSelected)

                                    is SettingsListItem.Account ->
                                        item.copy(selected = event.isSelected)
                                }
                            }
                        },
                    )
                }
            }

            is SettingsExportContract.Event.OnExportClick -> startExportSettings()

            is SettingsExportContract.Event.OnShareClick -> {
                if (state.value.isShareButtonVisible) contentUri?.let {
                    emitEffect(SettingsExportContract.Effect.ShareDocument(it, SETTINGS_MIME_TYPE))
                }
            }

            is SettingsExportContract.Event.OnDocumentPicked -> {
                if (!pickerLaunched) return
                val selection = pendingExport ?: return
                pendingExport = null
                pickerLaunched = false
                exportSettings(selection, event.contentUri)
            }

            is SettingsExportContract.Event.OnDocumentPickCanceled -> {
                if (!pickerLaunched || pendingExport == null) return
                pendingExport = null
                pickerLaunched = false
                enableExportButton()
            }
        }
    }

    fun onDocumentPickerLaunched() {
        pickerLaunched = pendingExport != null
    }

    fun onDocumentPickerUnavailable() {
        if (pendingExport == null) return
        pendingExport = null
        pickerLaunched = false
        enableExportButton()
        updateState { it.copy(statusText = StatusText.EXPORT_FAILURE) }
    }

    private fun currentSelection(): ExportSelection = ExportSelection(
        includeGlobals = state.value.settingsList.filterIsInstance<SettingsListItem.GeneralSettings>()
            .any { it.selected },
        accountUuids = state.value.settingsList.filterIsInstance<SettingsListItem.Account>()
            .filter { it.selected }
            .mapNotNull { accountsMap[it.accountNumber] }
            .toSet(),
    )

    private fun startExportSettings() {
        if (state.value.exportButtonState != ButtonState.ENABLED) return
        val selection = currentSelection()
        if (!selection.hasContent) return

        pendingExport = selection
        updateState {
            it.copy(
                exportButtonState = ButtonState.DISABLED,
                isShareButtonVisible = false,
                isSettingsListEnabled = false,
                statusText = StatusText.HIDDEN,
            )
        }
        val fileName = settingsExporter.generateDatedExportFileName()
        emitEffect(SettingsExportContract.Effect.PickDocument(fileName, SETTINGS_MIME_TYPE))
    }

    private fun exportSettings(selection: ExportSelection, destination: Uri) {
        updateState {
            it.copy(
                isProgressVisible = true,
                exportButtonState = ButtonState.INVISIBLE,
                isShareButtonVisible = false,
                isSettingsListEnabled = false,
                statusText = StatusText.PROGRESS,
            )
        }
        viewModelScope.launch {
            try {
                val elapsed = realtimeMeasurer.measure {
                    withContext(ioDispatcher) {
                        settingsExporter.exportToUri(selection.includeGlobals, selection.accountUuids, destination)
                    }
                }
                if (elapsed < MIN_PROGRESS_DURATION) delay((MIN_PROGRESS_DURATION - elapsed).milliseconds)

                contentUri = destination
                updateState {
                    it.copy(
                        exportButtonState = ButtonState.GONE,
                        isProgressVisible = false,
                        isShareButtonVisible = true,
                        isSettingsListEnabled = true,
                        statusText = StatusText.EXPORT_SUCCESS,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                logger.error(TAG) { "Settings export could not be completed" }
                updateState {
                    it.copy(
                        exportButtonState = ButtonState.ENABLED,
                        isProgressVisible = false,
                        isShareButtonVisible = false,
                        isSettingsListEnabled = true,
                        statusText = StatusText.EXPORT_FAILURE,
                    )
                }
            }
        }
    }

    private fun enableExportButton() {
        updateState { state ->
            state.copy(
                exportButtonState = ButtonState.ENABLED,
                isShareButtonVisible = false,
                isProgressVisible = false,
                isSettingsListEnabled = true,
            )
        }
    }

    fun saveInstanceState(outState: Bundle) {
        savedStateHandled = true
        (restoredSelection ?: currentSelection()).writeTo(outState, STATE_SELECTED_GLOBALS, STATE_SELECTED_ACCOUNTS)
        if (pickerLaunched) pendingExport?.writeTo(outState, STATE_PENDING_GLOBALS, STATE_PENDING_ACCOUNTS)
        outState.putBoolean(STATE_PROGRESS_VISIBLE, state.value.isProgressVisible)
        outState.putString(STATE_STATUS_TEXT, state.value.statusText.name)
        contentUri?.let { outState.putParcelable(STATE_CONTENT_URI, it) }
    }

    fun initializeFromSavedState(savedInstanceState: Bundle) {
        if (savedStateHandled) return
        savedStateHandled = true
        restoredSelection = readSelection(savedInstanceState, STATE_SELECTED_GLOBALS, STATE_SELECTED_ACCOUNTS)
        pendingExport = readSelection(savedInstanceState, STATE_PENDING_GLOBALS, STATE_PENDING_ACCOUNTS)
            ?.takeIf { it.hasContent }
        pickerLaunched = pendingExport != null
        val wasWriting = savedInstanceState.getBoolean(STATE_PROGRESS_VISIBLE)
        val wasSuccessful = savedInstanceState.getString(STATE_STATUS_TEXT) == StatusText.EXPORT_SUCCESS.name
        if (wasSuccessful) {
            contentUri = BundleCompat.getParcelable(savedInstanceState, STATE_CONTENT_URI, Uri::class.java)
        }
        val canShare = contentUri != null
        updateState {
            it.copy(
                settingsList = applyRestoredSelection(it.settingsList),
                isSettingsListEnabled = !pickerLaunched,
                exportButtonState = when {
                    pickerLaunched -> ButtonState.DISABLED
                    canShare -> ButtonState.GONE
                    else -> ButtonState.ENABLED
                },
                isShareButtonVisible = canShare,
                statusText = when {
                    wasWriting -> StatusText.EXPORT_FAILURE
                    canShare -> StatusText.EXPORT_SUCCESS
                    else -> StatusText.HIDDEN
                },
            )
        }
    }

    private fun applyRestoredSelection(items: List<SettingsListItem>): List<SettingsListItem> {
        val selection = restoredSelection ?: return items
        return items.map { item ->
            when (item) {
                is SettingsListItem.GeneralSettings -> item.copy(selected = selection.includeGlobals)
                is SettingsListItem.Account -> item.copy(
                    selected = accountsMap[item.accountNumber]?.let(selection.accountUuids::contains) == true,
                )
            }
        }
    }

    private fun readSelection(state: Bundle, globalsKey: String, accountsKey: String): ExportSelection? =
        state.getStringArrayList(accountsKey)?.let { ExportSelection(state.getBoolean(globalsKey), it.toSet()) }

    private data class ExportSelection(val includeGlobals: Boolean, val accountUuids: Set<AccountUuid>) {
        val hasContent: Boolean get() = includeGlobals || accountUuids.isNotEmpty()

        fun writeTo(state: Bundle, globalsKey: String, accountsKey: String) {
            state.putBoolean(globalsKey, includeGlobals)
            state.putStringArrayList(accountsKey, ArrayList(accountUuids))
        }
    }

    private fun loadSettingsExportList() {
        viewModelScope.launch {
            val accounts = withContext(ioDispatcher) {
                accountManager.findAll()
            }

            accountsMap = accounts.map { it.accountNumber to it.id.toString() }.toMap()

            val accountListItems = accounts.map { account ->
                SettingsListItem.Account(
                    accountNumber = account.accountNumber,
                    displayName = account.profile.name,
                    email = account.email,
                )
            }

            updateState {
                it.copy(
                    settingsList = applyRestoredSelection(listOf(SettingsListItem.GeneralSettings()) + accountListItems),
                )
            }
        }
    }

    companion object {
        private const val MIN_PROGRESS_DURATION = 1000L
        private const val SETTINGS_MIME_TYPE = "application/octet-stream"

        private const val STATE_SELECTED_GLOBALS = "selectedExportGlobals"
        private const val STATE_SELECTED_ACCOUNTS = "selectedExportAccounts"
        private const val STATE_PENDING_GLOBALS = "pendingExportGlobals"
        private const val STATE_PENDING_ACCOUNTS = "pendingExportAccounts"
        private const val STATE_PROGRESS_VISIBLE = "progressVisible"
        private const val STATE_STATUS_TEXT = "statusText"
        private const val STATE_CONTENT_URI = "contentUri"
    }
}




