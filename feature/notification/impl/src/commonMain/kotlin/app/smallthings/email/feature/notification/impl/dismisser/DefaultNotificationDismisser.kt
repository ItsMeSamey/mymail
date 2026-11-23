package app.smallthings.email.feature.notification.impl.dismisser

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import net.thunderbird.components.core.logging.Logger
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.featureflag.FeatureFlagProvider
import app.smallthings.email.feature.notification.api.NotificationId
import app.smallthings.email.feature.notification.api.NotificationRegistry
import app.smallthings.email.feature.notification.api.command.NotificationCommand
import app.smallthings.email.feature.notification.api.command.outcome.CommandNotCreated
import app.smallthings.email.feature.notification.api.command.outcome.NotificationCommandOutcome
import app.smallthings.email.feature.notification.api.command.outcome.Success
import app.smallthings.email.feature.notification.api.content.InAppNotification
import app.smallthings.email.feature.notification.api.content.Notification
import app.smallthings.email.feature.notification.api.content.SystemNotification
import app.smallthings.email.feature.notification.api.dismisser.NotificationDismisser
import app.smallthings.email.feature.notification.api.receiver.NotificationNotifier
import app.smallthings.email.feature.notification.impl.command.DismissInAppNotificationCommand
import app.smallthings.email.feature.notification.impl.command.DismissSystemNotificationCommand

private const val TAG = "DefaultNotificationDismisser"

/**
 * Responsible for dismissing notifications by creating and executing the appropriate commands.
 *
 * This class determines the type of the incoming [Notification] and constructs
 * the relevant [NotificationCommand]s (e.g., [DismissSystemNotificationCommand] for [SystemNotification],
 * [DismissInAppNotificationCommand] for [InAppNotification]). It then executes each command
 * and emits the result of the execution as a [Flow].
 *
 * @param logger The logger instance for logging events.
 * @param featureFlagProvider Provider for accessing feature flag states.
 * @param notificationRegistry Registry for managing notifications.
 * @param systemNotificationNotifier Notifier specifically for system notifications.
 * @param inAppNotificationNotifier Notifier specifically for in-app notifications.
 */
class DefaultNotificationDismisser internal constructor(
    private val logger: Logger,
    private val featureFlagProvider: FeatureFlagProvider,
    private val notificationRegistry: NotificationRegistry,
    private val systemNotificationNotifier: NotificationNotifier<SystemNotification>,
    private val inAppNotificationNotifier: NotificationNotifier<InAppNotification>,
) : NotificationDismisser {
    override fun dismiss(id: NotificationId): Flow<NotificationCommandOutcome<Notification>> = flow {
        logger.verbose(TAG) { "dismiss() called with: id = $id" }
        val notification = notificationRegistry[id]
        if (notification == null) {
            emit(Outcome.success(Success.NoOperation()))
        } else {
            emitAll(dismiss(notification))
        }
    }

    override fun dismiss(notification: Notification): Flow<NotificationCommandOutcome<Notification>> = flow {
        logger.verbose(TAG) { "dismiss() called with: notification = $notification" }

        if (notification in notificationRegistry) {
            val commands = buildCommands(notification)
            commands
                .ifEmpty {
                    val message = "The notification is present in the registrar; " +
                        "however no commands where found to execute for notification $notification"
                    logger.warn(TAG) { message }
                    emit(Outcome.failure(CommandNotCreated(message)))
                    emptyList()
                }
                .forEach { command -> emit(command.execute()) }
        } else {
            emit(Outcome.success(Success.NoOperation()))
        }
    }

    private fun buildCommands(notification: Notification): List<NotificationCommand<out Notification>> = buildList {
        if (notification is SystemNotification) {
            add(
                DismissSystemNotificationCommand(
                    logger = logger,
                    featureFlagProvider = featureFlagProvider,
                    notificationRegistry = notificationRegistry,
                    notification = notification,
                    notifier = systemNotificationNotifier,
                ),
            )
        }

        if (notification is InAppNotification) {
            add(
                DismissInAppNotificationCommand(
                    logger = logger,
                    featureFlagProvider = featureFlagProvider,
                    notificationRegistry = notificationRegistry,
                    notification = notification,
                    notifier = inAppNotificationNotifier,
                ),
            )
        }
    }
}
