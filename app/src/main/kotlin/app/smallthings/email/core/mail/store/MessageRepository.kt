package app.smallthings.email.legacy.mailstore

import app.smallthings.email.compat.legacy.mailstore.MessageStoreManager
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.mail.Header
import app.smallthings.email.legacy.mail.internet.MimeUtility
import app.smallthings.email.legacy.mail.internet.MimeMessage

class MessageRepository(private val messageStoreManager: MessageStoreManager) {
    fun getHeaders(messageReference: MessageReference): List<Header> =
        messageStoreManager.getMessageStore(messageReference.accountId)
            .getHeaders(messageReference.folderId, messageReference.uid)

    fun getMessageDetails(messageReference: MessageReference): MessageDetails {
        val fields = messageStoreManager.getMessageStore(messageReference.accountId)
            .getMessageDetailFields(messageReference.folderId, messageReference.uid)
        return MessageDetails(
            date = fields[0].parseDate(),
            from = fields[1].parseAddresses(),
            sender = fields[2].parseAddresses().firstOrNull(),
            replyTo = fields[3].parseAddresses(),
            to = fields[4].parseAddresses(),
            cc = fields[5].parseAddresses(),
            bcc = fields[6].parseAddresses(),
        )
    }

    private fun String?.parseAddresses(): List<Address> = Address.parse(MimeUtility.unfold(this)).toList()

    private fun String?.parseDate(): MessageDate {
        if (this == null) return MessageDate.MissingDate
        val parsed = MimeMessage.parseSentDateHeader(this) ?: return MessageDate.InvalidDate(this)
        return MessageDate.ValidDate(parsed)
    }
}
