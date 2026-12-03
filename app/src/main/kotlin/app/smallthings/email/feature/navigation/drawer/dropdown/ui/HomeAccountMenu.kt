package app.smallthings.email.feature.navigation.drawer.dropdown.ui

import app.smallthings.email.core.ui.theme.api.MailChoiceDropdown
import android.content.Context
import android.view.View
import app.smallthings.email.android.R
import app.smallthings.email.compat.core.ui.legacy.designsystem.atom.icon.Icons
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.avatar.ui.AvatarSize
import app.smallthings.email.feature.account.avatar.ui.NativeAvatarView
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.DisplayAccount
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.MailDisplayAccount
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.UnifiedDisplayAccount
import smallthingz.ui.common.DropdownContent
import smallthingz.ui.components.NativeDropdownChoicePresentation
import smallthingz.ui.components.NativeDropdownFooter
import smallthingz.ui.components.NativeDropdownOptionContent

internal class HomeAccountMenu(
    private val anchor: View,
    private val currentState: () -> DrawerContract.State,
    private val chooser: MailChoiceDropdown = MailChoiceDropdown(anchor),
    private val send: (DrawerContract.Event) -> Unit,
) {
    private var selection: DrawerContract.State? = null
    val isShowing: Boolean get() = chooser.isShowing

    fun show(state: DrawerContract.State) {
        close()
        val context = anchor.context
        val labels = state.accounts.associate { it.id to context.menuAccountLabel(it, state.accounts) }
        selection = state
        chooser.show(DropdownContent<AccountId?>(context.getString(R.string.navigation_drawer_dropdown_avount_view_selection_title),
            state.selectedAccountId, state.accounts.map { it.id }) { labels[it].orEmpty() },
            NativeDropdownChoicePresentation(minimumWidthDp = 280, optionContent = ::optionContent,
                footer = NativeDropdownFooter(context.getString(R.string.add_account_action),
                    { context.homeOptionIcon(Icons.Outlined.PersonAdd) }) {
                    if (chooser.admitsInput()) send(DrawerContract.Event.OnAddAccountClick)
                }),
            showSelectionMark = false,
            onSelected = ::selectAccount,
        )
    }

    fun bind(state: DrawerContract.State) {
        val previous = selection ?: return
        if (!isShowing || !sameAccountChoices(previous, state)) {
            close()
            return
        }
        selection = state
        if (previous.accounts != state.accounts) chooser.refresh()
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

    private fun optionContent(id: AccountId?, previous: NativeDropdownOptionContent?): NativeDropdownOptionContent? {
        val account = selection?.accounts?.find { it.id == id } ?: return null
        return anchor.context.accountOptionContent(account, previous)
    }

    internal fun selectAccount(id: AccountId?) {
        currentState().accounts.find { it.id == id }?.let { send(DrawerContract.Event.OnAccountClick(it)) }
    }

    fun close() {
        chooser.close()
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

internal fun Context.accountOptionContent(
    account: DisplayAccount,
    previous: NativeDropdownOptionContent?,
): NativeDropdownOptionContent {
    val leading = when (account) {
        is MailDisplayAccount -> (previous?.leading as? NativeAvatarView ?: NativeAvatarView(this)).apply {
            bind(account.avatar, account.color, AvatarSize.COMPACT)
        }
        is UnifiedDisplayAccount -> previous?.leading ?: homeOptionIcon(Icons.Outlined.Group)
    }
    return homeOptionContent(leading, account.unreadMessageCount, account.starredMessageCount, previous)
}
