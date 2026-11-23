package app.smallthings.email.feature.notification.impl.command

import net.thunderbird.components.core.logging.Logger
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.featureflag.FeatureFlagProvider
import app.smallthings.email.core.featureflag.keys.GeneratedFeatureFlagKey
import app.smallthings.email.feature.notification.api.command.NotificationCommand
import app.smallthings.email.feature.notification.api.command.outcome.CommandExecutionFailed
import app.smallthings.email.feature.notification.api.command.outcome.NotificationCommandOutcome
import app.smallthings.email.feature.notification.api.command.outcome.Success
import app.smallthings.email.feature.notification.api.command.outcome.UnsupportedCommand
import app.smallthings.email.feature.notification.api.content.InAppNotification
import app.smallthings.email.feature.notification.api.receiver.NotificationNotifier

private const val TAG = "DisplayInAppNotificationCommand"

/**
 * A command that handles in-app notifications.
 *
 * This class is responsible for executing the logic associated with displaying an in-app notification.
 *
 * @param notification The [InAppNotification] to be handled.
 * @param notifier The [NotificationNotifier] responsible for actually displaying the notification.
 */
internal class DisplayInAppNotificationCommand(
    private val logger: Logger,
    private val featureFlagProvider: FeatureFlagProvider,
    notification: InAppNotification,
    notifier: NotificationNotifier<InAppNotification>,
) : NotificationCommand<InAppNotification>(notification, notifier) {
    override suspend fun execute(): NotificationCommandOutcome<InAppNotification> {
        logger.debug(TAG) { "execute() called with: notification = $notification" }
        return when {
            featureFlagProvider
                .provide(GeneratedFeatureFlagKey.DISPLAY_IN_APP_NOTIFICATIONS)
                .isDisabledOrUnavailable() ->
                Outcome.failure(
                    error = UnsupportedCommand(
                        command = this,
                        reason = UnsupportedCommand.Reason.FeatureFlagDisabled(
                            key = GeneratedFeatureFlagKey.DISPLAY_IN_APP_NOTIFICATIONS,
                        ),
                    ),
                )

            canExecuteCommand() -> {
                val id = notifier.show(notification = notification)
                Outcome.success(Success(notificationId = id, command = this))
            }

            else -> Outcome.failure(CommandExecutionFailed(command = this))
        }
    }

    // TODO(#9392): Verify if the app is on foreground. IF it isn't, then should fail
    //  executing the command
    // TODO(#9420): If the app is on background and the severity is Fatal or Critical, we should
    //  let the command execute, but store it in a database instead of triggering the show notification logic.
    private fun canExecuteCommand(): Boolean = true
}
