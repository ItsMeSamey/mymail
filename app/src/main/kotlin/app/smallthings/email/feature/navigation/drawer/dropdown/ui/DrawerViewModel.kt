package app.smallthings.email.feature.navigation.drawer.dropdown.ui

import androidx.lifecycle.viewModelScope
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import app.smallthings.email.core.ui.contract.mvi.BaseViewModel
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.DomainContract.UseCase
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.DisplayAccount
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.DisplayFolder
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.MailDisplayAccount
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.MailDisplayFolder
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.UnifiedDisplayFolder
import app.smallthings.email.feature.navigation.drawer.dropdown.ui.DrawerContract.Effect
import app.smallthings.email.feature.navigation.drawer.dropdown.ui.DrawerContract.Event
import app.smallthings.email.feature.navigation.drawer.dropdown.ui.DrawerContract.State
import app.smallthings.email.feature.navigation.drawer.dropdown.ui.DrawerContract.ViewModel

@Suppress("TooManyFunctions")
internal class DrawerViewModel(
    private val getDisplayAccounts: UseCase.GetDisplayAccounts,
    private val getDisplayFoldersForAccount: UseCase.GetDisplayFoldersForAccount,
    initialState: State = State(),
) : BaseViewModel<State, Event, Effect>(
    initialState = initialState,
),
    ViewModel {

    init {
        viewModelScope.launch {
            loadAccounts()
        }

        viewModelScope.launch {
            loadFolders()
        }
    }

    private suspend fun loadAccounts() {
        getDisplayAccounts().collectLatest(::updateAccounts)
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
                    updateFolders(accountId, folders)
                }
            }
    }

    private fun updateFolders(accountId: AccountId, displayFolders: List<DisplayFolder>) {
        updateState { current ->
            if (current.selectedAccountId != accountId) return@updateState current
            val selectedFolder = displayFolders.find { it.folderId == current.selectedFolderId }
                ?: displayFolders.firstOrNull()
            current.copy(
                folders = displayFolders.toImmutableList(),
                // Empty snapshots can precede the first folder publication for a new account.
                selectedFolderId = selectedFolder?.folderId ?: current.selectedFolderId.takeIf { current.selectedFolder == null },
                selectedFolder = selectedFolder,
            )
        }
    }

    private fun State.withSelectedAccount(accountId: AccountId?): State {
        if (accountId == selectedAccountId) return this
        // The selection ID may already target the new mailbox while its folders are loading.
        return copy(
            selectedAccountId = accountId,
            folders = persistentListOf(),
            selectedFolder = null,
        )
    }

    override fun event(event: Event) {
        when (event) {
            is Event.SelectAccount -> selectAccount(event.accountId)

            is Event.SelectFolder -> selectFolder(event.folderId)

            is Event.OnAccountClick -> openAccount(event.account)

            is Event.OnFolderClick -> openFolder(event.folder)

            is Event.OnManageFoldersClick -> {
                val current = state.value
                if (current.selectedAccountId == event.sourceAccountId &&
                    current.manageableAccounts().any { it.id == event.accountId }
                ) {
                    emitEffect(Effect.OpenManageFolders(event.accountId))
                }
            }

            Event.OnAddAccountClick -> emitEffect(Effect.OpenAddAccount)
        }
    }

    private fun selectAccount(accountId: AccountId?) {
        if (accountId != state.value.selectedAccountId) {
            updateState {
                it.withSelectedAccount(accountId)
            }
        }
    }

    private fun selectFolder(folderId: String?) {
        updateState { current ->
            current.copy(
                selectedFolderId = folderId,
                selectedFolder = current.folders.find { it.folderId == folderId },
            )
        }
    }

    private fun openAccount(displayed: DisplayAccount) {
        val account = state.value.accounts.firstOrNull { it.id == displayed.id } ?: return
        emitEffect(Effect.OpenAccount(account.id))
        if (account is MailDisplayAccount && account.hasAutoExpandFolder) {
            emitEffect(Effect.CloseDrawer)
        }
    }

    private fun openFolder(displayed: DisplayFolder) {
        // A view can still deliver a click before it observes an account switch.
        val folder = state.value.folders.find { it.folderId == displayed.folderId } ?: return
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
}
