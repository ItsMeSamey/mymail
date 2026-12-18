package app.smallthings.email.legacy.ui.managefolders

import app.smallthings.email.piisafe.annotation.PiiSafe

import app.smallthings.email.legacy.controller.HeldMailAction
import app.smallthings.email.legacy.controller.HeldDiscardResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.LiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.liveData
import androidx.lifecycle.viewModelScope
import app.smallthings.email.legacy.controller.MessagingController
import app.smallthings.email.legacy.helper.SingleLiveEvent
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.FolderType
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

    private var clearableFolder: Pair<AccountId, Long>? = null
    val showClearFolderInMenu: Boolean get() = clearableFolder != null

    fun getFolderSettingsLiveData(accountId: AccountId, folderId: Long): LiveData<FolderSettingsResult> {
        return folderSettingsLiveData ?: createFolderSettingsLiveData(accountId, folderId).also {
            folderSettingsLiveData = it
        }
    }

    private fun createFolderSettingsLiveData(
        accountId: AccountId,
        folderId: Long,
    ): LiveData<FolderSettingsResult> {
        var current: FolderSettingsData? = null
        return liveData(context = viewModelScope.coroutineContext, timeoutInMs = 0L) {
            folderSettingsWriter.observe(accountId, folderId) { details ->
                if (details == null) {
                    current = null
                    clearableFolder = null
                    Log.w(TAG, "Folder with ID $folderId not found")
                    emit(FolderNotFound)
                } else {
                    clearableFolder = if (details.folder.canClearLocalMessages()) accountId to folderId else null
                    val previous = current
                    val dataStore = previous?.dataStore ?: FolderSettingsDataStore(folderSettingsWriter, accountId, details)
                    dataStore.refresh(details)
                    if (previous?.folder != details.folder) {
                        val data = FolderSettingsData(details.folder, dataStore)
                        current = data
                        emit(data)
                    }
                }
            }
        }
    }

    fun showClearFolderConfirmationDialog() {
        if (showClearFolderInMenu) sendActionEvent(Action.ShowClearFolderConfirmationDialog)
    }

    fun onClearFolderConfirmation(accountId: AccountId, folderId: Long) {
        if (clearableFolder == (accountId to folderId)) messagingController.clearFolder(accountId, folderId)
    }

    val heldActions = MutableLiveData<List<HeldMailAction>>()
    private var listing: Job? = null

    fun refreshHeldActions(accountId: AccountId, folderId: Long) {
        listing?.cancel()
        listing = viewModelScope.launch {
            try {
                heldActions.value = withContext(Dispatchers.IO) { messagingController.heldMailActions(accountId, folderId) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                heldActions.value = emptyList()
                sendActionEvent(Action.ReviewUnavailable)
            }
        }
    }

    fun discardHeldAction(accountId: AccountId, folderId: Long, key: HeldMailAction.Key) {
        viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) { messagingController.discardHeldMailAction(accountId, folderId, key) }
                if (result == HeldDiscardResult.CHANGED) sendActionEvent(Action.ReviewChanged)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                sendActionEvent(Action.ReviewUnavailable)
            }
            refreshHeldActions(accountId, folderId)
        }
    }

    fun getActionEvents(): LiveData<Action> = actionLiveData

    private fun sendActionEvent(action: Action) {
        actionLiveData.value = action
    }
}

internal fun Folder.canClearLocalMessages(): Boolean = id != NO_FOLDER_ID && type != FolderType.OUTBOX

internal sealed class FolderSettingsResult
internal object FolderNotFound : FolderSettingsResult()
@PiiSafe.HasPii
internal data class FolderSettingsData(val folder: Folder, val dataStore: FolderSettingsDataStore) : FolderSettingsResult()

sealed class Action {
    object ShowClearFolderConfirmationDialog : Action()
    object ReviewUnavailable : Action()
    object ReviewChanged : Action()
}
