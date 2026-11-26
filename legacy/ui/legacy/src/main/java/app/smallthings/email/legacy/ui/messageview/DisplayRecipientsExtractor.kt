package app.smallthings.email.legacy.ui.messageview

import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.legacy.mail.Address

/**
 * Extract recipient names from a message to display them in the message view.
 *
 * This class extracts up to [maxNumberOfDisplayRecipients] recipients from the message and converts them to their
 * display name using an [MessageViewRecipientFormatter].
 */
internal class DisplayRecipientsExtractor(
    private val recipientFormatter: MessageViewRecipientFormatter,
    private val maxNumberOfDisplayRecipients: Int,
) {
    fun extractDisplayRecipients(message: Message, account: LegacyAccount): DisplayRecipients =
        format(selectDisplayRecipients(message, account), account, lookupContacts = true)

    fun selectDisplayRecipients(message: Message, account: LegacyAccount): DisplayRecipientAddresses {
        val toRecipients = message.getRecipients(Message.RecipientType.TO)
        val ccRecipients = message.getRecipients(Message.RecipientType.CC)
        val bccRecipients = message.getRecipients(Message.RecipientType.BCC)

        val numberOfRecipients = toRecipients.size + ccRecipients.size + bccRecipients.size

        val identityAddress = sequenceOf(toRecipients, ccRecipients, bccRecipients)
            .flatMap { addressArray -> addressArray.asSequence() }
            .filter { address -> account.isAnIdentity(address) }
            .firstOrNull()

        val maxAdditionalRecipients = if (identityAddress != null) {
            maxNumberOfDisplayRecipients - 1
        } else {
            maxNumberOfDisplayRecipients
        }

        val addresses = sequenceOf(toRecipients, ccRecipients, bccRecipients)
            .flatMap { addressArray -> addressArray.asSequence() }
            .filter { address -> address !== identityAddress }
            .take(maxAdditionalRecipients)
            .toList()

        val displayedAddresses = if (identityAddress != null) listOf(identityAddress) + addresses else addresses
        return DisplayRecipientAddresses(displayedAddresses, numberOfRecipients)
    }

    fun format(
        recipients: DisplayRecipientAddresses,
        account: LegacyAccount,
        lookupContacts: Boolean,
    ): DisplayRecipients {
        val names = recipients.addresses.map { address ->
            recipientFormatter.getDisplayName(address, account, lookupContacts)
        }
        return DisplayRecipients(names, recipients.numberOfRecipients)
    }
}

internal data class DisplayRecipientAddresses(
    val addresses: List<Address>,
    val numberOfRecipients: Int,
)

internal data class DisplayRecipients(
    val recipientNames: List<CharSequence>,
    val numberOfRecipients: Int,
)

internal data class ReaderHeaderNames(val sender: CharSequence, val recipients: DisplayRecipients)
