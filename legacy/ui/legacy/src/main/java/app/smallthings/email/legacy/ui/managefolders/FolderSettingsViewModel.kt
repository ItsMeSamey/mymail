package app.smallthings.email.legacy.ui.managefolders

import androidx.lifecycle.LiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.liveData
import androidx.lifecycle.viewModelScope
import app.smallthings.email.legacy.controller.MessagingController
import app.smallthings.email.legacy.helper.SingleLiveEvent
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.api.Folder
import app.smallthings.email.legacy.logging.Log

private const val TAG = "FolderSettingsViewModel"

private const val NO_FOLDER_ID = 0L

internal class FolderSettingsViewModel(
    private val folderSettingsWriter: FolderSettingsWriter,
    private val messagingController: MessagingController,
) : ViewModel() {
    private val actionLiveData = SingleLiveEvent<Action>()
    private var folderSettingsLiveData: LiveData<FolderSettingsResult>? = null

    var showClearFolderInMenu = false
        private set

    fun getFolderSettingsLiveData(accountId: AccountId, folderId: Long): LiveData<FolderSettingsResult> {
        return folderSettingsLiveData ?: createFolderSettingsLiveData(accountId, folderId).also {
            folderSettingsLiveData = it
        }
    }

    private fun createFolderSettingsLiveData(
        accountId: AccountId,
        folderId: Long,
    ): LiveData<FolderSettingsResult> {
        return liveData(context = viewModelScope.coroutineContext) {
            val folderDetails = folderSettingsWriter.load(accountId, folderId)
            if (folderDetails == null) {
                Log.w(TAG, "Folder with ID $folderId not found")
                emit(FolderNotFound)
                return@liveData
            }

            showClearFolderInMenu = folderId != NO_FOLDER_ID

            val folderSettingsData = FolderSettingsData(
                folder = folderDetails.folder,
                dataStore = FolderSettingsDataStore(folderSettingsWriter, accountId, folderDetails),
            )
            emit(folderSettingsData)
        }
    }

    fun showClearFolderConfirmationDialog() {
        sendActionEvent(Action.ShowClearFolderConfirmationDialog)
    }

    fun onClearFolderConfirmation(accountId: AccountId, folderId: Long) {
        if (folderId != NO_FOLDER_ID) messagingController.clearFolder(accountId, folderId)
    }

    fun getActionEvents(): LiveData<Action> = actionLiveData

    private fun sendActionEvent(action: Action) {
        actionLiveData.value = action
    }
}

internal sealed class FolderSettingsResult
internal object FolderNotFound : FolderSettingsResult()
internal data class FolderSettingsData(val folder: Folder, val dataStore: FolderSettingsDataStore) : FolderSettingsResult()

sealed class Action {
    object ShowClearFolderConfirmationDialog : Action()
}
