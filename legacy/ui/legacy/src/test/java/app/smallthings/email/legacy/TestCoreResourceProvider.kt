package app.smallthings.email.legacy

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.legacy.notification.PushNotificationState
import app.smallthings.email.legacy.ui.R

class TestCoreResourceProvider : CoreResourceProvider {
    override fun defaultIdentityDescription() = throw UnsupportedOperationException("not implemented")

    override fun contactDisplayNamePrefix() = throw UnsupportedOperationException("not implemented")
    override fun contactUnknownSender() = throw UnsupportedOperationException("not implemented")
    override fun contactUnknownRecipient() = throw UnsupportedOperationException("not implemented")

    override fun messageHeaderFrom() = throw UnsupportedOperationException("not implemented")
    override fun messageHeaderTo() = throw UnsupportedOperationException("not implemented")
    override fun messageHeaderCc() = throw UnsupportedOperationException("not implemented")
    override fun messageHeaderDate() = throw UnsupportedOperationException("not implemented")
    override fun messageHeaderSubject() = throw UnsupportedOperationException("not implemented")
    override fun messageHeaderSeparator() = throw UnsupportedOperationException("not implemented")

    override fun noSubject() = throw UnsupportedOperationException("not implemented")

    override fun userAgent(): String = "Email for Android"

    override fun replyHeader(sender: String): String =
        ApplicationProvider.getApplicationContext<Context>().getString(R.string.message_compose_reply_header_fmt, sender)
    override fun replyHeader(sender: String, sentDate: String): String =
        ApplicationProvider.getApplicationContext<Context>().getString(R.string.message_compose_reply_header_fmt_with_date, sentDate, sender)

    override fun unifiedInboxTitle() = throw UnsupportedOperationException("not implemented")
    override fun unifiedInboxDetail() = throw UnsupportedOperationException("not implemented")

    override fun pushNotificationText(notificationState: PushNotificationState): String {
        throw UnsupportedOperationException("not implemented")
    }

    override fun pushNotificationInfoText(): String = throw UnsupportedOperationException("not implemented")
    override fun pushNotificationGrantAlarmPermissionText() = throw UnsupportedOperationException("not implemented")
}
