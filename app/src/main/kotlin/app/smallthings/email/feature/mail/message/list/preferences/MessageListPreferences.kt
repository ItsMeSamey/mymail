package app.smallthings.email.feature.mail.message.list.preferences

import app.smallthings.email.legacy.FontSizes
import app.smallthings.email.core.preference.display.visualSettings.message.list.MessageListDateTimeFormat

/**
 * Represents the user's preferences for the message list view.
 *
 * This data class holds various settings that control the appearance and behavior of the message list,
 * such as conversation grouping and display options for individual messages.
 *
 * @property groupConversations Whether to group messages by conversation.
 * @property showMessageAvatar Whether to display the contact's avatar.
 * @property senderAboveSubject Whether to display sender information above the subject.
 * @property excerptLines The number of lines to show for a message excerpt.
 * @property dateTimeFormat The format for displaying the date and time of messages.
 */
data class MessageListPreferences(
    val groupConversations: Boolean,
    val showMessageAvatar: Boolean,
    val senderAboveSubject: Boolean,
    val excerptLines: Int,
    val dateTimeFormat: MessageListDateTimeFormat,
    val typography: MessageListTypography = MessageListTypography(),
    val showAccountIndicator: Boolean = false,
)

/** Snapshot the actual stored values; default and nonpositive sizes retain the row's theme. */
data class MessageListTypography(
    private val sender: Int = FontSizes.FONT_DEFAULT,
    private val subject: Int = FontSizes.FONT_DEFAULT,
    private val preview: Int = FontSizes.FONT_DEFAULT,
    private val date: Int = FontSizes.FONT_DEFAULT,
) {
    internal constructor(fonts: FontSizes) : this(fonts.messageListSender, fonts.messageListSubject,
        fonts.messageListPreview, fonts.messageListDate)

    val senderSizeSp = sender.sizeSp()
    val subjectSizeSp = subject.sizeSp()
    val previewSizeSp = preview.sizeSp()
    val dateSizeSp = date.sizeSp()

    private fun Int.sizeSp(): Float? = if (this > 0) toFloat() else null
}
