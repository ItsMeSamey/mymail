package app.smallthings.email.feature.navigation.drawer.dropdown.ui

import android.content.Context
import android.view.Menu
import android.view.View
import androidx.appcompat.widget.PopupMenu
import app.smallthings.email.android.R
import app.smallthings.email.compat.core.ui.legacy.designsystem.atom.icon.Icons
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.DisplayAccount
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.MailDisplayAccount
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.UnifiedDisplayAccount
import app.smallthings.email.legacy.ui.base.toolbar.NativeMailMenu

internal class HomeAccountMenu(
    private val anchor: View,
    private val currentState: () -> DrawerContract.State,
    private val send: (DrawerContract.Event) -> Unit,
) {
    private var popup: NativeMailMenu? = null
    private var model: Menu? = null
    private var selection: DrawerContract.State? = null
    val isShowing: Boolean get() = popup?.isShowing == true

    fun show(state: DrawerContract.State) {
        close()
        val menu = PopupMenu(anchor.context, anchor).menu
        model = menu
        populate(menu, state)
        popup = NativeMailMenu(anchor, menu).also { it.show() }
    }

    fun bind(state: DrawerContract.State) {
        val previous = selection ?: return
        if (!isShowing) return
        if (sameAccountChoices(previous, state)) {
            selection = state
            return
        }
        model?.let {
            it.clear()
            populate(it, state)
            popup?.rebind()
        }
    }

    internal fun populate(menu: Menu, state: DrawerContract.State) {
        selection = state
        for ((index, account) in state.accounts.withIndex()) {
            val label = anchor.context.menuAccountLabel(account, state.accounts)
            menu.add(R.id.native_menu_single_choice, index + 1, Menu.NONE, label).apply {
                isCheckable = true
                isChecked = state.selectedAccountId == account.id
                setOnMenuItemClickListener {
                    currentState().accounts.find { it.id == account.id }?.let {
                        send(DrawerContract.Event.OnAccountClick(it))
                    }
                    true
                }
            }
        }
        menu.add(Menu.NONE, state.accounts.size + 1, Menu.NONE, R.string.add_account_action)
            .setIcon(Icons.Outlined.PersonAdd)
            .setOnMenuItemClickListener {
                send(DrawerContract.Event.OnAddAccountClick)
                true
            }
    }

    internal fun sameAccountChoices(previous: DrawerContract.State, next: DrawerContract.State): Boolean {
        if (previous.selectedAccountId != next.selectedAccountId || previous.accounts.size != next.accounts.size) return false
        return previous.accounts.indices.all { index ->
            val old = previous.accounts[index]
            val new = next.accounts[index]
            old.id == new.id && (old !is MailDisplayAccount || new is MailDisplayAccount &&
                old.name == new.name && old.email == new.email)
        }
    }

    fun close() {
        popup?.close()
        popup = null
        model = null
        selection = null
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
