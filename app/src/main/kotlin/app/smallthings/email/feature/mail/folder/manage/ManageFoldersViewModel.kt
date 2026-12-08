package app.smallthings.email.legacy.ui.managefolders

import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.switchMap
import androidx.lifecycle.LiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.asLiveData
import app.smallthings.email.feature.mail.folder.display.MailDisplayFolder
import app.smallthings.email.compat.legacy.ui.folder.DisplayFolderRepository
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.piisafe.annotation.PiiSafe

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart

internal sealed interface DisplayFolderLoad {
    data object Loading : DisplayFolderLoad
    data object Failed : DisplayFolderLoad
    @PiiSafe.HasPii
    data class Loaded(@get:PiiSafe.Hide val folders: List<MailDisplayFolder>) : DisplayFolderLoad
}

class ManageFoldersViewModel(
    private val folderRepository: DisplayFolderRepository,
) : ViewModel() {
    private val load = MutableLiveData(Unit)

    internal fun getFolders(accountId: AccountId): LiveData<DisplayFolderLoad> = load.switchMap {
        folderRepository.getDisplayFoldersFlow(accountId, includeHiddenFolders = true)
            .map<List<MailDisplayFolder>, DisplayFolderLoad> { DisplayFolderLoad.Loaded(it) }
            .onStart { emit(DisplayFolderLoad.Loading) }
            .catch { failure ->
                if (failure !is Exception || failure is CancellationException) throw failure
                emit(DisplayFolderLoad.Failed)
            }
            .asLiveData()
    }

    internal fun retryFolders() {
        load.value = Unit
    }
}
