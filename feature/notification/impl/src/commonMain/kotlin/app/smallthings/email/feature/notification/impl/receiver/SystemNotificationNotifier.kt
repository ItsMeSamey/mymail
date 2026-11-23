package app.smallthings.email.feature.notification.impl.receiver

import app.smallthings.email.feature.notification.api.content.SystemNotification
import app.smallthings.email.feature.notification.api.receiver.NotificationNotifier

/**
 * This notifier is responsible for taking a [SystemNotification] data object and
 * presenting it to the user in a suitable way.
 *
 * **Note:** The current implementation is a placeholder and needs to be completed
 * as part of GitHub Issue #9245.
 */
internal interface SystemNotificationNotifier : NotificationNotifier<SystemNotification>
