package app.smallthings.email.legacy.ui.compose

import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.ui.theme.api.ReverbDropdownOwner
import app.smallthings.email.android.R
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.legacy.ui.identity.IdentityFormatter
import java.util.function.BiConsumer
import java.util.function.BooleanSupplier
import app.smallthings.email.core.ui.theme.api.ReverbChoiceContent
import app.smallthings.email.core.ui.theme.api.ReverbChoiceField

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
    private data class Sender(val accountId: AccountId, val identity: Identity, val draftSnapshot: Boolean = false)

    private val group = ReverbDropdownOwner(host) { canSelect.asBoolean }
    private var field: ReverbChoiceField<Sender>? = null
    private var current: Sender? = null

    fun bind(account: LegacyAccount, identity: Identity, draftSnapshot: Boolean = false) =
        bind(Sender(account.id, identity, draftSnapshot))

    private fun bind(selected: Sender) {
        current = selected
        val available = accounts.findAll().takeIf { choices -> choices.any { it.id == selected.accountId } }.orEmpty()
        val choices = available.flatMap { source ->
            source.identities.filterNot { it.email.isNullOrBlank() }.map { Sender(source.id, it) }
        }.distinct()
        val missingAddress = host.resources.getString(R.string.account_setup_auto_discovery_validation_error_email_address_required)
        // Draft headers carry the sender name and email, but omit account-only identity fields.
        val selectedOption = if (selected.draftSnapshot) {
            choices.singleOrNull { option ->
                option.accountId == selected.accountId && option.identity.email == selected.identity.email &&
                    option.identity.name.orEmpty() == selected.identity.name.orEmpty()
            } ?: selected
        } else {
            selected
        }
        val content = ReverbChoiceContent(
            staticLabel.text.toString(), selectedOption, choices,
            optionLabel = { sender -> formatter.getDisplayName(sender.identity).ifEmpty { missingAddress } },
        )
        group.bindTheme()
        val control = field?.also { it.bind(content) } ?: group.field(host.context, content, onSelected = ::choose)
            .also {
                field = it
                host.addView(it.view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT))
            }
        staticValue.text = formatter.getDisplayName(selected.identity).ifEmpty { missingAddress }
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
