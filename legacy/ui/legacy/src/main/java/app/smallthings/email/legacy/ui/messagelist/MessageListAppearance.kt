package app.smallthings.email.legacy.ui.messagelist

import android.os.Parcelable
import app.smallthings.email.core.preference.display.DisplaySettings
import app.smallthings.email.legacy.FontSizes
import kotlinx.parcelize.IgnoredOnParcel
import kotlinx.parcelize.Parcelize
import app.smallthings.email.core.preference.display.visualSettings.message.list.MessageListDateTimeFormat
import app.smallthings.email.core.preference.display.visualSettings.message.list.UiDensity

@Parcelize
data class MessageListAppearance(
    @IgnoredOnParcel
    val fontSizes: FontSizes = FontSizes(),
    val previewLines: Int,
    val stars: Boolean,
    val senderAboveSubject: Boolean,
    val showContactPicture: Boolean,
    val showingThreadedList: Boolean,
    val backGroundAsReadIndicator: Boolean,
    /**
     * Whether to show an account color indicator on the left side of the message item.
     */
    val showAccountIndicator: Boolean,
    val density: UiDensity,
    val dateTimeFormat: MessageListDateTimeFormat,
) : Parcelable

/** Screen-owned row settings. Grouping follows the list the adapter has actually committed. */
internal class MessageListRowSettings(private val fonts: FontSizes, private val showAccountIndicator: Boolean) {
    private lateinit var flat: MessageListAppearance
    private lateinit var threaded: MessageListAppearance
    private var fontValues = emptyList<Int>()

    val dateTimeFormat: MessageListDateTimeFormat get() = flat.dateTimeFormat

    fun forGrouping(grouped: Boolean): MessageListAppearance = if (grouped) threaded else flat

    fun update(display: DisplaySettings): Boolean {
        val settings = display.visualSettings.messageListSettings
        val next = MessageListAppearance(
            fontSizes = fonts,
            previewLines = settings.previewLines,
            stars = display.inboxSettings.isShowMessageListStars,
            senderAboveSubject = display.inboxSettings.isMessageListSenderAboveSubject,
            showContactPicture = settings.isShowContactPicture,
            showingThreadedList = false,
            backGroundAsReadIndicator = settings.isUseBackgroundAsUnreadIndicator,
            showAccountIndicator = showAccountIndicator,
            density = settings.uiDensity,
            dateTimeFormat = settings.dateTimeFormat,
        )
        // FontSizes is mutated in place by settings and import. Compare the four row values by value.
        val nextFonts = listOf(
            fonts.messageListSender, fonts.messageListSubject, fonts.messageListPreview, fonts.messageListDate,
        )
        if (::flat.isInitialized && flat == next && nextFonts == fontValues) return false
        flat = next
        threaded = next.copy(showingThreadedList = true)
        fontValues = nextFonts
        return true
    }
}
