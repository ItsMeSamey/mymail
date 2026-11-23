package app.smallthings.email.feature.debug.settings.notification

import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.notification.api.NotificationChannel
import app.smallthings.email.feature.notification.api.NotificationSeverity
import app.smallthings.email.feature.notification.api.content.AppNotification
import app.smallthings.email.feature.notification.api.content.SystemNotification
import app.smallthings.email.feature.notification.api.ui.icon.NotificationIcon

class PushIconTestNotification(
    pushIcon: Int,
    override val accountId: AccountId? = null,
) : AppNotification(), SystemNotification {
    override val title: String = "Push Icon Test"
    override val contentText: String = "Verifying NotificationIconResourceProvider"
    override val severity: NotificationSeverity = NotificationSeverity.Information
    override val channel: NotificationChannel = NotificationChannel.PushService
    override val icon: NotificationIcon = NotificationIcon(systemNotificationIcon = pushIcon)
}
