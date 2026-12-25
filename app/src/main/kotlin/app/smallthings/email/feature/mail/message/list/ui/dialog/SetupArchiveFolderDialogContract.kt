package app.smallthings.email.feature.mail.message.list.ui.dialog

import androidx.fragment.app.FragmentManager
import app.smallthings.email.core.ui.contract.mvi.BaseViewModel
import app.smallthings.email.core.ui.contract.mvi.UnidirectionalViewModel
import app.smallthings.email.feature.mail.folder.api.RemoteFolder
import app.smallthings.email.piisafe.annotation.PiiSafe

sealed interface SetupArchiveFolderDialogContract {
    abstract class ViewModel(
        initialState: State,
    ) : BaseViewModel<State, Event, Effect>(initialState, durableEffects = true), UnidirectionalViewModel<State, Event, Effect>

    sealed interface State {
        val isDoNotShowDialogAgainChecked: Boolean

        data class EmailCantBeArchived(override val isDoNotShowDialogAgainChecked: Boolean = false) : State
        data class Closed(override val isDoNotShowDialogAgainChecked: Boolean = false) : State

        @PiiSafe.HasPii
        data class ChooseArchiveFolder(
            val isLoadingFolders: Boolean,
            override val isDoNotShowDialogAgainChecked: Boolean = false,
            @get:PiiSafe.Hide
            val folders: List<RemoteFolder> = emptyList(),
            val selectedFolder: RemoteFolder? = folders.firstOrNull(),
            @get:PiiSafe.Hide
            val errorMessage: String? = null,
            @get:PiiSafe.Hide
            val lookupFailure: LookupFailure? = null,
            val isSaving: Boolean = false,
            internal val attempt: Long = 0,
        ) : State {
            data class LookupFailure(val detail: String?)
        }

        data class CreateArchiveFolder(
            val folderName: String,
            override val isDoNotShowDialogAgainChecked: Boolean = false,
            val syncingMessage: String? = null,
            val errorMessage: String? = null,
            // Distinguish identical retries even when StateFlow conflates a fast failure.
            internal val attempt: Long = 0,
            internal val progress: Int = if (syncingMessage.isNullOrBlank()) 0 else 1,
        ) : State
    }

    sealed interface Event {
        data object MoveNext : Event
        data object OnDoneClicked : Event
        data object OnDismissClicked : Event
        @PiiSafe.HasPii
        data class OnFolderSelected(val folder: RemoteFolder) : Event
        data class OnCreateFolderClicked(val newFolderName: String) : Event
        data class OnDoNotShowDialogAgainChanged(val isChecked: Boolean) : Event
    }

    sealed interface Effect {
        data object DismissDialog : Effect
    }
}

interface SetupArchiveFolderDialogFragmentFactory {
    companion object {
        const val RESULT_CODE_DISMISS_REQUEST_KEY = "SetupArchiveFolderDialogFragmentFactory_dialog_dismiss"
    }

    fun show(accountUuid: String, fragmentManager: FragmentManager)
}
