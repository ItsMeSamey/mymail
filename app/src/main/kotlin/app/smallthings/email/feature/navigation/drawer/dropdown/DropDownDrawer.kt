package app.smallthings.email.feature.navigation.drawer.dropdown

import androidx.appcompat.app.AppCompatActivity
import app.smallthings.email.feature.account.avatar.ui.Avatar
import app.smallthings.email.feature.account.avatar.ui.AvatarSize
import app.smallthings.email.feature.account.avatar.ui.NativeAvatarView
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.MailDisplayAccount
import app.smallthings.email.legacy.ui.base.toolbar.NativeMailToolbar
import app.smallthings.email.feature.navigation.drawer.dropdown.ui.HomeFolderMenu
import app.smallthings.email.feature.navigation.drawer.dropdown.ui.HomeAccountMenu
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.UnifiedAccountId
import app.smallthings.email.feature.mail.folder.FolderRole
import app.smallthings.email.feature.navigation.drawer.api.NavigationDrawer
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.UnifiedDisplayFolder
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.createMailDisplayAccountFolderId
import app.smallthings.email.feature.navigation.drawer.dropdown.ui.DrawerViewModel
import app.smallthings.email.feature.navigation.drawer.dropdown.ui.DrawerContract
import org.koin.androidx.viewmodel.ext.android.getViewModel
import org.koin.core.component.KoinComponent

internal data class FolderDrawerState(
    val selectedAccountId: AccountId? = null,
    val selectedFolderId: String? = null,
)

@Suppress("LongParameterList")
class DropDownDrawer(
    override val parent: AppCompatActivity,
    private val openAccount: (accountId: AccountId) -> Unit,
    private val openFolder: (accountId: AccountId, folderId: Long) -> Unit,
    private val openUnifiedFolder: (role: FolderRole) -> Unit,
    private val openManageFolders: (AccountId) -> Unit,
    private val openSettings: () -> Unit,
    private val openAddAccount: () -> Unit,
    private val toolbar: NativeMailToolbar,
) : NavigationDrawer, KoinComponent {

    private val viewModel: DrawerViewModel = parent.getViewModel()
    private val accountMenu = HomeAccountMenu(toolbar.navigationAnchor, { viewModel.state.value }, viewModel::event)
    private val folderMenu = HomeFolderMenu(toolbar.folderAnchor, viewModel)
    private var homeActive = false
    private var presentedAccount: MailDisplayAccount? = null
    private var avatar: NativeAvatarView? = null
    private val drawerState = MutableStateFlow(FolderDrawerState())

    init {
        parent.lifecycleScope.launch {
            parent.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.state.collect {
                        if (homeActive) bindAvatar(it)
                        accountMenu.bind(it)
                        folderMenu.bind(it)
                    }
                }
                launch {
                    drawerState.map { it.selectedAccountId }.distinctUntilChanged().collect {
                        viewModel.event(DrawerContract.Event.SelectAccount(it))
                    }
                }
                launch {
                    drawerState.map { it.selectedFolderId }.distinctUntilChanged().collect {
                        viewModel.event(DrawerContract.Event.SelectFolder(it))
                    }
                }
                launch {
                    viewModel.effect.collect { effect ->
                        when (effect) {
                            is DrawerContract.Effect.OpenAccount -> openAccount(effect.accountId)
                            is DrawerContract.Effect.OpenFolder -> openFolder(effect.accountId, effect.folderId)
                            is DrawerContract.Effect.OpenUnifiedFolder -> openUnifiedFolder(effect.role)
                            is DrawerContract.Effect.OpenManageFolders -> openManageFolders(effect.accountId)
                            DrawerContract.Effect.OpenSettings -> openSettings()
                            DrawerContract.Effect.OpenAddAccount -> openAddAccount()
                            DrawerContract.Effect.CloseDrawer -> close()
                        }
                    }
                }
            }
        }
    }

    override val isOpen: Boolean
        get() = accountMenu.isShowing || folderMenu.isShowing

    override fun selectAccount(accountId: AccountId) {
        close()
        drawerState.update {
            it.copy(selectedAccountId = accountId)
        }
    }

    override fun selectFolder(accountId: AccountId, folderId: Long) {
        close()
        drawerState.update {
            it.copy(
                selectedAccountId = accountId,
                selectedFolderId = createMailDisplayAccountFolderId(accountId, folderId),
            )
        }
    }

    override fun selectUnifiedFolder(role: FolderRole) {
        close()
        drawerState.update {
            it.copy(
                selectedAccountId = UnifiedAccountId,
                selectedFolderId = UnifiedDisplayFolder.idOf(role),
            )
        }
    }

    override fun deselect() {
        drawerState.update {
            it.copy(
                selectedFolderId = null,
            )
        }
    }

    override fun open() {
        folderMenu.close()
        accountMenu.show(viewModel.state.value)
    }

    override fun close() {
        accountMenu.close()
        folderMenu.close()
    }

    private fun bindAvatar(state: DrawerContract.State) {
        val mail = state.accounts.firstOrNull { it.id == state.selectedAccountId } as? MailDisplayAccount
        if (mail?.avatar == presentedAccount?.avatar && mail?.color == presentedAccount?.color) return
        presentedAccount = mail
        if (mail == null) {
            toolbar.setNavigationAvatar(null)
            avatar = null
        } else {
            val current = avatar
            if (current == null) {
                avatar = Avatar(parent, mail.avatar, mail.color, AvatarSize.MEDIUM)
                toolbar.setNavigationAvatar(avatar)
            } else {
                current.bind(mail.avatar, mail.color, AvatarSize.MEDIUM)
            }
        }
    }

    override fun lock() {
        homeActive = false
        toolbar.setNavigationAvatar(null)
        presentedAccount = null
        avatar = null
        close()
        toolbar.setFolderClickListener(null)
    }

    override fun unlock() {
        homeActive = true
        bindAvatar(viewModel.state.value)
        toolbar.setFolderClickListener {
            val requestedAccount = drawerState.value.selectedAccountId
            if (requestedAccount != null && requestedAccount == viewModel.state.value.selectedAccountId) {
                accountMenu.close()
                folderMenu.show()
            }
        }
    }
}
