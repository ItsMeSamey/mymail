package app.smallthings.email.feature.notification.impl.command

import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.core.featureflag.FeatureFlagKey
import app.smallthings.email.core.featureflag.FeatureFlagProvider
import app.smallthings.email.core.featureflag.keys.GeneratedFeatureFlagKey
import app.smallthings.email.feature.notification.api.NotificationRegistry
import app.smallthings.email.feature.notification.api.content.SystemNotification
import app.smallthings.email.feature.notification.api.receiver.NotificationNotifier

private const val TAG = "DismissSystemNotificationCommand"

class DismissSystemNotificationCommand(
    logger: Logger,
    featureFlagProvider: FeatureFlagProvider,
    notificationRegistry: NotificationRegistry,
    notification: SystemNotification,
    notifier: NotificationNotifier<SystemNotification>,
) : DismissNotificationCommand<SystemNotification>(
    logTag = TAG,
    logger = logger,
    featureFlagProvider = featureFlagProvider,
    notificationRegistry = notificationRegistry,
    notification = notification,
    notifier = notifier,
) {
    override val featureFlagKey: FeatureFlagKey =
        GeneratedFeatureFlagKey.USE_NOTIFICATION_SENDER_FOR_SYSTEM_NOTIFICATIONS
}
