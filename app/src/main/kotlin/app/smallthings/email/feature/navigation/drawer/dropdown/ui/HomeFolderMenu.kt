package app.smallthings.email.feature.navigation.drawer.dropdown.ui

import android.annotation.SuppressLint
import android.view.Menu
import android.view.View
import androidx.appcompat.view.menu.MenuBuilder
import app.smallthings.email.android.R
import app.smallthings.email.compat.core.ui.legacy.designsystem.atom.icon.Icons
import app.smallthings.email.compat.legacy.ui.folder.FolderNameFormatter
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.MailDisplayAccount
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.MailDisplayFolder
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.UnifiedDisplayAccount
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.UnifiedDisplayFolder
import app.smallthings.email.legacy.ui.base.toolbar.NativeMailMenu

internal fun DrawerContract.State.manageableAccounts(): List<MailDisplayAccount> =
    when (val selected = accounts.find { it.id == selectedAccountId }) {
        is MailDisplayAccount -> listOf(selected)
        is UnifiedDisplayAccount -> accounts.filterIsInstance<MailDisplayAccount>()
        null -> emptyList()
    }

@SuppressLint("RestrictedApi") // AppCompat supplies the menu model for the shared native panel.
internal class HomeFolderMenu(
    private val anchor: View,
    private val viewModel: DrawerViewModel,
) : AutoCloseable {
    private var popup: NativeMailMenu? = null
    private var snapshot: DrawerContract.State? = null
    val isShowing: Boolean get() = popup?.isShowing == true

    fun bind(state: DrawerContract.State) {
        val old = snapshot ?: return
        if (state.selectedAccountId != old.selectedAccountId || state.selectedFolderId != old.selectedFolderId ||
            state.accounts != old.accounts || state.folders != old.folders
        ) close()
    }

    fun show() {
        close()
        val state = viewModel.state.value
        val source = state.selectedAccountId ?: return
        val targets = state.manageableAccounts()
        val context = anchor.context
        val names = FolderNameFormatter(context.resources)
        val menu = MenuBuilder(context)
        var nextId = 1
        for (folder in state.folders) {
            if (folder.accountId != source) continue
            val name = when (folder) {
                is MailDisplayFolder -> if (folder.isPlaceholder) continue else names.displayName(folder.folder)
                is UnifiedDisplayFolder -> context.getString(unifiedName(folder.role))
                else -> continue
            }
            val label = buildString {
                append(name)
                if (folder.unreadMessageCount > 0) append(context.getString(R.string.home_folder_unread_count, folder.unreadMessageCount))
                if (folder.starredMessageCount > 0) append(context.getString(R.string.home_folder_starred_count, folder.starredMessageCount))
            }
            menu.add(R.id.native_menu_single_choice, nextId++, Menu.NONE, label).apply {
                setIcon(folderIcon(folder))
                isCheckable = true
                isChecked = folder.folderId == state.selectedFolderId
                setOnMenuItemClickListener {
                    if (viewModel.state.value.selectedAccountId == source) {
                        viewModel.event(DrawerContract.Event.OnFolderClick(folder))
                    }
                    true
                }
            }
        }
        val manage = R.string.navigation_drawer_dropdown_action_manage_folders
        fun open(account: MailDisplayAccount): Boolean {
            viewModel.event(DrawerContract.Event.OnManageFoldersClick(account.id, source))
            return true
        }
        if (targets.size > 1) {
            val submenu = menu.addSubMenu(Menu.NONE, nextId++, Menu.NONE, manage)
            submenu.item.setIcon(Icons.Outlined.Folder)
            targets.forEach { account ->
                val label = if (targets.count { it.name == account.name } > 1 && account.name != account.email)
                    context.getString(R.string.home_manage_account_label, account.name, account.email) else account.name
                submenu.add(Menu.NONE, nextId++, Menu.NONE, label).setOnMenuItemClickListener { open(account) }
            }
        } else {
            menu.add(Menu.NONE, nextId, Menu.NONE, manage).apply {
                setIcon(Icons.Outlined.Folder)
                isEnabled = targets.isNotEmpty()
                targets.singleOrNull()?.let { account -> setOnMenuItemClickListener { open(account) } }
            }
        }
        snapshot = state
        popup = NativeMailMenu(anchor, menu).also { it.show() }
    }

    override fun close() {
        popup?.close()
        popup = null
        snapshot = null
    }
}
