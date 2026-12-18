package app.smallthings.email.legacy.helper

import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mail.Message.RecipientType
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.LegacyAccount

object IdentityHelper {
    private val RECIPIENT_TYPES = arrayOf(
        RecipientType.TO, RecipientType.CC, RecipientType.X_ORIGINAL_TO,
        RecipientType.DELIVERED_TO, RecipientType.X_ENVELOPE_TO,
    )

    /** Keep header and address order, loading each MIME header only on a prior miss. */
    @JvmStatic
    fun getRecipientIdentityFromMessage(account: LegacyAccount, message: Message): Identity {
        for (type in RECIPIENT_TYPES) {
            for (address in message.getRecipients(type)) account.findIdentity(address)?.let { return it }
        }
        return account.getIdentity(0)
    }

    /** Drafts without metadata keep their current identity if no From address matches. */
    @JvmStatic
    fun getSenderIdentityFromMessage(account: LegacyAccount, message: Message): Identity? {
        return message.from.firstNotNullOfOrNull { address -> account.findIdentity(address) }
    }
}
