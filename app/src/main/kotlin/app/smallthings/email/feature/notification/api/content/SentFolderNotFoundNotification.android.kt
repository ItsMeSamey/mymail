package app.smallthings.email.feature.notification.api.content

import app.smallthings.email.android.R
import app.smallthings.email.feature.notification.api.ui.icon.NotificationIcon
import app.smallthings.email.feature.notification.api.ui.icon.NotificationIcons

internal val NotificationIcons.SentFolderNotFound: NotificationIcon
    get() = NotificationIcon(inAppNotificationIcon = R.drawable.ic_warning)
