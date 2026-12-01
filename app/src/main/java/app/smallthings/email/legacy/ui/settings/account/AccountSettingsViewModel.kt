package app.smallthings.email.legacy.ui.settings.account

import app.smallthings.email.piisafe.annotation.PiiSafe

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.asLiveData
import androidx.lifecycle.viewModelScope
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.legacy.mailstore.SpecialFolderSelectionStrategy
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.thunderbird.components.core.outcome.fold
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.mail.folder.api.RemoteFolder
import app.smallthings.email.feature.mail.folder.api.data.repository.RemoteFolderQueryRepository

class AccountSettingsViewModel(
    private val accountManager: LegacyAccountManager,
    private val remoteFolderQueryRepository: RemoteFolderQueryRepository,
    private val specialFolderSelectionStrategy: SpecialFolderSelectionStrategy,
    private val backgroundDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    val accounts = accountManager.observeAll().asLiveData()
    private var accountId: AccountId? = null
    private var accountObservation: Job? = null
    private var accountLiveData = MutableLiveData<LegacyAccount?>()
    private val folderState = MutableStateFlow<RemoteFolderLoadState>(RemoteFolderLoadState.Loading)
    private val folders = folderState.asStateFlow()
    private var folderAccountId: AccountId? = null
    private var folderLoad: Job? = null

    fun getAccount(accountId: AccountId): LiveData<LegacyAccount?> {
        if (this.accountId != accountId) {
            this.accountId = accountId
            accountObservation?.cancel()
            val requestedAccount = MutableLiveData<LegacyAccount?>()
            accountLiveData = requestedAccount
            accountObservation = viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
                accountManager.observeById(accountId).collect { account ->
                    requestedAccount.value = account
                }
            }
        }

        return accountLiveData
    }

    /**
     * Returns the cached [LegacyAccount] if possible. Otherwise does a blocking load because
     * `PreferenceFragmentCompat` doesn't support asynchronous preference loading.
     */
    fun getAccountBlocking(accountId: AccountId): LegacyAccount {
        return accountLiveData.value?.takeIf { it.id == accountId }
            ?: accountManager.findById(accountId)
            ?: error("Account $accountId not found")
    }

    internal fun openFolders(accountId: AccountId): StateFlow<RemoteFolderLoadState> {
        folderLoad?.cancel()
        folderAccountId = accountId
        loadFolders(accountId)
        return folders
    }

    internal fun retryFolders(accountId: AccountId) {
        if (folderAccountId == accountId && folderState.value == RemoteFolderLoadState.Failed) {
            loadFolders(accountId)
        }
    }

    private fun loadFolders(accountId: AccountId) {
        folderState.value = RemoteFolderLoadState.Loading
        folderLoad = viewModelScope.launch {
            val nextState = withContext(backgroundDispatcher) {
                try {
                    remoteFolderQueryRepository.getAllByAccountId(accountId).fold(
                        onSuccess = { folders ->
                            val sorted = folders.sortedWith(
                                compareByDescending<RemoteFolder> { it.type == FolderType.INBOX }
                                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name },
                            )
                            RemoteFolderLoadState.Loaded(RemoteFolderInfo(sorted, getAutomaticSpecialFolders(sorted)))
                        },
                        onFailure = { RemoteFolderLoadState.Failed },
                    )
                } catch (_: MessagingException) {
                    RemoteFolderLoadState.Failed
                }
            }
            if (folderAccountId == accountId) folderState.value = nextState
        }
    }

    private fun getAutomaticSpecialFolders(folders: List<RemoteFolder>): Map<FolderType, RemoteFolder?> {
        return mapOf(
            FolderType.ARCHIVE to specialFolderSelectionStrategy.selectSpecialFolder(folders, FolderType.ARCHIVE),
            FolderType.DRAFTS to specialFolderSelectionStrategy.selectSpecialFolder(folders, FolderType.DRAFTS),
            FolderType.SENT to specialFolderSelectionStrategy.selectSpecialFolder(folders, FolderType.SENT),
            FolderType.SPAM to specialFolderSelectionStrategy.selectSpecialFolder(folders, FolderType.SPAM),
            FolderType.TRASH to specialFolderSelectionStrategy.selectSpecialFolder(folders, FolderType.TRASH),
        )
    }
}

internal sealed interface RemoteFolderLoadState {
    data object Loading : RemoteFolderLoadState
    data object Failed : RemoteFolderLoadState
    @PiiSafe.HasPii
    data class Loaded(val info: RemoteFolderInfo) : RemoteFolderLoadState
}

@PiiSafe.HasPii
data class RemoteFolderInfo(
    @get:PiiSafe.Hide
    val folders: List<RemoteFolder>,
    @get:PiiSafe.Hide
    val automaticSpecialFolders: Map<FolderType, RemoteFolder?>,
)
