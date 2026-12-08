package app.smallthings.email.compat.feature.widget.message.list

import app.smallthings.email.compat.legacy.mailstore.MessageDetailsAccessor
import app.smallthings.email.compat.legacy.mailstore.MessageMapper
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.legacy.helper.MessageHelper
import app.smallthings.email.legacy.ui.helper.DisplayAddressHelper
import java.util.Calendar
import java.util.GregorianCalendar
import java.util.Locale
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.preference.display.visualSettings.message.list.MessageListPreferencesManager

internal class MessageListItemMapper(
    private val messageHelper: MessageHelper,
    private val account: LegacyAccount,
    private val messageListPreferencesManager: MessageListPreferencesManager,
) : MessageMapper<MessageListItem> {
    private val calendar: Calendar = Calendar.getInstance()
    private var lastMonth = -1
    private var lastMonthLocale: Locale? = null
    private var lastMonthName: String? = null

    override fun map(message: MessageDetailsAccessor): MessageListItem {
        val fromAddresses = message.fromAddresses
        val toAddresses = message.toAddresses
        val previewResult = message.preview
        val previewText = if (previewResult.isPreviewTextAvailable) previewResult.previewText else ""
        val messageId = message.id
        val messageDate = message.messageDate
        val showRecipients = DisplayAddressHelper.shouldShowRecipients(account, message.folderId, message.isInOutbox)
        val displayAddress = if (showRecipients) toAddresses.firstOrNull() else fromAddresses.firstOrNull()
        val displayName = if (showRecipients) {
            val messageListSettings = messageListPreferencesManager.getConfig()
            messageHelper.getRecipientDisplayNames(
                addresses = toAddresses.toTypedArray(),
                isShowCorrespondentNames = messageListSettings.isShowCorrespondentNames,
                isChangeContactNameColor = messageListSettings.isChangeContactNameColor,
                contactNameColor = messageListSettings.contactNameColor,
            ).toString()
        } else {
            messageHelper.getSenderDisplayName(displayAddress).toString()
        }

        return MessageListItem(
            displayName = displayName,
            displayDate = formatDate(messageDate),
            subject = message.subject.orEmpty(),
            preview = previewText,
            isRead = message.isRead,
            hasAttachments = message.hasAttachments,
            threadCount = message.threadCount,
            accountColor = account.profile.color,
            messageReference = MessageReference(account.id, message.folderId, message.messageServerId),
            uniqueId = createUniqueId(account, messageId),
            sortMessageDate = messageDate,
            sortDatabaseId = messageId,
        )
    }

    @Suppress("ImplicitDefaultLocale")
    private fun formatDate(date: Long): String {
        calendar.timeInMillis = date
        val dayOfMonth = calendar.get(Calendar.DAY_OF_MONTH)
        val month = calendar.get(Calendar.MONTH)
        val locale = Locale.getDefault()
        // Other calendars can have year-dependent month names.
        if (month != lastMonth || locale != lastMonthLocale || calendar.javaClass != GregorianCalendar::class.java) {
            lastMonthName = calendar.getDisplayName(Calendar.MONTH, Calendar.SHORT, locale)
            lastMonth = month
            lastMonthLocale = locale
        }

        return String.format("%d %s", dayOfMonth, lastMonthName)
    }

    private fun createUniqueId(account: LegacyAccount, messageId: Long): Long {
        return ((account.accountNumber + 1).toLong() shl ACCOUNT_NUMBER_BIT_SHIFT) + messageId
    }

    private companion object {
        const val ACCOUNT_NUMBER_BIT_SHIFT = 52
    }
}
