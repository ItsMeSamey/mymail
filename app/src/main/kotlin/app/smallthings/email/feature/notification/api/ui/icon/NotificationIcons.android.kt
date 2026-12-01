package app.smallthings.email.feature.notification.api.ui.icon

import app.smallthings.email.android.R

private val Warning = R.drawable.ic_warning
internal val NotificationIcons.AuthenticationError: NotificationIcon
    get() = NotificationIcon(
        systemNotificationIcon = R.drawable.ic_warning,
        inAppNotificationIcon = Warning,
    )

internal val NotificationIcons.CertificateError: NotificationIcon
    get() = NotificationIcon(
        systemNotificationIcon = R.drawable.ic_warning,
        inAppNotificationIcon = Warning,
    )

internal val NotificationIcons.FailedToCreate: NotificationIcon
    get() = NotificationIcon(
        systemNotificationIcon = R.drawable.ic_warning,
        inAppNotificationIcon = Warning,
    )

internal val NotificationIcons.MailFetching: NotificationIcon
    get() = NotificationIcon(
        systemNotificationIcon = R.drawable.ic_sync_animated,
    )

internal val NotificationIcons.MailSending: NotificationIcon
    get() = NotificationIcon(
        systemNotificationIcon = R.drawable.ic_sync_animated,
    )

internal val NotificationIcons.MailSendFailed: NotificationIcon
    get() = NotificationIcon(
        systemNotificationIcon = R.drawable.ic_warning,
        inAppNotificationIcon = Warning,
    )

internal val NotificationIcons.NewMailSingleMail: NotificationIcon
    get() = NotificationIcon(
        systemNotificationIcon = R.drawable.ic_new_email,
    )

internal val NotificationIcons.NewMailSummaryMail: NotificationIcon
    get() = NotificationIcon(
        systemNotificationIcon = R.drawable.ic_new_email,
    )

internal val NotificationIcons.PushServiceInitializing: NotificationIcon
    get() = NotificationIcon(
        systemNotificationIcon = R.drawable.ic_notification,
    )

internal val NotificationIcons.PushServiceListening: NotificationIcon
    get() = NotificationIcon(
        systemNotificationIcon = R.drawable.ic_notification,
    )

internal val NotificationIcons.PushServiceWaitBackgroundSync: NotificationIcon
    get() = NotificationIcon(
        systemNotificationIcon = R.drawable.ic_notification,
    )

internal val NotificationIcons.PushServiceWaitNetwork: NotificationIcon
    get() = NotificationIcon(
        systemNotificationIcon = R.drawable.ic_notification,
    )

internal val NotificationIcons.AlarmPermissionMissing: NotificationIcon
    get() = NotificationIcon(
        systemNotificationIcon = R.drawable.ic_notification,
        inAppNotificationIcon = R.drawable.ic_notification,
    )
