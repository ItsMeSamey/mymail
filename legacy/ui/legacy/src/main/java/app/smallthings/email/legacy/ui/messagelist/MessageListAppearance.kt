package app.smallthings.email.legacy.ui.messagelist

import android.os.Parcelable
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
