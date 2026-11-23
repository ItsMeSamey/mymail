package app.smallthings.email.feature.notification.testing.fake

import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.notification.api.NotificationChannel
import app.smallthings.email.feature.notification.api.NotificationSeverity
import app.smallthings.email.feature.notification.api.content.AppNotification
import app.smallthings.email.feature.notification.api.content.InAppNotification
import app.smallthings.email.feature.notification.api.content.SystemNotification
import app.smallthings.email.feature.notification.api.ui.icon.NotificationIcon
import app.smallthings.email.feature.notification.testing.fake.icon.EMPTY_SYSTEM_NOTIFICATION_ICON

data class FakeNotification(
    override val accountId: AccountId? = null,
    override val title: String = "fake title",
    override val contentText: String? = "fake content",
    override val severity: NotificationSeverity = NotificationSeverity.Information,
    override val icon: NotificationIcon = NotificationIcon(
        systemNotificationIcon = EMPTY_SYSTEM_NOTIFICATION_ICON,
        inAppNotificationIcon = 1,
    ),
    override val channel: NotificationChannel = NotificationChannel.Messages(
        accountId = AccountIdFactory.create(),
        suffix = "",
    ),
) : AppNotification(), SystemNotification, InAppNotification
