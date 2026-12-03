package app.smallthings.email.legacy.ui.messagelist

import app.smallthings.email.compat.legacy.mailstore.MessageDetailsAccessor
import app.smallthings.email.compat.legacy.mailstore.MessageMapper
import app.smallthings.email.compat.legacy.message.extractors.PreviewResult.PreviewType
import app.smallthings.email.legacy.contacts.ContactLetterBitmapCreator
import app.smallthings.email.legacy.helper.MessageHelper
import app.smallthings.email.legacy.ui.helper.DisplayAddressHelper
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.preference.display.visualSettings.message.list.MessageListPreferencesManager

class MessageListItemMapper(
    private val messageHelper: MessageHelper,
    private val account: LegacyAccount,
    private val messageListPreferencesManager: MessageListPreferencesManager,
    private val contactLetterBitmapCreator: ContactLetterBitmapCreator?,
) : MessageMapper<MessageListItem> {

    override fun map(message: MessageDetailsAccessor): MessageListItem {
        val fromAddresses = message.fromAddresses
        val toAddresses = message.toAddresses
        val previewResult = message.preview
        val isMessageEncrypted = previewResult.previewType == PreviewType.ENCRYPTED
        val previewText = if (previewResult.isPreviewTextAvailable) previewResult.previewText else ""
        val uniqueId = createUniqueId(account, message.id)
        val showRecipients = DisplayAddressHelper.shouldShowRecipients(account, message.folderId, message.isInOutbox)
        val displayAddress = if (showRecipients) toAddresses.firstOrNull() else fromAddresses.firstOrNull()
        val messageListSettings = messageListPreferencesManager.getConfig()
        val displayName = if (showRecipients) {
            messageHelper.getRecipientDisplayNames(
                addresses = toAddresses.toTypedArray(),
                isShowCorrespondentNames = messageListSettings.isShowCorrespondentNames,
                isChangeContactNameColor = messageListSettings.isChangeContactNameColor,
                contactNameColor = messageListSettings.contactNameColor,
            )
        } else {
            messageHelper.getSenderDisplayName(displayAddress)
        }

        return MessageListItem(
            account,
            message.subject,
            message.threadCount,
            message.messageDate,
            message.internalDate,
            displayName,
            displayAddress,
            displayMessageDateTime = "undefined",
            previewText,
            isMessageEncrypted,
            message.isRead,
            message.isStarred,
            message.isAnswered,
            message.isForwarded,
            message.hasAttachments,
            uniqueId,
            message.folderId,
            message.messageServerId,
            message.id,
            message.threadRoot,
            contactColor = displayAddress?.let { displayAddress ->
                contactLetterBitmapCreator?.calcUnknownContactColor(displayAddress)
            } ?: -1,
            isInOutbox = message.isInOutbox,
            uidValidity = message.uidValidity,
            fromAddress = fromAddresses.firstOrNull(),
        )
    }

    private fun createUniqueId(account: LegacyAccount, messageId: Long): Long {
        return ((account.accountNumber + 1).toLong() shl 52) + messageId
    }
}
