package app.smallthings.email.legacy.ui.settings.export

import android.net.Uri
import android.os.Bundle
import androidx.core.os.BundleCompat
import androidx.lifecycle.viewModelScope
import app.smallthings.email.backend.MailNativeLibrary
import app.smallthings.email.legacy.preferences.BackupPolicy.flag
import app.smallthings.email.legacy.preferences.SettingsExporter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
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
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : BaseViewModel<SettingsExportContract.State, SettingsExportContract.Event, SettingsExportContract.Effect>(
    initialState = SettingsExportContract.State(),
    durableEffects = true,
) {
    private var contentUri: Uri? = null
    private var accountsMap: Map<AccountNumber, AccountUuid> = emptyMap()
    private var pendingExport: ExportSelection? = null
    private var restoredSelection: ExportSelection? = null

    private enum class Input {
        SELECT, EXPORT, SHARE, LAUNCHED, PICKED, CANCELLED, PICKER_UNAVAILABLE,
        WRITTEN, FAILED, SNAPSHOT, RESTORE, RESTORE_FACTS,
    }

    private enum class Route {
        IGNORE, SELECT, PICK, SHARE, WRITE, PUBLISH, READ_BUNDLE, SAVE_PICKER, PICKER_UNAVAILABLE,
    }

    // Scalar draft and presentation bits are authored by the Rust controller.
    private var draft = 5 // enabled + list enabled
    private external fun transitionV1(draft: Int, input: Int, facts: Int): Int

    private fun next(input: Input, facts: Int = 0): Route {
        MailNativeLibrary.load()
        val plan = transitionV1(draft, input.ordinal, facts)
        draft = plan and 1023
        return Route.entries[plan ushr 10]
    }

    private fun publish(items: List<SettingsListItem> = state.value.settingsList) = updateState {
        it.copy(
            settingsList = items,
            exportButtonState = ButtonState.entries[draft and 3],
            isSettingsListEnabled = draft and 4 != 0,
            isShareButtonVisible = draft and 8 != 0,
            isProgressVisible = draft and 16 != 0,
            statusText = StatusText.entries[(draft ushr 5) and 3],
        )
    }

    init {
        loadSettingsExportList()
    }

    override fun event(event: SettingsExportContract.Event) {
        when (event) {
            is SettingsExportContract.Event.OnSettingsItemSelectionChange -> select(event)
            is SettingsExportContract.Event.OnExportClick -> startExportSettings()
            is SettingsExportContract.Event.OnShareClick -> {
                val uri = contentUri
                if (next(Input.SHARE, flag(uri != null, 1)) == Route.SHARE) {
                    emitEffect(SettingsExportContract.Effect.ShareDocument(checkNotNull(uri), SETTINGS_MIME_TYPE))
                }
            }
            is SettingsExportContract.Event.OnDocumentPicked -> {
                if (next(Input.PICKED) != Route.WRITE) return
                val selection = checkNotNull(pendingExport)
                pendingExport = null
                exportSettings(selection, event.contentUri)
            }
            is SettingsExportContract.Event.OnDocumentPickCanceled -> {
                if (next(Input.CANCELLED) != Route.PUBLISH) return
                pendingExport = null
                publish()
            }
        }
    }

    private fun select(event: SettingsExportContract.Event.OnSettingsItemSelectionChange) {
        if (next(Input.SELECT) != Route.SELECT) return
        restoredSelection = null
        publish(state.value.settingsList.map { item ->
            if (item.stableId != event.itemId) item else when (item) {
                is SettingsListItem.GeneralSettings -> item.copy(selected = event.isSelected)
                is SettingsListItem.Account -> item.copy(selected = event.isSelected)
            }
        })
    }

    fun onDocumentPickerLaunched() {
        next(Input.LAUNCHED)
    }

    fun onDocumentPickerUnavailable() {
        if (next(Input.PICKER_UNAVAILABLE) != Route.PICKER_UNAVAILABLE) return
        pendingExport = null
        publish()
        next(Input.FAILED)
        publish()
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
        val selection = currentSelection()
        if (next(Input.EXPORT, flag(selection.hasContent, 1)) != Route.PICK) return
        pendingExport = selection
        publish()
        val fileName = settingsExporter.generateDatedExportFileName()
        emitEffect(SettingsExportContract.Effect.PickDocument(fileName, SETTINGS_MIME_TYPE))
    }

    private fun exportSettings(selection: ExportSelection, destination: Uri) {
        publish()
        viewModelScope.launch {
            try {
                withContext(ioDispatcher) {
                    settingsExporter.exportToUri(selection.includeGlobals, selection.accountUuids, destination)
                }

                contentUri = destination
                next(Input.WRITTEN)
                publish()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                logger.error(TAG) { "Settings export could not be completed" }
                next(Input.FAILED)
                publish()
            }
        }
    }

    fun saveInstanceState(outState: Bundle) {
        val savePicker = next(Input.SNAPSHOT) == Route.SAVE_PICKER
        (restoredSelection ?: currentSelection()).writeTo(outState, STATE_SELECTED_GLOBALS, STATE_SELECTED_ACCOUNTS)
        if (savePicker) checkNotNull(pendingExport).writeTo(outState, STATE_PENDING_GLOBALS, STATE_PENDING_ACCOUNTS)
        outState.putBoolean(STATE_PROGRESS_VISIBLE, state.value.isProgressVisible)
        outState.putString(STATE_STATUS_TEXT, state.value.statusText.name)
        contentUri?.let { outState.putParcelable(STATE_CONTENT_URI, it) }
    }

    fun initializeFromSavedState(savedInstanceState: Bundle) {
        if (next(Input.RESTORE) != Route.READ_BUNDLE) return
        restoredSelection = readSelection(savedInstanceState, STATE_SELECTED_GLOBALS, STATE_SELECTED_ACCOUNTS)
        pendingExport = readSelection(savedInstanceState, STATE_PENDING_GLOBALS, STATE_PENDING_ACCOUNTS)
            ?.takeIf { it.hasContent }
        val wasWriting = savedInstanceState.getBoolean(STATE_PROGRESS_VISIBLE)
        val wasSuccessful = savedInstanceState.getString(STATE_STATUS_TEXT) == StatusText.EXPORT_SUCCESS.name
        if (wasSuccessful) {
            contentUri = BundleCompat.getParcelable(savedInstanceState, STATE_CONTENT_URI, Uri::class.java)
        }
        val facts = flag(pendingExport != null, 1) or flag(contentUri != null, 2) or flag(wasWriting, 4)
        next(Input.RESTORE_FACTS, facts)
        publish(applyRestoredSelection(state.value.settingsList))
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




