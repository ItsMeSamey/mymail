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
        val available = accounts.findAll()
        val choices = if (available.none { it.id == selected.accountId }) emptyList() else buildSet<Sender> {
            for (source in available) for (identity in source.identities) {
                if (!identity.email.isNullOrBlank()) add(Sender(source.id, identity))
            }
        }.toList()
        val missingAddress = host.resources.getString(R.string.account_setup_auto_discovery_validation_error_email_address_required)
        // Display matches never replace a draft's signature or Reply-To.
        val selectedOption = if (!selected.draftSnapshot) selected else choices.singleOrNull {
            it.accountId == selected.accountId && it.identity.email == selected.identity.email &&
                it.identity.name.orEmpty() == selected.identity.name.orEmpty()
        } ?: selected
        val content = ReverbChoiceContent(
            staticLabel.text.toString(), selectedOption, choices,
            optionLabel = { sender -> sender.identity.senderAddressLabel.ifEmpty { missingAddress } },
        )
        group.bindTheme()
        val control = field?.also { it.bind(content) } ?: group.field(host.context, content, onSelected = ::choose)
            .also {
                field = it
                host.addView(it.view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT))
            }
        staticValue.text = selected.identity.senderAddressLabel.ifEmpty { missingAddress }
        val fallback = if (control.view.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        staticLabel.visibility = fallback
        staticValue.visibility = fallback
    }

    private fun choose(sender: Sender) {
        val selected = current ?: return
        if (!canSelect.asBoolean || sender == selected || sender.draftSnapshot) return
        val source = accounts.findById(selected.accountId)
        val target = if (source == null || selected.accountId == sender.accountId) source else accounts.findById(sender.accountId)
        val identity = target?.identities?.firstOrNull { it == sender.identity && !it.email.isNullOrBlank() }
        if (current !== selected || !canSelect.asBoolean) return
        if (target == null || identity == null) bind(selected) else onChoice.accept(target, identity)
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
