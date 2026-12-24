package app.smallthings.email.feature.navigation.drawer.dropdown.ui

import android.content.Context
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.UnifiedAccountId
import app.smallthings.email.feature.account.avatar.Avatar
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.DisplayAccount
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.MailDisplayAccount

internal enum class MenuChange { UNCHANGED, REFRESH, RETIRE }

internal fun <T> List<T>.selectedFirst(selected: T?): List<T> {
    val index = indexOf(selected ?: return this)
    return if (index <= 0) this else drop(index) + take(index)
}

/** A choice can finish once, even if the live account disappears before activation. */
internal class AccountOpening : AutoCloseable {
    private var state: DrawerContract.State? = null
    private var closed = false
    private var accounts = emptyMap<AccountId, DisplayAccount>()
    val selectedId get() = state?.selectedAccountId?.takeIf { it in accounts }
    val ids get() = accounts.keys.toList().selectedFirst(selectedId)

    fun project(next: DrawerContract.State): MenuChange {
        val old = state
        if (closed) return MenuChange.RETIRE
        if (old != null) {
            if (!sameAccountChoices(old, next)) return retire()
            if (old.accounts == next.accounts) return MenuChange.UNCHANGED
            // Preserve raw labels at initial display. Reject a newly malformed live avatar.
            next.accounts.forEachIndexed { index, account ->
                if (account is MailDisplayAccount && account.avatar != (old.accounts[index] as MailDisplayAccount).avatar) {
                    val value = when (val avatar = account.avatar) {
                        is Avatar.Monogram -> avatar.value
                        is Avatar.Icon -> avatar.name
                        is Avatar.Image -> avatar.uri
                    }
                    if (value.hasUnpairedSurrogate()) return retire()
                }
            }
        }
        val rows = next.accounts.associateBy { it.id }
        if (rows.size != next.accounts.size || rows[UnifiedAccountId] is MailDisplayAccount) return retire()
        accounts = rows
        state = next
        return MenuChange.REFRESH
    }

    fun account(id: AccountId?) = accounts[id]

    fun label(context: Context, id: AccountId?): String =
        accounts[id]?.let { context.menuAccountLabel(it, checkNotNull(state).accounts) }.orEmpty()

    fun select(id: AccountId, present: Boolean) = finish(present && id in accounts)
    fun add() = finish(true)

    private fun finish(allowed: Boolean): Boolean {
        if (closed || state == null) return false
        close()
        return allowed
    }

    private fun retire(): MenuChange {
        close()
        return MenuChange.RETIRE
    }

    override fun close() {
        closed = true
    }
}

private fun String.hasUnpairedSurrogate(): Boolean {
    var index = 0
    while (index < length) {
        val char = this[index++]
        if (char.isHighSurrogate()) {
            if (index == length || !this[index++].isLowSurrogate()) return true
        } else if (char.isLowSurrogate()) return true
    }
    return false
}
