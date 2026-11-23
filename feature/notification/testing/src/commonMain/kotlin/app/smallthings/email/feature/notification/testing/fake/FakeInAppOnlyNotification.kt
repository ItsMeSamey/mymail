package app.smallthings.email.feature.notification.testing.fake

import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.notification.api.NotificationSeverity
import app.smallthings.email.feature.notification.api.content.AppNotification
import app.smallthings.email.feature.notification.api.content.InAppNotification
import app.smallthings.email.feature.notification.api.ui.action.NotificationAction
import app.smallthings.email.feature.notification.api.ui.icon.NotificationIcon
import app.smallthings.email.feature.notification.api.ui.style.InAppNotificationStyle

data class FakeInAppOnlyNotification(
    override val accountId: AccountId? = null,
    override val title: String = "fake title",
    override val contentText: String? = "fake content",
    override val severity: NotificationSeverity = NotificationSeverity.Information,
    override val icon: NotificationIcon = NotificationIcon(
        inAppNotificationIcon = 1,
    ),
    override val inAppNotificationStyle: InAppNotificationStyle = InAppNotificationStyle.Undefined,
    override val actions: Set<NotificationAction> = setOf(),
) : AppNotification(), InAppNotification
