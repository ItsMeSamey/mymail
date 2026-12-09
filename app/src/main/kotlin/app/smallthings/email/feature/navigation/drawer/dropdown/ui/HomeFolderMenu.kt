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
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.UnifiedAccountId
import app.smallthings.email.feature.mail.folder.display.DisplayFolder
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.MailDisplayAccount
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.UnifiedDisplayAccount
import app.smallthings.email.legacy.ui.base.toolbar.NativeMailMenu
import app.smallthings.email.core.ui.theme.api.MailChoiceValues
import app.smallthings.email.core.ui.theme.api.MailChoiceRows
import org.smallthingz.ui.ChoiceAction
import org.smallthingz.ui.ChoiceDecoration

internal fun DrawerContract.State.manageableAccounts(): List<MailDisplayAccount> =
    when (val selected = accounts.singleOrNull { it.id == selectedAccountId }) {
        is MailDisplayAccount -> if (selected.id != UnifiedAccountId) listOf(selected) else emptyList()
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
    private val names = HomeFolderNames(anchor.context)
    private class Opening(
        val native: PortableFolderOpening?,
        var state: DrawerContract.State,
        var choices: Map<String, DisplayFolder>,
    )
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
            val next = state.folderChoices()
            if (next == null) { close(); return }
            val change = current.project(state, next)
            current.choices = next
            when (change) {
                NativeAccountMenu.UNCHANGED -> Unit
                NativeAccountMenu.REFRESH -> chooser.refresh()
                else -> { close(); return }
            }
        }
        current?.state = state
        snapshot = state
    }

    private fun Opening.project(next: DrawerContract.State, rows: Map<String, DisplayFolder>): Int {
        native?.let {
            return it.project(checkNotNull(next.selectedAccountId), next.selectedFolderId, rows,
                next.manageableAccounts().isNotEmpty(), names::label)
        }
        return when {
            choices == rows -> NativeAccountMenu.UNCHANGED
            samePresentation(choices, rows) -> NativeAccountMenu.REFRESH
            else -> NativeAccountMenu.RETIRE
        }
    }

    private fun samePresentation(before: Map<String, DisplayFolder>, after: Map<String, DisplayFolder>): Boolean =
        before.size == after.size && before.all { (id, folder) ->
            after[id]?.let { next -> names.label(folder) == names.label(next) && folderIcon(folder) == folderIcon(next) } == true
        }

    fun show() {
        close()
        val state = viewModel.state.value
        val source = state.selectedAccountId ?: return
        val context = anchor.context
        val choices = state.folderChoices() ?: return
        val canManage = state.manageableAccounts().isNotEmpty()
        val candidate = if (NativeUi.hasComponent(NativeUi.HOME)) PortableFolderOpening() else null
        val change = try {
            candidate?.project(source, state.selectedFolderId, choices, canManage, names::label)
        } catch (_: UnsatisfiedLinkError) {
            null
        }
        val native = when (change) {
            NativeAccountMenu.REFRESH -> candidate
            NativeAccountMenu.BAD_TEXT, null -> null // Keep lossless Android labels for an unprojectable opening.
            else -> return
        }
        val current = Opening(native, state, choices)
        opening = current
        snapshot = state
        val footer = if (canManage) ChoiceAction(
            context.getString(R.string.navigation_drawer_dropdown_action_manage_folders),
            { context.homeOptionIcon(R.drawable.ic_folder) },
        ) {
            if (admits(current) && current.native?.manage() != false) openManageFolders(source, current.native != null)
        } else null

        try {
            chooser.show(MailChoiceValues<String?>(context.getString(R.string.choose_folder_title),
                if (native != null) native.selectedId else state.selectedFolderId, native?.ids ?: choices.keys.toList()
            ) { id -> choices[id]?.let(names::label).orEmpty() },
                MailChoiceRows(minimumWidthDp = 280, optionContent = { id, previous ->
                    if (native != null) native.option(context, id, previous) else optionContent(current.choices[id], previous)
                }, footer = footer),
                onTerminal = {
                    if (opening === current) {
                        snapshot = null
                        // The retained dropdown dispatches an admitted footer just after terminal.
                        main.post { if (opening === current) retire(current) }
                    }
                },
            ) { id ->
                if (admits(current)) {
                    val selected = viewModel.state.value.folderChoices()?.get(id)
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

    private fun admits(current: Opening): Boolean {
        if (opening !== current || !chooser.admitsInput()) return false
        val old = current.state
        val live = viewModel.state.value
        if (!old.hasSameFolderMenuTargets(live) || old.selectedFolderId != live.selectedFolderId) return false
        if (old.folders === live.folders) return true
        val rows = live.folderChoices() ?: return false
        return when (current.project(live, rows)) {
            NativeAccountMenu.UNCHANGED, NativeAccountMenu.REFRESH -> true
            else -> false
        }
    }

    private fun optionContent(folder: DisplayFolder?, previous: ChoiceDecoration?): ChoiceDecoration? {
        if (folder == null) return null
        val context = anchor.context
        return context.homeOptionContent(previous?.leading ?: context.homeOptionIcon(folderIcon(folder)),
            folder.unreadMessageCount, folder.starredMessageCount, previous)
    }

    @SuppressLint("RestrictedApi") // Existing anchored command menu for choosing which account to manage.
    private fun openManageFolders(source: AccountId, portable: Boolean) {
        val current = viewModel.state.value
        if (!chooser.admitsInput() || current.selectedAccountId != source) return
        val targets = current.manageableAccounts()
        if (targets.size <= 1) {
            targets.singleOrNull()?.let { viewModel.event(DrawerContract.Event.OnManageFoldersClick(it.id, source)) }
            return
        }
        val context = anchor.context
        // Only Unified has multiple targets. Resolve captions by full account ID, not native row order.
        val labels = if (portable) PortableAccountOpening().use { opening ->
            when (opening.projectIfLinked(current)) {
                NativeAccountMenu.REFRESH -> targets.map { opening.label(context, it.id) }
                NativeAccountMenu.BAD_TEXT, null -> null // Keep raw Android text if it cannot be projected.
                else -> return // In particular, duplicate identities are not a missing native component.
            }
        } else null
        if (labels == null && targets.distinctBy { it.id }.size != targets.size) return
        val menu = MenuBuilder(context)
        lateinit var command: NativeMailMenu
        targets.forEachIndexed { index, account ->
            menu.add(Menu.NONE, index + 1, Menu.NONE, labels?.get(index) ?: context.accountLabel(account, targets))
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
        snapshot = null
    }
}
