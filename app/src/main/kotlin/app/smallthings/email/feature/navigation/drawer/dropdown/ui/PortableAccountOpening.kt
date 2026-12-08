package app.smallthings.email.feature.navigation.drawer.dropdown.ui

import android.content.Context
import app.smallthings.email.android.R
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.avatar.Avatar
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.DisplayAccount
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.MailDisplayAccount
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.UnifiedDisplayAccount
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import org.smallthingz.ui.NativeAccountMenu
import org.smallthingz.ui.ChoiceDecoration
import org.smallthingz.ui.NativeSemanticPalette

/** One immutable Android projection belongs to one Rust opening and one owner snapshot. */
internal class PortableAccountOpening : AutoCloseable {
    private var handle = 0L
    private var frame = IntArray(0)
    private var accounts: List<DisplayAccount> = emptyList()
    private var selected: AccountId? = null
    private var indices: Map<AccountId, Int> = emptyMap()
    val selectedId: AccountId? get() = frame.indices.step(NativeAccountMenu.ROW_WORDS)
        .firstOrNull { frame[it + 1] and 4 != 0 }?.let { accounts[frame[it]].id }
    val ids: List<AccountId> get() = frame.indices.step(NativeAccountMenu.ROW_WORDS).map { accounts[frame[it]].id }

    fun projectIfLinked(state: DrawerContract.State): Int? = try {
        project(state)
    } catch (_: UnsatisfiedLinkError) {
        null
    } catch (_: NoClassDefFoundError) {
        null
    }

    fun project(state: DrawerContract.State): Int {
        val count = state.accounts.size
        val size = Math.multiplyExact(count, NativeAccountMenu.ROW_WORDS)
        val words = if (frame.size == size) frame else IntArray(size)
        val onlyCounts = handle != 0L && selected == state.selectedAccountId && accounts.size == count &&
            accounts.indices.all { sameProfile(accounts[it], state.accounts[it]) }
        val input = if (onlyCounts) {
            val buffer = ByteBuffer.allocate(Math.addExact(1, Math.multiplyExact(count, 8))).put(2.toByte())
            for (account in state.accounts) buffer.putInt(account.unreadMessageCount).putInt(account.starredMessageCount)
            buffer.array()
        } else snapshot(state)
        val result = NativeAccountMenu.project(handle, input, words)
        if (result < 0) return result.toInt()
        val change = if (handle == 0L) {
            handle = result
            NativeAccountMenu.REFRESH
        } else result.toInt()
        if (change == NativeAccountMenu.REFRESH) {
            frame = words
            accounts = state.accounts
            selected = state.selectedAccountId
            if (!onlyCounts) indices = frame.indices.step(NativeAccountMenu.ROW_WORDS).associateBy { accounts[frame[it]].id }
        }
        return change
    }

    fun label(context: Context, id: AccountId?): String {
        val offset = indices[id] ?: return ""
        val kind = frame[offset + 1] and 3
        if (kind == 0) return context.getString(R.string.integrated_inbox_title)
        val mail = accounts[frame[offset]] as MailDisplayAccount
        return when (kind) {
            1 -> mail.name
            2 -> mail.email
            3 -> context.getString(R.string.home_manage_account_label, mail.name, mail.email)
            else -> error("Unknown account label")
        }
    }

    fun option(
        context: Context,
        id: AccountId?,
        previous: ChoiceDecoration?,
        avatarPalette: NativeSemanticPalette,
    ): ChoiceDecoration? {
        val at = indices[id] ?: return null
        val leading = context.accountLeading(accounts[frame[at]], previous, avatarPalette)
        return context.homeOptionContent(leading, frame[at + 2], frame[at + 4], previous,
            unreadForm = frame[at + 3], starredForm = frame[at + 5])
    }

    fun add(): Boolean = NativeAccountMenu.finish(handle, NativeAccountMenu.ADD, 0, 0, true)

    fun select(id: AccountId, present: Boolean): Boolean = id.value.toLongs { high, low ->
        NativeAccountMenu.finish(handle, NativeAccountMenu.SELECT, high, low, present)
    }

    override fun close() {
        if (handle != 0L) NativeAccountMenu.close(handle)
        handle = 0
    }
}

internal fun DataOutputStream.id(id: AccountId) {
    id.value.toLongs { high, low -> writeLong(high); writeLong(low) }
}

internal fun DataOutputStream.text(value: String) {
    writeInt(value.length)
    writeChars(value)
}

private fun snapshot(state: DrawerContract.State): ByteArray {
    val bytes = ByteArrayOutputStream()
    DataOutputStream(bytes).use { out ->
        val selected = state.selectedAccountId
        out.writeByte(if (selected == null) 0 else 1)
        if (selected != null) out.id(selected)
        for (account in state.accounts) {
            when (account) {
                is UnifiedDisplayAccount -> out.writeByte(0)
                is MailDisplayAccount -> {
                    out.writeByte(1)
                    out.id(account.id)
                    out.text(account.name)
                    out.text(account.email)
                    out.writeInt(account.color)
                    when (val avatar = account.avatar) {
                        is Avatar.Monogram -> { out.writeByte(0); out.text(avatar.value) }
                        is Avatar.Icon -> { out.writeByte(1); out.text(avatar.name) }
                        is Avatar.Image -> { out.writeByte(2); out.text(avatar.uri) }
                    }
                }
            }
            out.writeInt(account.unreadMessageCount)
            out.writeInt(account.starredMessageCount)
        }
    }
    return bytes.toByteArray()
}

private fun sameProfile(old: DisplayAccount, next: DisplayAccount): Boolean =
    old === next || when (old) {
        is UnifiedDisplayAccount -> next is UnifiedDisplayAccount
        is MailDisplayAccount -> next is MailDisplayAccount && old.id == next.id && old.name == next.name &&
            old.email == next.email && old.color == next.color && old.avatar == next.avatar
    }
