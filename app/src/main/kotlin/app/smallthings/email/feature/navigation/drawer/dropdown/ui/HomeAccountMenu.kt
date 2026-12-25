package app.smallthings.email.feature.navigation.drawer.dropdown.ui

import android.content.Context
import android.content.res.Configuration
import android.graphics.Outline
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import androidx.appcompat.R as AppCompatR
import androidx.appcompat.widget.TooltipCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import app.smallthings.email.android.R
import app.smallthings.email.core.ui.contract.mvi.UnidirectionalViewModel
import app.smallthings.email.core.ui.theme.api.MailChoiceDropdown
import app.smallthings.email.core.ui.theme.api.MailChoiceRows
import app.smallthings.email.core.ui.theme.api.MailChoiceValues
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.avatar.ui.NativeAvatarView
import app.smallthings.email.feature.account.avatar.ui.bindChoice
import app.smallthings.email.feature.account.avatar.ui.choiceAvatarPalette
import app.smallthings.email.feature.mail.folder.FolderRole
import app.smallthings.email.feature.mail.folder.display.DisplayFolder
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.DisplayAccount
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.MailDisplayAccount
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.UnifiedDisplayAccount
import kotlin.math.roundToInt
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import org.smallthingz.ui.ChoiceAction
import org.smallthingz.ui.ChoiceDecoration
import org.smallthingz.ui.NativeSemanticPalette
import org.smallthingz.ui.NativeWindowBackdrop
import org.smallthingz.ui.ToolbarIconAction

internal class HomeAccountMenu(
    private val anchor: View,
    private val currentState: () -> DrawerContract.State,
    private val chooser: MailChoiceDropdown = MailChoiceDropdown(anchor),
    private val send: (DrawerContract.Event) -> Unit,
) {
    private var opening: AccountOpening? = null
    private val main = Handler(Looper.getMainLooper())
    val isShowing: Boolean get() = chooser.isShowing

    fun show(state: DrawerContract.State) {
        close()
        val context = anchor.context
        val current = AccountOpening()
        if (current.project(state) != MenuChange.REFRESH) return
        opening = current
        try {
            val avatarPalette = context.choiceAvatarPalette()
            chooser.show(MailChoiceValues<AccountId?>(context.getString(R.string.navigation_drawer_dropdown_avount_view_selection_title),
                current.selectedId, current.ids) { id -> current.label(context, id) },
                MailChoiceRows(minimumWidthDp = 280, wrapAccountLabels = true, optionContent = { id, previous ->
                    current.account(id)?.let { context.accountOptionContent(it, previous, avatarPalette) }
                }, footer = ChoiceAction(context.getString(R.string.add_account_action),
                    { context.homeOptionIcon(R.drawable.ic_person_add) }) { addAccount(current) }),
                showSelectionMark = false,
                // The shared dropdown disposes before delivering its admitted footer command.
                onTerminal = { main.post { if (opening === current) retire(current) } },
                onSelected = { id -> if (id != null) selectAccount(current, id) },
            )
        } catch (failure: Throwable) {
            if (opening === current) close()
            throw failure
        }
    }

    private fun admits(current: AccountOpening, state: DrawerContract.State): Boolean {
        if (opening !== current || !chooser.admitsInput()) return false
        return when (current.project(state)) {
            MenuChange.UNCHANGED, MenuChange.REFRESH -> true
            else -> false
        }
    }

    private fun selectAccount(current: AccountOpening, id: AccountId) {
        val state = currentState()
        if (!admits(current, state)) return
        val chosen = state.accounts.singleOrNull { it.id == id }
        val admitted = current.select(id, chosen != null)
        if (admitted && chosen != null) send(DrawerContract.Event.OnAccountClick(chosen))
    }

    private fun addAccount(current: AccountOpening) {
        if (admits(current, currentState()) && current.add()) send(DrawerContract.Event.OnAddAccountClick)
    }

    fun bind(state: DrawerContract.State) {
        val current = opening ?: return
        if (!isShowing) { close(); return }
        val change = current.project(state)
        when (change) {
            MenuChange.UNCHANGED -> Unit
            MenuChange.REFRESH -> chooser.refresh()
            else -> close()
        }
    }

    fun close() {
        opening?.let(::retire)
        chooser.close()
    }

    private fun retire(current: AccountOpening) {
        if (opening === current) opening = null
        current.close()
    }
}

