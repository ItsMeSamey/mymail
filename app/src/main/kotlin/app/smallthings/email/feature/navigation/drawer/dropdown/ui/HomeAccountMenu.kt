package app.smallthings.email.feature.navigation.drawer.dropdown.ui

import app.smallthings.email.core.ui.theme.api.MailChoiceDropdown
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import org.smallthingz.ui.NativeAccountMenu
import org.smallthingz.ui.NativeUi
import app.smallthings.email.android.R
import app.smallthings.email.compat.core.ui.legacy.designsystem.atom.icon.Icons
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.avatar.ui.NativeAvatarView
import app.smallthings.email.feature.account.avatar.ui.bindChoice
import app.smallthings.email.feature.account.avatar.ui.choiceAvatarPalette
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.DisplayAccount
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.MailDisplayAccount
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.UnifiedDisplayAccount
import app.smallthings.email.core.ui.theme.api.MailChoiceValues
import app.smallthings.email.core.ui.theme.api.MailChoiceRows
import org.smallthingz.ui.ChoiceAction
import org.smallthingz.ui.ChoiceDecoration
import org.smallthingz.ui.NativeSemanticPalette

internal class HomeAccountMenu(
    private val anchor: View,
    private val currentState: () -> DrawerContract.State,
    private val chooser: MailChoiceDropdown = MailChoiceDropdown(anchor),
    private val send: (DrawerContract.Event) -> Unit,
) {
    private class Opening(val native: PortableAccountOpening?, var state: DrawerContract.State) {
        var consumed = false

        fun change(next: DrawerContract.State): Int {
            if (state.accounts === next.accounts && state.selectedAccountId == next.selectedAccountId) {
                return NativeAccountMenu.UNCHANGED
            }
            return native?.project(next) ?: when {
                !sameAccountChoices(state, next) -> NativeAccountMenu.RETIRE
                state.accounts != next.accounts -> NativeAccountMenu.REFRESH
                else -> NativeAccountMenu.UNCHANGED
            }
        }
    }
    private var opening: Opening? = null
    private val main = Handler(Looper.getMainLooper())
    private var linkUnavailable = false
    internal val usesPortableMenu get() = opening?.native != null
    val isShowing: Boolean get() = chooser.isShowing

    fun show(state: DrawerContract.State) {
        close()
        val context = anchor.context
        val candidate = if (!linkUnavailable && NativeUi.hasComponent(NativeUi.HOME)) PortableAccountOpening() else null
        val result = try {
            candidate?.project(state)
        } catch (_: UnsatisfiedLinkError) {
            linkUnavailable = true
            null
        } catch (_: NoClassDefFoundError) {
            linkUnavailable = true
            null
        }
        if (result == NativeAccountMenu.DUPLICATE) return
        val native = candidate.takeIf { result == NativeAccountMenu.REFRESH }
        val labels = if (native == null) state.accounts.associate { it.id to context.menuAccountLabel(it, state.accounts) } else emptyMap()
        if (native == null && (labels.size != state.accounts.size || state.accounts.any {
            it is MailDisplayAccount && it.id == app.smallthings.email.feature.account.UnifiedAccountId
        })) return
        val current = Opening(native, state)
        opening = current
        try {
            val avatarPalette = context.choiceAvatarPalette()
            chooser.show(MailChoiceValues<AccountId?>(context.getString(R.string.navigation_drawer_dropdown_avount_view_selection_title),
                if (native == null) state.selectedAccountId else native.selectedId, native?.ids ?: state.accounts.map { it.id }) { id ->
                    native?.label(context, id) ?: labels[id].orEmpty()
                },
                MailChoiceRows(minimumWidthDp = 280, wrapAccountLabels = true, optionContent = { id, previous ->
                    if (native != null) native.option(context, id, previous, avatarPalette)
                    else current.state.accounts.find { it.id == id }?.let { context.accountOptionContent(it, previous, avatarPalette) }
                }, footer = ChoiceAction(context.getString(R.string.add_account_action),
                    { context.homeOptionIcon(Icons.Outlined.PersonAdd) }) { addAccount(current) }),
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

    private fun consume(current: Opening, state: DrawerContract.State): Boolean {
        if (opening !== current || current.consumed || !chooser.admitsInput()) return false
        current.consumed = true
        return when (current.change(state)) {
            NativeAccountMenu.UNCHANGED, NativeAccountMenu.REFRESH -> true
            else -> false
        }
    }

    private fun selectAccount(current: Opening, id: AccountId) {
        val state = currentState()
        if (!consume(current, state)) return
        val chosen = state.accounts.singleOrNull { it.id == id }
        val admitted = current.native?.select(id, chosen != null) ?: (chosen != null)
        if (admitted && chosen != null) send(DrawerContract.Event.OnAccountClick(chosen))
    }

    private fun addAccount(current: Opening) {
        if (consume(current, currentState()) && current.native?.add() != false) send(DrawerContract.Event.OnAddAccountClick)
    }

    fun bind(state: DrawerContract.State) {
        val current = opening ?: return
        if (!isShowing) { close(); return }
        val change = current.change(state)
        current.state = state
        when (change) {
            NativeAccountMenu.UNCHANGED -> Unit
            NativeAccountMenu.REFRESH -> chooser.refresh()
            else -> close()
        }
    }

    fun close() {
        opening?.let(::retire)
        chooser.close()
    }

    private fun retire(current: Opening) {
        if (opening === current) opening = null
        current.native?.close()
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

private fun Context.menuAccountLabel(account: DisplayAccount, accounts: List<DisplayAccount>): String = when (account) {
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
        is UnifiedDisplayAccount -> previous?.leading ?: homeOptionIcon(Icons.Outlined.Group)
    }
