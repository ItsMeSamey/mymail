package app.smallthings.email.feature.navigation.drawer.dropdown.ui

import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import app.smallthings.email.core.ui.contract.mvi.UnidirectionalViewModel
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.FolderRole
import app.smallthings.email.feature.navigation.drawer.api.NavigationDrawerExternalContract.DrawerConfig
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.DisplayAccount
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.DisplayFolder
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.DisplayTreeFolder

internal interface DrawerContract {

    interface ViewModel : UnidirectionalViewModel<State, Event, Effect>

    data class State(
        val config: DrawerConfig = DrawerConfig(
            showStarredCount = true,
            expandAllFolder = false,
        ),
        val showAccountSelector: Boolean = true,
        val accounts: ImmutableList<DisplayAccount> = persistentListOf(),
        val selectedAccountId: AccountId? = null,
        val rootFolder: DisplayTreeFolder = EMPTY_FOLDER_TREE,
        val folders: ImmutableList<DisplayFolder> = persistentListOf(),
        val selectedFolderId: String? = null,
        val selectedFolder: DisplayFolder? = null,
        val showAccountSelection: Boolean = false,
        val isLoading: Boolean = false,
    ) {
        companion object {
            val EMPTY_FOLDER_TREE = DisplayTreeFolder(
                displayFolder = null,
                displayName = null,
                totalUnreadCount = 0,
                totalStarredCount = 0,
                children = persistentListOf(),
            )
        }
    }

    sealed interface Event {
        data class SelectAccount(val accountId: AccountId?) : Event
        data class SelectFolder(val folderId: String?) : Event
        data class OnAccountClick(val account: DisplayAccount) : Event
        data class OnAccountViewClick(val account: DisplayAccount) : Event
        data class OnFolderClick(val folder: DisplayFolder) : Event
        data object OnAccountSelectorClick : Event
        data class OnManageFoldersClick(
            val accountId: AccountId,
            val sourceAccountId: AccountId = accountId,
        ) : Event
        data object OnSettingsClick : Event
        data object OnSyncAccount : Event
        data object OnSyncAllAccounts : Event
        data object OnAddAccountClick : Event
    }

    sealed interface Effect {
        data class OpenAccount(val accountId: AccountId) : Effect
        data class OpenFolder(val accountId: AccountId, val folderId: Long) : Effect
        data class OpenUnifiedFolder(val role: FolderRole) : Effect
        data class OpenManageFolders(val accountId: AccountId) : Effect
        data object OpenSettings : Effect
        data object OpenAddAccount : Effect
        data object CloseDrawer : Effect
    }
}
