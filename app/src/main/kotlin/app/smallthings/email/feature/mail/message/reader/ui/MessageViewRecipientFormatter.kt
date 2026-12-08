package app.smallthings.email.legacy.ui.messageview

import android.content.res.Resources
import app.smallthings.email.legacy.helper.ContactNameProvider
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.android.R
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.preference.display.visualSettings.message.list.MessageListPreferencesManager

/**
 * Get the display name for a recipient to be shown in the message view screen.
 */
internal interface MessageViewRecipientFormatter {
    fun getDisplayName(address: Address, account: LegacyAccount, lookupContact: Boolean = true): CharSequence
}

internal class RealMessageViewRecipientFormatter(
    private val contactNameProvider: ContactNameProvider,
    private val showCorrespondentNames: Boolean,
    private val showContactNames: Boolean,
    private val meText: String,
) : MessageViewRecipientFormatter {
    override fun getDisplayName(address: Address, account: LegacyAccount, lookupContact: Boolean): CharSequence {
        val identity = account.findIdentity(address)
        if (identity != null) {
            return getIdentityName(identity, account)
        }

        return if (!showCorrespondentNames) {
            address.address
        } else if (lookupContact && showContactNames) {
            contactNameProvider.getNameForAddress(address.address) ?: buildDisplayName(address)
        } else {
            buildDisplayName(address)
        }
    }

    private fun getIdentityName(identity: Identity, account: LegacyAccount): String {
        return if (account.identities.size == 1) {
            meText
        } else {
            identity.description ?: identity.name ?: identity.email ?: meText
        }
    }

    private fun buildDisplayName(address: Address): CharSequence {
        return address.personal?.takeIf {
            it.isNotBlank() && !it.equals(meText, ignoreCase = true) && !isSpoofAddress(it)
        } ?: address.address
    }

    private fun isSpoofAddress(displayName: String): Boolean {
        val atIndex = displayName.indexOf('@')
        return if (atIndex > 0) {
            displayName[atIndex - 1] != '('
        } else {
            false
        }
    }
}

internal fun createMessageViewRecipientFormatter(
    contactNameProvider: ContactNameProvider,
    resources: Resources,
    messageListPreferencesManager: MessageListPreferencesManager,
): MessageViewRecipientFormatter {
    val messageListSettings = messageListPreferencesManager.getConfig()
    return RealMessageViewRecipientFormatter(
        contactNameProvider = contactNameProvider,
        showCorrespondentNames = messageListSettings.isShowCorrespondentNames,
        showContactNames = messageListSettings.isShowContactName,
        meText = resources.getString(R.string.message_view_to_me_text),
    )
}
