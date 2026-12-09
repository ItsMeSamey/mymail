package app.smallthings.email.legacy.notification

import android.content.Context
import android.graphics.Bitmap
import app.smallthings.email.compat.legacy.di.DI
import app.smallthings.email.legacy.contacts.ContactPictureLoader
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.mailstore.OutboxDeliveryStatus
import app.smallthings.email.android.R
import app.smallthings.email.legacy.view.RecipientSelectView

class LegacyMailNotificationResourceProvider(private val context: Context) : NotificationResourceProvider {
    override val iconWarning: Int = R.drawable.ic_warning
    override val iconMarkAsRead: Int get() = NotificationAction.MarkAsRead.iconRes
    override val iconDelete: Int get() = NotificationAction.Delete.iconRes
    override val iconReply: Int get() = NotificationAction.Reply.iconRes
    override val iconArchive: Int get() = NotificationAction.Archive.iconRes
    override val iconMarkAsSpam: Int get() = NotificationAction.Spam.iconRes
    override val iconStar: Int get() = NotificationAction.Star.iconRes
    override val iconNewMail: Int = R.drawable.ic_mark_email_unread
    override val iconSendingMail: Int = R.drawable.ic_sync
    override val iconCheckingMail: Int = R.drawable.ic_sync
    override val iconBackgroundWorkNotification: Int = R.drawable.ic_bolt
    override val wearIconMarkAsRead: Int = R.drawable.ic_mark_email_read
    override val wearIconDelete: Int = R.drawable.ic_delete
    override val wearIconArchive: Int = R.drawable.ic_archive
    override val wearIconReplyAll: Int = R.drawable.ic_reply
    override val wearIconMarkAsSpam: Int = R.drawable.ic_report

    override val pushChannelName: String
        get() = context.getString(R.string.notification_channel_push_title)
    override val pushChannelDescription: String
        get() = context.getString(R.string.notification_channel_push_description)
    override val messagesChannelName: String
        get() = context.getString(R.string.notification_channel_messages_title)
    override val messagesChannelDescription: String
        get() = context.getString(R.string.notification_channel_messages_description)
    override val miscellaneousChannelName: String
        get() = context.getString(R.string.notification_channel_miscellaneous_title)
    override val miscellaneousChannelDescription: String
        get() = context.getString(R.string.notification_channel_miscellaneous_description)

    override fun authenticationErrorTitle(): String =
        context.getString(R.string.notification_authentication_error_title)

    override fun authenticationErrorBody(accountName: String): String =
        context.getString(R.string.notification_authentication_error_text, accountName)

    override fun avatar(address: Address): Bitmap? =
        DI.get<ContactPictureLoader>().getContactPicture(RecipientSelectView.Recipient(address))

    override fun notifyErrorTitle(): String = context.getString(R.string.notification_notify_error_title)

    override fun notifyErrorText(): String = context.getString(R.string.notification_notify_error_text)

    override fun certificateErrorTitle(): String = context.getString(R.string.notification_certificate_error_public)

    override fun certificateErrorTitle(accountName: String): String =
        context.getString(R.string.notification_certificate_error_title, accountName)

    override fun certificateErrorBody(): String = context.getString(R.string.notification_certificate_error_text)

    override fun newMessagesTitle(newMessagesCount: Int): String {
        return context.resources.getQuantityString(
            R.plurals.notification_new_messages_title,
            newMessagesCount,
            newMessagesCount,
        )
    }

    override fun additionalMessages(overflowMessagesCount: Int, accountName: String): String =
        context.getString(R.string.notification_additional_messages, overflowMessagesCount, accountName)

    override fun previewEncrypted(): String = context.getString(R.string.preview_encrypted)

    override fun noSubject(): String = context.getString(R.string.general_no_subject)

    override fun recipientDisplayName(recipientDisplayName: String): String =
        context.getString(R.string.message_to_fmt, recipientDisplayName)

    override fun noSender(): String = context.getString(R.string.general_no_sender)

    override fun sendFailedTitle(): String = context.getString(R.string.send_failure_subject)

    override fun outboxDeliveryTitle(): String = context.getString(R.string.outbox_delivery_title)

    override fun outboxDeliveryMessage(status: OutboxDeliveryStatus): String = context.getString(
        when (status) {
            OutboxDeliveryStatus.PAUSED_FOR_DELETE -> R.string.outbox_delivery_paused
            OutboxDeliveryStatus.SENDING -> R.string.outbox_delivery_busy
            OutboxDeliveryStatus.UNCONFIRMED -> R.string.outbox_delivery_unconfirmed
            OutboxDeliveryStatus.ACCEPTED -> R.string.outbox_delivery_accepted
            OutboxDeliveryStatus.ACCEPTED_DISCARD_PENDING -> R.string.outbox_delivery_cleanup
        },
    )

    override fun sendingMailTitle(): String = context.getString(R.string.notification_bg_send_title)

    override fun sendingMailBody(accountName: String): String =
        context.getString(R.string.notification_bg_send_ticker, accountName)

    override fun checkingMailTicker(accountName: String, folderName: String): String =
        context.getString(R.string.notification_bg_sync_ticker, accountName, folderName)

    override fun checkingMailTitle(): String = context.getString(R.string.notification_bg_sync_title)

    override fun checkingMailSeparator(): String = context.getString(R.string.notification_bg_title_separator)

    override fun actionMarkAsRead(): String = context.getString(NotificationAction.MarkAsRead.labelRes)

    override fun actionMarkAllAsRead(): String = context.getString(R.string.notification_action_mark_all_as_read)

    override fun actionDelete(): String = context.getString(NotificationAction.Delete.labelRes)

    override fun actionDeleteAll(): String = context.getString(R.string.notification_action_delete_all)

    override fun actionReply(): String = context.getString(NotificationAction.Reply.labelRes)

    override fun actionStar(): String = context.getString(NotificationAction.Star.labelRes)

    override fun actionArchive(): String = context.getString(NotificationAction.Archive.labelRes)

    override fun actionArchiveAll(): String = context.getString(R.string.notification_action_archive_all)

    override fun actionMarkAsSpam(): String = context.getString(NotificationAction.Spam.labelRes)
}
