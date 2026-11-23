package app.smallthings.email.feature.notification.impl.sender

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import net.thunderbird.components.core.logging.Logger
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.featureflag.FeatureFlagProvider
import app.smallthings.email.feature.notification.api.command.NotificationCommand
import app.smallthings.email.feature.notification.api.command.outcome.CommandNotCreated
import app.smallthings.email.feature.notification.api.command.outcome.NotificationCommandOutcome
import app.smallthings.email.feature.notification.api.content.InAppNotification
import app.smallthings.email.feature.notification.api.content.Notification
import app.smallthings.email.feature.notification.api.content.SystemNotification
import app.smallthings.email.feature.notification.api.receiver.NotificationNotifier
import app.smallthings.email.feature.notification.api.sender.NotificationSender
import app.smallthings.email.feature.notification.impl.command.DisplayInAppNotificationCommand
import app.smallthings.email.feature.notification.impl.command.DisplaySystemNotificationCommand

private const val TAG = "DefaultNotificationSender"

/**
 * Responsible for sending notifications by creating and executing the appropriate commands.
 *
 * This class determines the type of the incoming [Notification] and constructs
 * the relevant [NotificationCommand]s (e.g., [DisplaySystemNotificationCommand] for [SystemNotification],
 * [DisplayInAppNotificationCommand] for [InAppNotification]). It then executes each command
 * and emits the result of the execution as a [Flow].
 *
 * @param logger The logger instance for logging events.
 * @param featureFlagProvider Provider for accessing feature flag states.
 * @param systemNotificationNotifier Notifier specifically for system notifications.
 * @param inAppNotificationNotifier Notifier specifically for in-app notifications.
 */
class DefaultNotificationSender internal constructor(
    private val logger: Logger,
    private val featureFlagProvider: FeatureFlagProvider,
    private val systemNotificationNotifier: NotificationNotifier<SystemNotification>,
    private val inAppNotificationNotifier: NotificationNotifier<InAppNotification>,
) : NotificationSender {
    override fun send(notification: Notification): Flow<NotificationCommandOutcome<Notification>> = flow {
        val commands = buildCommands(notification)
        commands
            .ifEmpty {
                val message = "No commands to execute for notification $notification"
                logger.warn(TAG) { message }
                emit(Outcome.failure(CommandNotCreated(message)))
                emptyList()
            }
            .forEach { command -> emit(command.execute()) }
    }

    private fun buildCommands(notification: Notification): List<NotificationCommand<out Notification>> = buildList {
        if (notification is SystemNotification) {
            add(
                DisplaySystemNotificationCommand(
                    logger = logger,
                    featureFlagProvider = featureFlagProvider,
                    notification = notification,
                    notifier = systemNotificationNotifier,
                ),
            )
        }

        if (notification is InAppNotification) {
            add(
                DisplayInAppNotificationCommand(
                    logger = logger,
                    featureFlagProvider = featureFlagProvider,
                    notification = notification,
                    notifier = inAppNotificationNotifier,
                ),
            )
        }
    }
}
