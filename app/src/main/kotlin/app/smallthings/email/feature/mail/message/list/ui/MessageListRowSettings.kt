package app.smallthings.email.legacy.ui.messagelist

import app.smallthings.email.core.preference.display.DisplaySettings
import app.smallthings.email.legacy.FontSizes
import app.smallthings.email.core.preference.display.visualSettings.message.list.MessageListDateTimeFormat
import app.smallthings.email.feature.mail.message.list.preferences.MessageListPreferences
import app.smallthings.email.feature.mail.message.list.preferences.MessageListTypography

/** Screen-owned row settings. Grouping follows the list the adapter has actually committed. */
internal class MessageListRowSettings(private val fonts: FontSizes, private val showAccountIndicator: Boolean) {
    private lateinit var flat: MessageListPreferences
    private lateinit var threaded: MessageListPreferences

    private var fontRevision = 0L

    val dateTimeFormat: MessageListDateTimeFormat get() = flat.dateTimeFormat

    fun forGrouping(grouped: Boolean): MessageListPreferences {
        val published = if (grouped) threaded else flat
        // Legacy imports may mutate fonts before the next settings update/resume. A rebind must see them,
        // but must not consume the change notification for other, already-mounted holders.
        if (fontRevision == fonts.messageListChanges.value) return published
        return published.copy(typography = MessageListTypography(fonts))
    }

    fun update(display: DisplaySettings): Boolean {
        val settings = display.visualSettings.messageListSettings
        val revision = fonts.messageListChanges.value
        val next = MessageListPreferences(
            typography = MessageListTypography(fonts),
            excerptLines = settings.previewLines,
            senderAboveSubject = display.inboxSettings.isMessageListSenderAboveSubject,
            showMessageAvatar = settings.isShowContactPicture,
            groupConversations = false,
            showAccountIndicator = showAccountIndicator,
            dateTimeFormat = settings.dateTimeFormat,
        )
        fontRevision = revision
        if (::flat.isInitialized && flat == next) return false
        flat = next
        threaded = next.copy(groupConversations = true)
        return true
    }
}
