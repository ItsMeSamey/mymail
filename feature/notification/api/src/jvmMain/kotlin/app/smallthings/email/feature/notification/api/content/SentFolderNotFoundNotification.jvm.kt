package app.smallthings.email.feature.notification.api.content

import app.smallthings.email.feature.notification.api.ui.icon.ERROR_MESSAGE
import app.smallthings.email.feature.notification.api.ui.icon.NotificationIcon
import app.smallthings.email.feature.notification.api.ui.icon.NotificationIcons

internal actual val NotificationIcons.SentFolderNotFound: NotificationIcon get() = error(ERROR_MESSAGE)
