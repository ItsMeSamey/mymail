package app.smallthings.email.legacy.ui.compose

import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.ui.theme.api.ReverbDropdownOwner
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.legacy.ui.identity.IdentityFormatter
import java.util.function.BiConsumer
import java.util.function.BooleanSupplier
import smallthingz.ui.common.DropdownContent
import smallthingz.ui.common.DropdownField

/** Adapts live account/identity choices to the library's explicit-activation dropdown. */
class NativeComposerIdentityDropdown(
    private val host: FrameLayout,
    private val staticLabel: TextView,
    private val staticValue: TextView,
    private val accounts: LegacyAccountManager,
    private val formatter: IdentityFormatter,
    private val canSelect: BooleanSupplier,
    private val onChoice: BiConsumer<LegacyAccount, Identity>,
) : AutoCloseable {
    private data class Sender(val accountId: AccountId, val identity: Identity)

    private val group = ReverbDropdownOwner(host) { canSelect.asBoolean }
    private var field: DropdownField<Sender>? = null
    private var current: Sender? = null

    fun bind(account: LegacyAccount, identity: Identity) = bind(Sender(account.id, identity))

    private fun bind(selected: Sender) {
        current = selected
        val available = accounts.findAll().takeIf { choices -> choices.any { it.id == selected.accountId } }.orEmpty()
        val labels = buildMap {
            for (source in available) for (candidate in source.identities) {
                val address = formatter.getEmailDisplayName(candidate)
                val description = candidate.description?.takeIf { it.isNotBlank() && it != address }
                val accountName = source.profile.name.takeIf { available.size > 1 }
                put(Sender(source.id, candidate), listOfNotNull(description, address, accountName).distinct().joinToString(" \u00b7 "))
            }
        }
        val content = DropdownContent(
            staticLabel.text.toString(), selected, labels.keys.toList(),
            optionLabel = { sender -> labels[sender] ?: formatter.getEmailDisplayName(sender.identity) },
        )
        group.bindTheme()
        val control = field?.also { it.bind(content) } ?: group.field(host.context, content, onSelected = ::choose)
            .also {
                field = it
                host.addView(it.view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT))
            }
        staticValue.text = selected.identity.email
        val fallback = if (control.view.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        staticLabel.visibility = fallback
        staticValue.visibility = fallback
    }

    private fun choose(sender: Sender) {
        val selected = current ?: return
        if (!canSelect.asBoolean || sender == selected) return
        if (accounts.findById(selected.accountId) == null) {
            bind(selected)
            return
        }
        val target = accounts.findById(sender.accountId)
        val identity = target?.identities?.firstOrNull { it == sender.identity }
        if (target != null && identity != null) {
            onChoice.accept(target, identity)
        } else {
            bind(selected)
        }
    }

    fun dismiss(): Boolean {
        val wasExpanded = group.isExpanded
        group.dismiss()
        return wasExpanded
    }

    override fun close() {
        field?.close()
        field = null
        current = null
        group.close()
    }
}
