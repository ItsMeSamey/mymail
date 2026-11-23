package app.smallthings.email.legacy

import app.smallthings.email.legacy.notification.PushNotificationState

interface CoreResourceProvider {
    fun defaultIdentityDescription(): String

    fun contactDisplayNamePrefix(): String
    fun contactUnknownSender(): String
    fun contactUnknownRecipient(): String

    fun messageHeaderFrom(): String
    fun messageHeaderTo(): String
    fun messageHeaderCc(): String
    fun messageHeaderDate(): String
    fun messageHeaderSubject(): String
    fun messageHeaderSeparator(): String

    fun noSubject(): String
    fun userAgent(): String

    fun replyHeader(sender: String): String
    fun replyHeader(sender: String, sentDate: String): String

    fun unifiedInboxTitle(): String
    fun unifiedInboxDetail(): String
    fun pushNotificationText(notificationState: PushNotificationState): String
    fun pushNotificationInfoText(): String
    fun pushNotificationGrantAlarmPermissionText(): String
}
