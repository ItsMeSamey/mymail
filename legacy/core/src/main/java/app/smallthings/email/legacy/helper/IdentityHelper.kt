package app.smallthings.email.legacy.helper

import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mail.Message.RecipientType
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.LegacyAccount

object IdentityHelper {
    private val RECIPIENT_TYPES = listOf(
        RecipientType.TO,
        RecipientType.CC,
        RecipientType.X_ORIGINAL_TO,
        RecipientType.DELIVERED_TO,
        RecipientType.X_ENVELOPE_TO,
    )

    /**
     * Find the identity a message was sent to.
     *
     * @param account
     * The account the message belongs to.
     * @param message
     * The message to get the recipients from.
     *
     * @return The identity the message was sent to, or the account's default identity if it
     * couldn't be determined which identity this message was sent to.
     *
     * @see LegacyAccount.findIdentity
     */
    @JvmStatic
    fun getRecipientIdentityFromMessage(account: LegacyAccount, message: Message): Identity {
        val recipient: Identity? = RECIPIENT_TYPES.asSequence()
            .flatMap { recipientType -> message.getRecipients(recipientType).asSequence() }
            .map { address -> account.findIdentity(address) }
            .filterNotNull()
            .firstOrNull()

        return recipient ?: account.getIdentity(0)
    }

    /**
     * Find the identity a message was sent from.
     *
     * @param account
     * The account the message belongs to.
     * @param message
     * The message to get the sender from.
     *
     * @return The identity the message was sent from, or `null` if it couldn't be determined which
     * identity sent this message.
     *
     * @see LegacyAccount.findIdentity
     */
    @JvmStatic
    fun getSenderIdentityFromMessage(account: LegacyAccount, message: Message): Identity? {
        return message.from.firstNotNullOfOrNull { address -> account.findIdentity(address) }
    }
}
