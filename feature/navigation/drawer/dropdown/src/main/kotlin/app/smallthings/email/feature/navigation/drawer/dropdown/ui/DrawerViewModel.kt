package app.smallthings.email.feature.navigation.drawer.dropdown.ui

import androidx.lifecycle.viewModelScope
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.smallthings.email.core.ui.contract.mvi.BaseViewModel
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.DomainContract.UseCase
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.DisplayAccount
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.DisplayFolder
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.DisplayTreeFolder
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.MailDisplayAccount
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.MailDisplayFolder
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.UnifiedDisplayFolder
import app.smallthings.email.feature.navigation.drawer.dropdown.ui.DrawerContract.Effect
import app.smallthings.email.feature.navigation.drawer.dropdown.ui.DrawerContract.Event
import app.smallthings.email.feature.navigation.drawer.dropdown.ui.DrawerContract.State
import app.smallthings.email.feature.navigation.drawer.dropdown.ui.DrawerContract.ViewModel

@Suppress("MagicNumber", "TooManyFunctions")
internal class DrawerViewModel(
    private val getDrawerConfig: UseCase.GetDrawerConfig,
    private val getDisplayAccounts: UseCase.GetDisplayAccounts,
    private val getDisplayFoldersForAccount: UseCase.GetDisplayFoldersForAccount,
    private val getDisplayTreeFolder: UseCase.GetDisplayTreeFolder,
    private val syncAccount: UseCase.SyncAccount,
    private val syncAllAccounts: UseCase.SyncAllAccounts,
    private val maxNestingLevel: Int = 2,
    initialState: State = State(),
    private val folderTreeDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : BaseViewModel<State, Event, Effect>(
    initialState = initialState,
),
    ViewModel {

    init {
        viewModelScope.launch {
            getDrawerConfig().collectLatest { config ->
                updateState {
                    it.copy(config = config)
                }
            }
        }

        viewModelScope.launch {
            loadAccounts()
        }

        viewModelScope.launch {
            loadFolders()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun loadAccounts() {
        state.map { it.config.showUnifiedFolders }
            .distinctUntilChanged()
            .flatMapLatest { showUnifiedFolders ->
                getDisplayAccounts(showUnifiedFolders)
            }.collectLatest { accounts ->
                updateAccounts(accounts)
            }
    }

    private fun updateAccounts(accounts: List<DisplayAccount>) {
        updateState { current ->
            val selected = accounts.find { it.id == current.selectedAccountId } ?: accounts.firstOrNull()
            current.withSelectedAccount(selected?.id).copy(accounts = accounts.toImmutableList())
        }
    }

    private suspend fun loadFolders() {
        state.map { it.selectedAccountId }
            .distinctUntilChanged()
            .collectLatest { accountId ->
                if (accountId == null) return@collectLatest
                getDisplayFoldersForAccount(accountId).collectLatest { folders ->
                    val tree = withContext(folderTreeDispatcher) {
                        getDisplayTreeFolder(folders, maxNestingLevel)
                    }
                    updateFolders(accountId, folders, tree)
                }
            }
    }

    private fun updateFolders(accountId: AccountId, displayFolders: List<DisplayFolder>, rootFolder: DisplayTreeFolder) {
        updateState { current ->
            if (current.selectedAccountId != accountId) return@updateState current
            val selectedFolder = displayFolders.find { it.folderId == current.selectedFolderId }
                ?: findFolderById(rootFolder, current.selectedFolderId)
                ?: displayFolders.firstOrNull()
                ?: rootFolder.children.firstOrNull()?.displayFolder
            current.copy(
                rootFolder = rootFolder,
                folders = displayFolders.toImmutableList(),
                selectedFolderId = selectedFolder?.folderId,
                selectedFolder = selectedFolder,
            )
        }
    }

    private fun State.withSelectedAccount(accountId: AccountId?): State {
        if (accountId == selectedAccountId) return this
        // The selection ID may already target the new mailbox while its folders are loading.
        return copy(
            selectedAccountId = accountId,
            rootFolder = State.EMPTY_FOLDER_TREE,
            folders = persistentListOf(),
            selectedFolder = null,
        )
    }

    /**
     * Recursively searches for a folder with the given ID in the DisplayTreeFolder hierarchy.
     */
    private fun findFolderById(treeFolder: DisplayTreeFolder, folderId: String?): DisplayFolder? {
        if (folderId == null) return null

        return if (treeFolder.displayFolder?.folderId == folderId) {
            treeFolder.displayFolder
        } else {
            // Recursively search in children
            var folder: DisplayFolder? = null
            for (child in treeFolder.children) {
                val found = findFolderById(child, folderId)
                if (found != null) {
                    folder = found
                    break
                }
            }

            folder
        }
    }

    override fun event(event: Event) {
        when (event) {
            is Event.SelectAccount -> selectAccount(event.accountId)

            is Event.SelectFolder -> selectFolder(event.folderId)

            is Event.OnAccountClick -> openAccount(event.account)

            is Event.OnFolderClick -> openFolder(event.folder)

            is Event.OnAccountViewClick -> {
                openAccount(
                    state.value.accounts.nextOrFirst(event.account),
                )
            }

            Event.OnAccountSelectorClick -> {
                updateState {
                    it.copy(
                        showAccountSelection = !it.showAccountSelection,
                        showAccountSelector = !it.showAccountSelector,
                    )
                }
            }

            is Event.OnManageFoldersClick -> {
                val current = state.value
                if (!current.showAccountSelection && current.selectedAccountId == event.accountId &&
                    current.accounts.any { it is MailDisplayAccount && it.id == event.accountId }
                ) {
                    emitEffect(Effect.OpenManageFolders(event.accountId))
                }
            }

            Event.OnSettingsClick -> emitEffect(Effect.OpenSettings)

            Event.OnSyncAccount -> onSyncAccount()

            Event.OnSyncAllAccounts -> onSyncAllAccounts()

            Event.OnAddAccountClick -> emitEffect(Effect.OpenAddAccount)
        }
    }

    private fun selectAccount(accountId: AccountId?) {
        if (accountId != state.value.selectedAccountId) {
            updateState {
                it.withSelectedAccount(accountId).copy(showAccountSelection = false)
            }
        }
    }

    private fun selectFolder(folderId: String?) {
        // Find the folder with the given ID
        val folder = folderId?.let {
            state.value.folders.find { it.folderId == folderId }
                // If not found, try to find it in the tree hierarchy
                ?: findFolderById(state.value.rootFolder, folderId)
        }

        updateState {
            it.copy(
                selectedFolderId = folderId,
                selectedFolder = folder,
            )
        }
    }

    private fun openAccount(account: DisplayAccount?) {
        if (account == null) return
        emitEffect(Effect.OpenAccount(account.id))
        updateState { it.copy(showAccountSelection = false) }
        if (account is MailDisplayAccount && account.hasAutoExpandFolder) {
            emitEffect(Effect.CloseDrawer)
        }
    }

    private fun ImmutableList<DisplayAccount>.nextOrFirst(account: DisplayAccount): DisplayAccount? {
        val index = indexOf(account)
        return if (index == -1) {
            null
        } else if (index == size - 1) {
            get(0)
        } else {
            get(index + 1)
        }
    }

    private fun openFolder(folder: DisplayFolder) {
        // A view can still deliver a click before it observes an account switch.
        if (state.value.folders.none { it.folderId == folder.folderId }) return
        // Update the selected type ID in the state
        selectFolder(folder.folderId)

        if (folder is MailDisplayFolder) {
            emitEffect(
                Effect.OpenFolder(
                    accountId = folder.accountId,
                    folderId = folder.folder.id,
                ),
            )
        } else if (folder is UnifiedDisplayFolder) {
            emitEffect(Effect.OpenUnifiedFolder(folder.role))
        }

        emitEffect(Effect.CloseDrawer)
    }

    private fun onSyncAccount() {
        if (state.value.isLoading || state.value.selectedAccountId == null) return

        viewModelScope.launch {
            updateState {
                it.copy(isLoading = true)
            }

            state.value.selectedAccountId?.let { syncAccount(it).collect() }

            updateState {
                it.copy(isLoading = false)
            }
        }
    }

    private fun onSyncAllAccounts() {
        if (state.value.isLoading) return

        viewModelScope.launch {
            updateState {
                it.copy(isLoading = true)
            }

            syncAllAccounts().collect()

            updateState {
                it.copy(isLoading = false)
            }
        }
    }
}
