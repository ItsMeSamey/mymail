package app.smallthings.email.feature.notification.testing.fake.ui.action

import app.smallthings.email.feature.notification.api.ui.action.NotificationAction
import app.smallthings.email.feature.notification.api.ui.icon.NotificationIcon
import app.smallthings.email.feature.notification.testing.fake.icon.EMPTY_SYSTEM_NOTIFICATION_ICON

fun createFakeNotificationAction(label: String = "fake action"): NotificationAction.CustomAction =
    NotificationAction.CustomAction(
        label = label,
        icon = NotificationIcon(
            systemNotificationIcon = EMPTY_SYSTEM_NOTIFICATION_ICON,
        ),
    )
