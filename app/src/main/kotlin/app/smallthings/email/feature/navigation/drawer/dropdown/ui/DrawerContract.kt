package app.smallthings.email.feature.navigation.drawer.dropdown.ui

import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import app.smallthings.email.core.ui.contract.mvi.UnidirectionalViewModel
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.FolderRole
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.DisplayAccount
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.DisplayFolder

internal interface DrawerContract {

    interface ViewModel : UnidirectionalViewModel<State, Event, Effect>

    data class State(
        val accounts: ImmutableList<DisplayAccount> = persistentListOf(),
        val selectedAccountId: AccountId? = null,
        val folders: ImmutableList<DisplayFolder> = persistentListOf(),
        val selectedFolderId: String? = null,
        val selectedFolder: DisplayFolder? = null,
    )

    sealed interface Event {
        data class SelectAccount(val accountId: AccountId?) : Event
        data class SelectFolder(val folderId: String?) : Event
        data class OnAccountClick(val account: DisplayAccount) : Event
        data class OnFolderClick(val folder: DisplayFolder) : Event
        data class OnManageFoldersClick(
            val accountId: AccountId,
            val sourceAccountId: AccountId = accountId,
        ) : Event
        data object OnAddAccountClick : Event
    }

    sealed interface Effect {
        data class OpenAccount(val accountId: AccountId) : Effect
        data class OpenFolder(val accountId: AccountId, val folderId: Long) : Effect
        data class OpenUnifiedFolder(val role: FolderRole) : Effect
        data class OpenManageFolders(val accountId: AccountId) : Effect
        data object OpenAddAccount : Effect
        data object CloseDrawer : Effect
    }
}
