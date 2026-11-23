package app.smallthings.email.feature.notification.impl.command

import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.core.featureflag.FeatureFlagKey
import app.smallthings.email.core.featureflag.FeatureFlagProvider
import app.smallthings.email.core.featureflag.keys.GeneratedFeatureFlagKey
import app.smallthings.email.feature.notification.api.NotificationRegistry
import app.smallthings.email.feature.notification.api.content.InAppNotification
import app.smallthings.email.feature.notification.api.receiver.NotificationNotifier

private const val TAG = "DismissInAppNotificationCommand"

class DismissInAppNotificationCommand(
    logger: Logger,
    featureFlagProvider: FeatureFlagProvider,
    notificationRegistry: NotificationRegistry,
    notification: InAppNotification,
    notifier: NotificationNotifier<InAppNotification>,
) : DismissNotificationCommand<InAppNotification>(
    logTag = TAG,
    logger = logger,
    featureFlagProvider = featureFlagProvider,
    notificationRegistry = notificationRegistry,
    notification = notification,
    notifier = notifier,
) {
    override val featureFlagKey: FeatureFlagKey = GeneratedFeatureFlagKey.DISPLAY_IN_APP_NOTIFICATIONS
}
