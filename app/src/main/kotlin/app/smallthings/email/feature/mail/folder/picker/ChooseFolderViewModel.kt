package app.smallthings.email.legacy.ui.choosefolder

import androidx.lifecycle.LiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.asLiveData
import androidx.lifecycle.viewModelScope
import app.smallthings.email.feature.mail.folder.display.MailDisplayFolder
import app.smallthings.email.compat.legacy.ui.folder.DisplayFolderRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.launch
import app.smallthings.email.feature.account.AccountId

@OptIn(ExperimentalCoroutinesApi::class)
class ChooseFolderViewModel(
    private val folderRepository: DisplayFolderRepository,
) : ViewModel() {
    private val inputFlow = MutableSharedFlow<DisplayMode>(replay = 1)
    private val foldersFlow = inputFlow
        .flatMapLatest { (account, showHiddenFolders) ->
            folderRepository.getDisplayFoldersFlow(account, showHiddenFolders)
        }

    var isShowHiddenFolders: Boolean = false
        private set

    fun getFolders(): LiveData<List<MailDisplayFolder>> {
        return foldersFlow.asLiveData()
    }

    fun setDisplayMode(accountId: AccountId, showHiddenFolders: Boolean) {
        isShowHiddenFolders = showHiddenFolders
        viewModelScope.launch {
            inputFlow.emit(DisplayMode(accountId, showHiddenFolders))
        }
    }
}

private data class DisplayMode(val accountId: AccountId, val showHiddenFolders: Boolean)
