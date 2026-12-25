package app.smallthings.email.compat.feature.settings.import.ui

import app.smallthings.email.compat.feature.settings.import.ui.SettingsListItem.GeneralSettings
import app.smallthings.email.legacy.preferences.AccountDescriptionPair
import app.smallthings.email.legacy.preferences.BackupPolicy
import app.smallthings.email.legacy.preferences.BackupPolicy.flag

// Immutable plans shared across screens. No document or user data is sent.
private object ImportPlan {
    val rows = BackupPolicy.project(1000, 0, intArrayOf()).also { check(it.size == 374) }
    fun outcome(offset: Int) = rows[320 + offset]
}

internal class SettingsImportUiModel {
    var settingsList: List<SettingsListItem> = emptyList()
    var isSettingsListVisible = false
    var isSettingsListEnabled = true
    var importButton: ButtonState = ButtonState.DISABLED
    var closeButton: ButtonState = ButtonState.GONE
    var closeButtonLabel: CloseButtonLabel = CloseButtonLabel.OK
    var isPickDocumentButtonVisible = true
    var isPickDocumentButtonEnabled = true
    var isLoadingProgressVisible = false
    var isImportProgressVisible = false
    var statusText = StatusText.HIDDEN

    val hasImportStarted
        get() = importButton == ButtonState.GONE

    val hasDocumentBeenRead
        get() = isSettingsListVisible

    val wasAccountImportSuccessful
        get() = hasImportStarted && settingsList.any { it !is GeneralSettings && it.importStatus.isSuccess }

    private fun transition(event: Int) {
        val transitions = ImportPlan.rows
        val start = event * 10
        fun bit(at: Int, old: Boolean) = when (transitions[start + at]) {
            -1 -> old
            0 -> false
            1 -> true
            else -> error("Invalid backup screen flag")
        }
        isSettingsListVisible = bit(0, isSettingsListVisible)
        isSettingsListEnabled = bit(1, isSettingsListEnabled)
        importButton = ButtonState.entries.getOrNull(transitions[start + 2]) ?: importButton
        closeButton = ButtonState.entries.getOrNull(transitions[start + 3]) ?: closeButton
        closeButtonLabel = CloseButtonLabel.entries.getOrNull(transitions[start + 4]) ?: closeButtonLabel
        isPickDocumentButtonVisible = bit(5, isPickDocumentButtonVisible)
        isPickDocumentButtonEnabled = bit(6, isPickDocumentButtonEnabled)
        isLoadingProgressVisible = bit(7, isLoadingProgressVisible)
        isImportProgressVisible = bit(8, isImportProgressVisible)
        statusText = StatusText.entries.getOrNull(transitions[start + 9]) ?: statusText
    }

    fun disableDocumentPicker() = transition(0)
    fun cancelDocumentPicker() = transition(1)
    fun showLoadingProgress() = transition(2)
    fun showImportingProgress() = transition(3)
    fun showReadFailureText() = transition(4)
    fun showImportErrorText() = transition(5)
    fun showInterrupted() = transition(6)
    fun showPasswordFailure() = transition(7)

    private fun selection(base: Int) = transition(
        base + flag(settingsList.any { it.selected }, 1) + flag(isImportProgressVisible, 2),
    )

    fun initializeSettingsList(list: List<SettingsListItem>) {
        settingsList = list
        selection(8)
    }

    fun toggleSettingsListItemSelection(position: Int) {
        val item = settingsList[position]
        item.selected = !item.selected
        selection(12)
    }

    fun setSettingsListState(position: Int, status: ImportStatus) {
        settingsList[position].importStatus = status
        settingsList[position].enabled = status.isActionRequired
    }

    fun updateCloseButtonAndImportStatusText() =
        transition(16 + settingsList.fold(0) { mask, row -> mask or row.importStatus.summary })
}

sealed class SettingsListItem {
    var selected: Boolean = true
    var enabled: Boolean = true
    var importStatus: ImportStatus = ImportStatus.NOT_AVAILABLE

    class GeneralSettings : SettingsListItem()
    class Account(val accountIndex: Int, var displayName: String) : SettingsListItem()
}

enum class ImportStatus {
    NOT_AVAILABLE,
    NOT_SELECTED,
    IMPORT_SUCCESS,
    IMPORT_SUCCESS_PASSWORD_REQUIRED,
    IMPORT_SUCCESS_AUTHORIZATION_REQUIRED,
    IMPORT_FAILURE;

    internal val summary get() = ImportPlan.outcome(ordinal * 3)
    val isSuccess get() = summary and 1 != 0
    val isActionRequired get() = ImportPlan.outcome(ordinal * 3 + 1) != 0
    internal val action get() = ImportPlan.outcome(ordinal * 3 + 2)

    companion object {
        internal fun general(selected: Boolean, imported: Boolean) =
            entries[ImportPlan.outcome(18 + flag(selected, 1) + flag(imported, 2))]

        internal fun account(failed: Boolean, pair: AccountDescriptionPair?): ImportStatus {
            val mask = flag(failed, 1) or flag(pair != null, 2) or flag(pair?.authorizationNeeded == true, 4) or
                flag(pair?.incomingPasswordNeeded == true, 8) or flag(pair?.outgoingPasswordNeeded == true, 16)
            return entries[ImportPlan.outcome(22 + mask)]
        }
    }
}

enum class ButtonState {
    DISABLED,
    ENABLED,
    INVISIBLE,
    GONE,
}

enum class StatusText {
    HIDDEN,
    IMPORTING_PROGRESS,
    IMPORT_SUCCESS,
    IMPORT_SUCCESS_PASSWORD_REQUIRED,
    IMPORT_SUCCESS_AUTHORIZATION_REQUIRED,
    IMPORT_SUCCESS_PASSWORD_AND_AUTHORIZATION_REQUIRED,
    IMPORT_READ_FAILURE,
    IMPORT_PARTIAL_FAILURE,
    IMPORT_FAILURE,
    PASSWORD_SAVE_FAILURE,
    IMPORT_INTERRUPTED,
}

enum class CloseButtonLabel {
    OK,
    LATER,
}
