package app.smallthings.email.feature.notification.impl.command

import net.thunderbird.components.core.logging.Logger
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.featureflag.FeatureFlagProvider
import app.smallthings.email.core.featureflag.keys.GeneratedFeatureFlagKey
import app.smallthings.email.feature.notification.api.NotificationSeverity
import app.smallthings.email.feature.notification.api.command.NotificationCommand
import app.smallthings.email.feature.notification.api.command.outcome.CommandExecutionFailed
import app.smallthings.email.feature.notification.api.command.outcome.NotificationCommandOutcome
import app.smallthings.email.feature.notification.api.command.outcome.Success
import app.smallthings.email.feature.notification.api.command.outcome.UnsupportedCommand
import app.smallthings.email.feature.notification.api.content.InAppNotification
import app.smallthings.email.feature.notification.api.content.SystemNotification
import app.smallthings.email.feature.notification.api.receiver.NotificationNotifier

private const val TAG = "DisplaySystemNotificationCommand"

/**
 * Command for displaying system notifications.
 *
 * @param notification The system notification to display.
 * @param notifier The notifier responsible for displaying the notification.
 */
internal class DisplaySystemNotificationCommand(
    private val logger: Logger,
    private val featureFlagProvider: FeatureFlagProvider,
    notification: SystemNotification,
    notifier: NotificationNotifier<SystemNotification>,
    private val isAppInBackground: () -> Boolean = {
        // TODO(#9391): Verify if the app is backgrounded.
        false
    },
) : NotificationCommand<SystemNotification>(notification, notifier) {
    override suspend fun execute(): NotificationCommandOutcome<SystemNotification> {
        logger.debug(TAG) { "execute() called with notification = $notification" }
        return when {
            featureFlagProvider
                .provide(GeneratedFeatureFlagKey.USE_NOTIFICATION_SENDER_FOR_SYSTEM_NOTIFICATIONS)
                .isDisabledOrUnavailable() -> Outcome.failure(
                error = UnsupportedCommand(
                    command = this,
                    reason = UnsupportedCommand.Reason.FeatureFlagDisabled(
                        key = GeneratedFeatureFlagKey.USE_NOTIFICATION_SENDER_FOR_SYSTEM_NOTIFICATIONS,
                    ),
                ),
            )

            canExecuteCommand() -> {
                val id = notifier.show(notification = notification)
                Outcome.success(Success(notificationId = id, command = this))
            }

            else -> Outcome.failure(error = CommandExecutionFailed(command = this))
        }
    }

    private fun canExecuteCommand(): Boolean {
        val shouldAlwaysShow = when (notification.severity) {
            NotificationSeverity.Fatal, NotificationSeverity.Critical -> true
            else -> false
        }

        return when {
            shouldAlwaysShow -> true
            isAppInBackground() -> true
            notification !is InAppNotification -> true
            else -> false
        }
    }
}
