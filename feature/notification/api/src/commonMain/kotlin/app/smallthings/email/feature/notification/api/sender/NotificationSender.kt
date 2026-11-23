package app.smallthings.email.feature.notification.api.sender

import kotlinx.coroutines.flow.Flow
import app.smallthings.email.feature.notification.api.command.NotificationCommand
import app.smallthings.email.feature.notification.api.command.outcome.NotificationCommandOutcome
import app.smallthings.email.feature.notification.api.content.Notification

/**
 * Responsible for sending notifications by creating and executing the appropriate commands.
 */
fun interface NotificationSender {
    /**
     * Sends a notification by creating and executing the appropriate commands.
     *
     * @param notification The [Notification] to be sent.
     * @return A [Flow] that emits the [NotificationCommand] for each executed command.
     */
    fun send(notification: Notification): Flow<NotificationCommandOutcome<Notification>>
}