internal fun sameAccountChoices(previous: DrawerContract.State, next: DrawerContract.State): Boolean {
    if (previous.selectedAccountId != next.selectedAccountId || previous.accounts.size != next.accounts.size) return false
    return previous.accounts.indices.all { index ->
        val old = previous.accounts[index]
        val new = next.accounts[index]
        old.id == new.id && when (old) {
            is UnifiedDisplayAccount -> new is UnifiedDisplayAccount
            is MailDisplayAccount -> new is MailDisplayAccount && old.name == new.name && old.email == new.email
        }
    }
}

internal fun Context.accountLabel(account: MailDisplayAccount, accounts: List<DisplayAccount>): String {
    if (account.name.isBlank()) return account.email
    val duplicate = accounts.any { it is MailDisplayAccount && it.id != account.id && it.name == account.name }
    return if (duplicate && account.email != account.name) {
        getString(R.string.home_manage_account_label, account.name, account.email)
    } else {
        account.name
    }
}

internal fun Context.selectedAccountLabel(state: DrawerContract.State): String? =
    state.accounts.find { it.id == state.selectedAccountId }?.let { menuAccountLabel(it, state.accounts) }

internal fun Context.menuAccountLabel(account: DisplayAccount, accounts: List<DisplayAccount>): String = when (account) {
    is UnifiedDisplayAccount -> getString(R.string.integrated_inbox_title)
    is MailDisplayAccount -> accountLabel(account, accounts)
}

@JvmOverloads
internal fun Context.accountOptionContent(
    account: DisplayAccount,
    previous: ChoiceDecoration?,
    avatarPalette: NativeSemanticPalette = choiceAvatarPalette(),
): ChoiceDecoration {
    return homeOptionContent(accountLeading(account, previous, avatarPalette), account.unreadMessageCount,
        account.starredMessageCount, previous)
}

internal fun Context.accountLeading(
    account: DisplayAccount,
    previous: ChoiceDecoration?,
    avatarPalette: NativeSemanticPalette,
): View =
    when (account) {
        is MailDisplayAccount -> (previous?.leading as? NativeAvatarView ?: NativeAvatarView.forChoice(this)).apply {
            bindChoice(account.avatar, account.color, avatarPalette)
        }
        is UnifiedDisplayAccount -> previous?.leading ?: homeOptionIcon(R.drawable.ic_group)
    }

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

internal class FolderOpening : AutoCloseable {
    private data class Row(val id: String, val icon: Int, val label: String)
    private var rows = emptyList<Row>()
    private var owner: AccountId? = null
    private var canManage = false
    private var closed = false
    var choices = emptyMap<String, DisplayFolder>()
        private set
    var selectedId: String? = null
        private set
    val ids get() = choices.keys.toList().selectedFirst(selectedId)

    fun project(
        owner: AccountId,
        selected: String?,
        choices: Map<String, DisplayFolder>,
        manage: Boolean,
        label: (DisplayFolder) -> String,
    ): MenuChange {
        if (closed) return MenuChange.RETIRE
        val current = choices[selected]?.folderId
        val next = choices.values.map { Row(it.folderId, folderIcon(it), label(it)) }
        if (choices.any { (id, folder) -> id != folder.folderId || !folder.isChoiceFor(owner) } ||
            this.owner != null && (this.owner != owner || selectedId != current || canManage != manage || rows != next)
        ) {
            close()
            return MenuChange.RETIRE
        }
        if (this.owner != null && this.choices == choices) return MenuChange.UNCHANGED
        this.owner = owner
        this.choices = choices.toMap()
        rows = next
        selectedId = current
        canManage = manage
        return MenuChange.REFRESH
    }

    fun select(folder: DisplayFolder) = finish(folder.accountId == owner && folder.folderId in choices)
    fun manage() = finish(canManage)

    private fun finish(allowed: Boolean): Boolean {
        if (closed || owner == null) return false
        close()
        return allowed
    }

    override fun close() {
        closed = true
    }
}

