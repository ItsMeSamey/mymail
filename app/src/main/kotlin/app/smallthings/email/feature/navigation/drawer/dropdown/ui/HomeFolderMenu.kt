package app.smallthings.email.feature.navigation.drawer.dropdown.ui

import app.smallthings.email.core.ui.theme.api.MailChoiceDropdown
import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import org.smallthingz.ui.NativeAccountMenu
import org.smallthingz.ui.NativeUi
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
    private class Opening(val native: PortableFolderOpening?, var state: DrawerContract.State) {
        var consumed = false
    }
    private var opening: Opening? = null
    private val main = Handler(Looper.getMainLooper())
    internal val usesPortableMenu get() = opening?.native != null
    val isShowing: Boolean get() = chooser.isShowing || commands?.isShowing == true

    fun bind(state: DrawerContract.State) {
        val old = snapshot ?: return
        if (!isShowing || !old.hasSameFolderMenuTargets(state) || old.selectedFolderId != state.selectedFolderId) {
            close()
            return
        }
        val current = opening
        if (current != null && chooser.isShowing && old.folders !== state.folders) {
            val next = state.options()
            if (next == null || !samePresentation(options, next)) {
                close()
                return
            }
            val change = current.native?.project(checkNotNull(state.selectedAccountId), state.selectedFolderId,
                next, state.manageableAccounts().isNotEmpty(), ::folderLabel)
                ?: if (options == next) NativeAccountMenu.UNCHANGED else NativeAccountMenu.REFRESH
            options = next
            when (change) {
                NativeAccountMenu.UNCHANGED -> Unit
                NativeAccountMenu.REFRESH -> chooser.refresh()
                else -> { close(); return }
            }
        }
        current?.state = state
        snapshot = state
    }

    private fun DrawerContract.State.options(): Map<String, DisplayFolder>? {
        val choices = LinkedHashMap<String, DisplayFolder>()
        for (folder in folders) {
            if (folder.accountId != selectedAccountId ||
                !(folder is UnifiedDisplayFolder || folder is MailDisplayFolder && !folder.isPlaceholder)) continue
            if (choices.put(folder.folderId, folder) != null) return null
        }
        return choices
    }

    private fun samePresentation(before: Map<String, DisplayFolder>, after: Map<String, DisplayFolder>): Boolean =
        before.size == after.size && before.all { (id, folder) ->
            after[id]?.let { next -> folderLabel(folder) == folderLabel(next) && folderIcon(folder) == folderIcon(next) } == true
        }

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
        val choices = state.options() ?: return
        val canManage = state.manageableAccounts().isNotEmpty()
        val candidate = if (NativeUi.hasComponent(NativeUi.HOME)) PortableFolderOpening() else null
        val change = try {
            candidate?.project(source, state.selectedFolderId, choices, canManage, ::folderLabel)
        } catch (_: UnsatisfiedLinkError) {
            null
        }
        if (change == NativeAccountMenu.DUPLICATE) return
        val native = candidate.takeIf { change == NativeAccountMenu.REFRESH }
        val current = Opening(native, state)
        opening = current
        options = choices
        snapshot = state
        val footer = if (canManage) NativeDropdownFooter(
            context.getString(R.string.navigation_drawer_dropdown_action_manage_folders),
            { context.homeOptionIcon(Icons.Outlined.Folder) },
        ) {
            if (consume(current) && current.native?.manage() != false) openManageFolders(source)
        } else null

        try {
            chooser.show(DropdownContent<String?>(context.getString(R.string.choose_folder_title),
                if (native != null) native.selectedId else state.selectedFolderId, native?.ids ?: choices.keys.toList()
            ) { id -> choices[id]?.let(::folderLabel).orEmpty() },
                NativeDropdownChoicePresentation(minimumWidthDp = 280, optionContent = { id, previous ->
                    if (native != null) native.option(context, id, previous) else optionContent(id, previous)
                }, footer = footer),
                onTerminal = {
                    if (opening === current) {
                        clearChoices()
                        // The retained dropdown dispatches an admitted footer just after terminal.
                        main.post { if (opening === current) retire(current) }
                    }
                },
            ) { id ->
                if (consume(current)) {
                    val selected = viewModel.state.value.options()?.get(id)
                    if (selected != null && current.native?.select(selected) != false) {
                        viewModel.event(DrawerContract.Event.OnFolderClick(selected))
                    }
                }
            }
        } catch (failure: Throwable) {
            if (opening === current) close()
            throw failure
        }
    }

    private fun consume(current: Opening): Boolean {
        if (opening !== current || current.consumed || !chooser.admitsInput()) return false
        current.consumed = true
        val old = current.state
        val live = viewModel.state.value
        if (!old.hasSameFolderMenuTargets(live) || old.selectedFolderId != live.selectedFolderId) return false
        if (old.folders === live.folders) return true
        return samePresentation(old.options() ?: return false, live.options() ?: return false)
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
        lateinit var command: NativeMailMenu
        targets.forEachIndexed { index, account ->
            menu.add(Menu.NONE, index + 1, Menu.NONE, context.accountLabel(account, targets))
                .setOnMenuItemClickListener {
                    val live = viewModel.state.value
                    if (commands === command) {
                        commands = null
                        snapshot = null
                        if (current.hasSameFolderMenuTargets(live)) {
                            viewModel.event(DrawerContract.Event.OnManageFoldersClick(account.id, source))
                        }
                    }
                    true
                }
        }
        snapshot = current
        command = NativeMailMenu(anchor, menu)
        commands = command
        command.show()
    }

    private fun retire(current: Opening) {
        if (opening === current) opening = null
        current.native?.close()
    }

    override fun close() {
        opening?.let(::retire)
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
