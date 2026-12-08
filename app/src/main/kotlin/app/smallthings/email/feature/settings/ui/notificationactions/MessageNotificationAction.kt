package app.smallthings.email.legacy.ui.settings.notificationactions

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import app.smallthings.email.android.R
import app.smallthings.email.core.common.notification.NotificationActionTokens

/**
 * Actions available for message notifications in the settings UI.
 * Tokens map to persisted preference strings.
 */
internal enum class MessageNotificationAction(
    val token: String,
    @StringRes val labelRes: Int,
    @DrawableRes val iconRes: Int,
) {
    Reply(
        token = NotificationActionTokens.REPLY,
        labelRes = R.string.notification_action_reply,
        iconRes = R.drawable.ic_reply,
    ),
    MarkAsRead(
        token = NotificationActionTokens.MARK_AS_READ,
        labelRes = R.string.notification_action_mark_as_read,
        iconRes = R.drawable.ic_mark_email_read,
    ),
    Delete(
        token = NotificationActionTokens.DELETE,
        labelRes = R.string.notification_action_delete,
        iconRes = R.drawable.ic_delete,
    ),
    Star(
        token = NotificationActionTokens.STAR,
        labelRes = R.string.notification_action_star,
        iconRes = R.drawable.ic_star,
    ),
    Archive(
        token = NotificationActionTokens.ARCHIVE,
        labelRes = R.string.notification_action_archive,
        iconRes = R.drawable.ic_archive,
    ),
    Spam(
        token = NotificationActionTokens.SPAM,
        labelRes = R.string.notification_action_spam,
        iconRes = R.drawable.ic_report,
    ),
    ;

    companion object {
        fun defaultOrder(): List<MessageNotificationAction> {
            return NotificationActionTokens.normalizeOrder(
                persistedTokens = NotificationActionTokens.DEFAULT_ORDER,
                supportedActions = entries.map { it.token to it },
            )
        }
    }
}
