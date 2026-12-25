package app.smallthings.email.feature.notification.api.ui.action.icon

import app.smallthings.email.android.R
import app.smallthings.email.feature.notification.api.ui.icon.NotificationIcon

internal val NotificationActionIcons.Reply: NotificationIcon
    get() = NotificationIcon(
        systemNotificationIcon = R.drawable.ic_reply,
    )

internal val NotificationActionIcons.MarkAsRead: NotificationIcon
    get() = NotificationIcon(
        systemNotificationIcon = R.drawable.ic_mark_email_read,
    )

internal val NotificationActionIcons.Delete: NotificationIcon
    get() = NotificationIcon(
        systemNotificationIcon = R.drawable.ic_delete,
    )

internal val NotificationActionIcons.MarkAsSpam: NotificationIcon
    get() = NotificationIcon(
        systemNotificationIcon = R.drawable.ic_report,
    )

internal val NotificationActionIcons.Archive: NotificationIcon
    get() = NotificationIcon(
        systemNotificationIcon = R.drawable.ic_archive,
    )

internal val NotificationActionIcons.UpdateServerSettings: NotificationIcon
    get() = NotificationIcon(
        systemNotificationIcon = R.drawable.ic_settings,
    )

internal val NotificationActionIcons.Retry: NotificationIcon
    get() = NotificationIcon(
        systemNotificationIcon = R.drawable.ic_refresh,
    )

internal val NotificationActionIcons.DisablePushAction: NotificationIcon
    get() = NotificationIcon(
        systemNotificationIcon = R.drawable.ic_settings,
    )

internal object NotificationActionIcons