/** A second presentation of the toolbar folder chooser, using the same account-scoped destinations. */
internal class HomeFolderRail(
    context: Context,
    private val model: DrawerContract.ViewModel,
) : RecyclerView(context) {
    private val names = HomeFolderNames(context)
    private val entries = Entries()
    private var folders: ImmutableList<DisplayFolder>? = null
    private var accountId: AccountId? = null
    private var selectedId: String? = null
    private var rows: List<Row> = emptyList()
    private var dark = context.nativeThemeIsDark()
    private var colors = context.nativeSemanticPalette(dark)
    private val pillOutline = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            val inset = (4 * resources.displayMetrics.density).roundToInt()
                .coerceAtMost(minOf(view.width, view.height) / 2)
            outline.setRoundRect(inset, inset, view.width - inset, view.height - inset, view.height / 2f)
        }
    }

    private data class Row(val folder: DisplayFolder, val label: String, val icon: Int, val selected: Boolean) {
        val id get() = folder.folderId
    }
    private class Holder(val button: ToolbarIconAction) : ViewHolder(button) {
        var boundId: String? = null
        var icon = 0
        var selection: NativeWindowBackdrop? = null
    }

    init {
        layoutManager = LinearLayoutManager(context)
        adapter = entries
        itemAnimator = null
    }

    fun bind(state: DrawerContract.State) {
        if (state.folders === folders && state.selectedAccountId == accountId) {
            if (state.selectedFolderId == selectedId) return
            rows = rows.map { row ->
                val selected = row.id == state.selectedFolderId
                if (row.selected == selected) row else row.copy(selected = selected)
            }
        } else {
            folders = state.folders
            accountId = state.selectedAccountId
            rows = project(state)
        }
        selectedId = state.selectedFolderId
        entries.submitList(rows)
    }

    private fun project(state: DrawerContract.State): List<Row> {
        val seen = HashSet<String>()
        val result = ArrayList<Row>()
        for (folder in state.folders) {
            if (!folder.isChoiceFor(state.selectedAccountId)) continue
            if (!seen.add(folder.folderId)) return emptyList()
            result.add(Row(folder, names.label(folder), folderIcon(folder), folder.folderId == state.selectedFolderId))
        }
        return result
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        dark = context.nativeThemeIsDark()
        colors = context.nativeSemanticPalette(dark)
        folders = null // Locale changes can change labels without changing the folder list.
        bind(model.state.value)
        entries.notifyItemRangeChanged(0, entries.itemCount)
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != VISIBLE) {
            for (i in 0 until childCount) (getChildAt(i) as? ToolbarIconAction)?.cancelInput()
        }
    }

    private inner class Entries : ListAdapter<Row, Holder>(object : DiffUtil.ItemCallback<Row>() {
        override fun areItemsTheSame(oldItem: Row, newItem: Row) = oldItem.id == newItem.id
        override fun areContentsTheSame(oldItem: Row, newItem: Row) = oldItem === newItem ||
            oldItem.label == newItem.label && oldItem.icon == newItem.icon && oldItem.selected == newItem.selected
    }) {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val button = ToolbarIconAction(parent.context, null, "", AppCompatR.attr.isLightTheme).apply {
                layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, (48 * resources.displayMetrics.density).roundToInt())
                outlineProvider = pillOutline
                clipToOutline = true
            }
            return Holder(button).also { holder ->
                button.bindAction(true) {
                    val position = holder.bindingAdapterPosition
                    val id = holder.boundId
                    if (id != null && position != NO_POSITION && getItem(position).id == id) {
                        // Resolve against current validated rows, even if ListAdapter hasn't applied their diff.
                        bind(model.state.value)
                        val row = rows.getOrNull(position)?.takeIf { it.id == id } ?: rows.firstOrNull { it.id == id }
                        if (row != null) model.event(DrawerContract.Event.OnFolderClick(row.folder))
                    }
                }
            }
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val row = getItem(position)
            val button = holder.button
            if (holder.boundId != row.id) {
                if (holder.boundId != null) button.cancelInput()
                holder.boundId = row.id
            }
            if (holder.icon != row.icon) {
                button.bindGlyph(context.getDrawable(row.icon), 24f)
                holder.icon = row.icon
            }
            if (button.contentDescription != row.label) {
                button.contentDescription = row.label
                TooltipCompat.setTooltipText(button, row.label)
            }
            button.isSelected = row.selected
            button.background = if (row.selected) {
                holder.selection?.also { it.bind(colors.pageSelection, dark) }
                    ?: NativeWindowBackdrop.foreground(colors.pageSelection, dark).also { holder.selection = it }
            } else {
                null
            }
            button.bindInk(if (row.selected) colors.onPrimaryContainer else colors.onSurface)
        }

        override fun onViewRecycled(holder: Holder) {
            holder.button.cancelInput()
            holder.boundId = null
            super.onViewRecycled(holder)
        }
    }
}
