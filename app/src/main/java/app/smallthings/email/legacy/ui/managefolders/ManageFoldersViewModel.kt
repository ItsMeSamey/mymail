package app.smallthings.email.legacy.ui.managefolders

import androidx.lifecycle.LiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.asLiveData
import app.smallthings.email.compat.legacy.ui.folder.DisplayFolder
import app.smallthings.email.compat.legacy.ui.folder.DisplayFolderRepository
import app.smallthings.email.feature.account.AccountId

class ManageFoldersViewModel(
    private val folderRepository: DisplayFolderRepository,
) : ViewModel() {
    fun getFolders(accountId: AccountId): LiveData<List<DisplayFolder>> {
        return folderRepository.getDisplayFoldersFlow(accountId, includeHiddenFolders = true).asLiveData()
    }
}
