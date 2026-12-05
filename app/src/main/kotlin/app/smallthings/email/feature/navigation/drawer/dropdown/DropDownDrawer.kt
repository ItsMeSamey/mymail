package app.smallthings.email.feature.navigation.drawer.dropdown

import app.smallthings.email.core.ui.theme.api.MailChoiceDropdown
import android.os.Bundle
import android.widget.FrameLayout
import app.smallthings.email.feature.navigation.drawer.dropdown.ui.HomeFolderRail
import android.view.View
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.accessibility.AccessibilityNodeProviderCompat
import androidx.appcompat.app.AppCompatActivity
import app.smallthings.email.feature.account.avatar.ui.AvatarSize
import app.smallthings.email.feature.account.avatar.ui.NativeAvatarView
import app.smallthings.email.feature.account.avatar.ui.bindChoice
import app.smallthings.email.feature.account.avatar.ui.choiceAvatarPalette
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.MailDisplayAccount
import app.smallthings.email.legacy.ui.base.toolbar.NativeMailToolbar
import app.smallthings.email.feature.navigation.drawer.dropdown.ui.HomeFolderMenu
import app.smallthings.email.feature.navigation.drawer.dropdown.ui.HomeAccountMenu
import app.smallthings.email.feature.navigation.drawer.dropdown.ui.selectedAccountLabel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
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
    private val openAddAccount: () -> Unit,
    private val toolbar: NativeMailToolbar,
    onChooserVisibilityChanged: (Boolean) -> Unit = {},
) : NavigationDrawer, KoinComponent {

    private val viewModel: DrawerViewModel = parent.getViewModel()
    private val accountMenu = HomeAccountMenu(toolbar.navigationAnchor, { viewModel.state.value },
        MailChoiceDropdown(toolbar.navigationAnchor, onVisibilityChanged = onChooserVisibilityChanged), viewModel::event)
    private val folderMenu = HomeFolderMenu(toolbar.folderAnchor, viewModel, MailChoiceDropdown(toolbar.folderAnchor, onVisibilityChanged = onChooserVisibilityChanged))
    private val accountAnchor = HomeMenuAnchor(toolbar.accountAccessibilityAnchor) { accountMenu.isShowing }
    private val folderAnchor = HomeMenuAnchor(toolbar.folderAnchor) { folderMenu.isShowing }
    private var folderRail: HomeFolderRail? = null
    private var homeActive = false
    private var presentedAccount: MailDisplayAccount? = null
    private var avatar: NativeAvatarView? = null
    private val drawerState = MutableStateFlow(FolderDrawerState())

    init {
        parent.lifecycle.addObserver(LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) close()
        })
        parent.lifecycleScope.launch {
            parent.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.state.collect {
                        if (homeActive) bindAvatar(it)
                        accountMenu.bind(it)
                        folderMenu.bind(it)
                        if (homeActive) folderRail?.bind(it)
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
        accountAnchor.setSelection(parent.selectedAccountLabel(state))
        val mail = state.accounts.firstOrNull { it.id == state.selectedAccountId } as? MailDisplayAccount
        if (mail?.avatar == presentedAccount?.avatar && mail?.color == presentedAccount?.color) return
        presentedAccount = mail
        if (mail == null) {
            toolbar.setNavigationAvatar(null)
            avatar = null
        } else {
            val current = avatar
            val next = current ?: NativeAvatarView.forChoice(parent)
            next.bindChoice(mail.avatar, mail.color, parent.choiceAvatarPalette(), AvatarSize.MEDIUM)
            if (current == null) {
                avatar = next
                toolbar.setNavigationAvatar(next)
            }
        }
    }

    fun attachFolderRail(host: FrameLayout) {
        if (folderRail?.parent === host) return
        detachFolderRail()
        folderRail = HomeFolderRail(parent, viewModel).also { rail ->
            host.addView(rail)
            rail.visibility = if (homeActive) View.VISIBLE else View.GONE
            if (homeActive) rail.bind(viewModel.state.value)
        }
    }

    fun detachFolderRail() {
        val rail = folderRail ?: return
        folderRail = null
        (rail.parent as? FrameLayout)?.removeView(rail)
    }

    override fun lock() {
        folderRail?.visibility = View.GONE
        homeActive = false
        accountAnchor.unbind()
        folderAnchor.unbind()
        toolbar.setNavigationAvatar(null)
        presentedAccount = null
        avatar = null
        close()
        toolbar.setFolderClickListener(null)
    }

    override fun unlock() {
        homeActive = true
        folderRail?.apply {
            visibility = View.VISIBLE
            bind(viewModel.state.value)
        }
        accountAnchor.bind()
        folderAnchor.bind()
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

/** Adds menu state to the existing node, retaining its native role and click action. */
internal class HomeMenuAnchor(private val view: View, private val isShowing: () -> Boolean) {
    private var delegate: AccessibilityDelegateCompat? = null
    private var original: AccessibilityDelegateCompat? = null

    fun bind() {
        if (delegate != null) return
        val installed = ViewCompat.getAccessibilityDelegate(view)
        original = installed
        val hostDelegate = installed ?: AccessibilityDelegateCompat()
        delegate = object : AccessibilityDelegateCompat() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfoCompat) {
                hostDelegate.onInitializeAccessibilityNodeInfo(host, info)
                info.setCanOpenPopup(true)
                info.expandedState = if (isShowing()) AccessibilityNodeInfoCompat.EXPANDED_STATE_FULL
                    else AccessibilityNodeInfoCompat.EXPANDED_STATE_COLLAPSED
            }

            override fun performAccessibilityAction(host: View, action: Int, args: Bundle?): Boolean =
                hostDelegate.performAccessibilityAction(host, action, args)

            override fun getAccessibilityNodeProvider(host: View): AccessibilityNodeProviderCompat? =
                hostDelegate.getAccessibilityNodeProvider(host)
        }.also { ViewCompat.setAccessibilityDelegate(view, it) }
    }

    fun setSelection(label: String?) {
        if (ViewCompat.getStateDescription(view) != label) ViewCompat.setStateDescription(view, label)
    }

    fun unbind() {
        if (delegate == null) return
        setSelection(null)
        ViewCompat.setAccessibilityDelegate(view, original)
        delegate = null
        original = null
    }
}
