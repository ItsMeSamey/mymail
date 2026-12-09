package app.smallthings.email.legacy.notification

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import app.smallthings.email.android.R
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.core.common.notification.NotificationActionTokens as Tokens
import app.smallthings.email.feature.account.AccountId
import org.smallthingz.ui.NativeMailNotification as Native

internal data class NewMailNotificationData(
    val cancelNotificationIds: List<Int>,
    val baseNotificationData: BaseNotificationData,
    val singleNotificationData: List<SingleNotificationData>,
    val summaryNotificationData: SummaryNotificationData?,
)

internal data class BaseNotificationData(
    val accountId: AccountId,
    val accountName: String,
    val messagesNotificationChannelVersion: Int,
    val groupKey: String,
    val color: Int,
    val newMessagesCount: Int,
    val lockScreenNotificationData: LockScreenNotificationData,
    val appearance: NotificationAppearance,
)

internal sealed interface LockScreenNotificationData {
    object None : LockScreenNotificationData
    object AppName : LockScreenNotificationData
    object Public : LockScreenNotificationData
    object MessageCount : LockScreenNotificationData
    data class SenderNames(val senderNames: String) : LockScreenNotificationData
}

internal data class NotificationAppearance(
    val ringtone: String?,
    val vibrationPattern: LongArray?,
    val ledColor: Int?,
)

internal data class SingleNotificationData(
    val notificationId: Int,
    val isSilent: Boolean,
    val timestamp: Long,
    val content: NotificationContent,
    val actions: List<NotificationAction>,
    val wearActions: List<WearNotificationAction>,
    val addLockScreenNotification: Boolean,
)

internal sealed interface SummaryNotificationData

internal data class SummarySingleNotificationData(
    val singleNotificationData: SingleNotificationData,
) : SummaryNotificationData

internal data class SummaryInboxNotificationData(
    val notificationId: Int,
    val isSilent: Boolean,
    val timestamp: Long,
    val content: List<CharSequence>,
    val additionalMessagesCount: Int,
    val messageReferences: List<MessageReference>,
    val actions: List<SummaryNotificationAction>,
    val wearActions: List<SummaryWearNotificationAction>,
) : SummaryNotificationData

/** The same persisted action is edited in Settings and selected by the Rust notification plan. */
internal enum class NotificationAction(
    val token: String,
    val nativeId: Int,
    @StringRes val labelRes: Int,
    @DrawableRes val iconRes: Int,
) {
    Reply(Tokens.REPLY, Native.REPLY, R.string.notification_action_reply, R.drawable.ic_reply),
    MarkAsRead(Tokens.MARK_AS_READ, Native.READ, R.string.notification_action_mark_as_read, R.drawable.ic_mark_email_read),
    Delete(Tokens.DELETE, Native.DELETE, R.string.notification_action_delete, R.drawable.ic_delete),
    Archive(Tokens.ARCHIVE, Native.ARCHIVE, R.string.notification_action_archive, R.drawable.ic_archive),
    Spam(Tokens.SPAM, Native.SPAM, R.string.notification_action_spam, R.drawable.ic_report),
    Star(Tokens.STAR, Native.STAR, R.string.notification_action_star, R.drawable.ic_star);

    companion object {
        fun fromToken(token: String) = entries.firstOrNull { it.token == token }
        fun fromNative(id: Int) = entries.first { it.nativeId == id }

        private val supported = Tokens.DEFAULT_ORDER.map { it to requireNotNull(fromToken(it)) }
        fun settingsOrder(tokens: List<String>) = Tokens.normalizeOrder(tokens, supported)
    }
}

internal enum class WearNotificationAction {
    Reply,
    MarkAsRead,
    Delete,
    Archive,
    Spam,
}

internal enum class SummaryNotificationAction {
    MarkAsRead,
    Delete,
}

internal enum class SummaryWearNotificationAction {
    MarkAsRead,
    Delete,
    Archive,
}
