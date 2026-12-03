package app.smallthings.email.feature.navigation.drawer.dropdown.ui

import app.smallthings.email.core.ui.theme.api.MailChoiceDropdown
import android.annotation.SuppressLint
import android.view.Menu
import android.view.View
import androidx.appcompat.view.menu.MenuBuilder
import app.smallthings.email.android.R
import app.smallthings.email.compat.core.ui.legacy.designsystem.atom.icon.Icons
import app.smallthings.email.compat.legacy.ui.folder.FolderNameFormatter
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.DisplayFolder
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.MailDisplayAccount
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.MailDisplayFolder
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.UnifiedDisplayAccount
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.UnifiedDisplayFolder
import app.smallthings.email.legacy.ui.base.toolbar.NativeMailMenu
import smallthingz.ui.common.DropdownContent
import smallthingz.ui.components.NativeDropdownChoicePresentation
import smallthingz.ui.components.NativeDropdownFooter
import smallthingz.ui.components.NativeDropdownOptionContent

internal fun DrawerContract.State.manageableAccounts(): List<MailDisplayAccount> =
    when (val selected = accounts.find { it.id == selectedAccountId }) {
        is MailDisplayAccount -> listOf(selected)
        is UnifiedDisplayAccount -> accounts.filterIsInstance<MailDisplayAccount>()
        null -> emptyList()
    }

internal fun DrawerContract.State.hasSameFolderMenuTargets(next: DrawerContract.State): Boolean {
    if (selectedAccountId != next.selectedAccountId || folders.size != next.folders.size) return false
    if (folders.indices.any { folders[it].folderId != next.folders[it].folderId }) return false
    val oldAccounts = manageableAccounts()
    val newAccounts = next.manageableAccounts()
    return oldAccounts.size == newAccounts.size && oldAccounts.indices.all {
        val old = oldAccounts[it]
        val new = newAccounts[it]
        old.id == new.id && old.name == new.name && old.email == new.email
    }
}

internal class HomeFolderMenu(
    private val anchor: View,
    private val viewModel: DrawerViewModel,
    private val chooser: MailChoiceDropdown = MailChoiceDropdown(anchor),
) : AutoCloseable {
    private var commands: NativeMailMenu? = null
    private var snapshot: DrawerContract.State? = null
    private var options = emptyMap<String, DisplayFolder>()
    private val names = FolderNameFormatter(anchor.resources)
    val isShowing: Boolean get() = chooser.isShowing || commands?.isShowing == true

    fun bind(state: DrawerContract.State) {
        val old = snapshot ?: return
        if (!isShowing || !old.hasSameFolderMenuTargets(state) || old.selectedFolderId != state.selectedFolderId) {
            close()
            return
        }
        if (chooser.isShowing && old.folders != state.folders) {
            val next = state.options()
            if (options.keys != next.keys || options.any { (id, item) ->
                    val current = next.getValue(id)
                    folderLabel(item) != folderLabel(current) || folderIcon(item) != folderIcon(current)
                }
            ) {
                close()
                return
            }
            options = next
            chooser.refresh()
        }
        snapshot = state
    }

    private fun DrawerContract.State.options(): Map<String, DisplayFolder> = folders.asSequence()
        .filter { it.accountId == selectedAccountId && (it is UnifiedDisplayFolder || it is MailDisplayFolder && !it.isPlaceholder) }
        .associateBy(DisplayFolder::folderId)

    private fun folderLabel(folder: DisplayFolder): String = when (folder) {
        is MailDisplayFolder -> names.displayName(folder.folder)
        is UnifiedDisplayFolder -> anchor.context.getString(unifiedName(folder.role))
        else -> error("Unsupported folder choice")
    }

    fun show() {
        close()
        val state = viewModel.state.value
        val source = state.selectedAccountId ?: return
        val context = anchor.context
        val footer = state.manageableAccounts().takeIf { it.isNotEmpty() }?.let {
            NativeDropdownFooter(context.getString(R.string.navigation_drawer_dropdown_action_manage_folders),
                { context.homeOptionIcon(Icons.Outlined.Folder) }) { openManageFolders(source) }
        }
        snapshot = state
        options = state.options()
        chooser.show(DropdownContent<String?>(context.getString(R.string.choose_folder_title), state.selectedFolderId,
            options.keys.toList()) { id -> options[id]?.let(::folderLabel).orEmpty() },
            NativeDropdownChoicePresentation(minimumWidthDp = 280, optionContent = ::optionContent, footer = footer),
            onTerminal = ::clearChoices,
        ) { id ->
            val current = viewModel.state.value
            if (current.selectedAccountId == source) {
                current.folders.find { it.folderId == id && it.accountId == source &&
                    (it is UnifiedDisplayFolder || it is MailDisplayFolder && !it.isPlaceholder) }
                    ?.let { viewModel.event(DrawerContract.Event.OnFolderClick(it)) }
            }
        }
    }

    private fun optionContent(id: String?, previous: NativeDropdownOptionContent?): NativeDropdownOptionContent? {
        val folder = options[id] ?: return null
        val context = anchor.context
        return context.homeOptionContent(previous?.leading ?: context.homeOptionIcon(folderIcon(folder)),
            folder.unreadMessageCount, folder.starredMessageCount, previous)
    }

    @SuppressLint("RestrictedApi") // Existing anchored command menu for choosing which account to manage.
    private fun openManageFolders(source: AccountId) {
        val current = viewModel.state.value
        if (!chooser.admitsInput() || current.selectedAccountId != source) return
        val targets = current.manageableAccounts()
        if (targets.size <= 1) {
            targets.singleOrNull()?.let { viewModel.event(DrawerContract.Event.OnManageFoldersClick(it.id, source)) }
            return
        }
        val context = anchor.context
        val menu = MenuBuilder(context)
        targets.forEachIndexed { index, account ->
            menu.add(Menu.NONE, index + 1, Menu.NONE, context.accountLabel(account, targets))
                .setOnMenuItemClickListener {
                    viewModel.event(DrawerContract.Event.OnManageFoldersClick(account.id, source))
                    true
                }
        }
        snapshot = current
        commands = NativeMailMenu(anchor, menu).also { it.show() }
    }

    override fun close() {
        chooser.close()
        commands?.close()
        commands = null
        clearChoices()
    }

    private fun clearChoices() {
        snapshot = null
        options = emptyMap()
    }
}
