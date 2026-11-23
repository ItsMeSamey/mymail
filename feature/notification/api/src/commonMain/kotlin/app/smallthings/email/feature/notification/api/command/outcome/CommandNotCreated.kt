package app.smallthings.email.feature.notification.api.command.outcome

import app.smallthings.email.feature.notification.api.command.NotificationCommand
import app.smallthings.email.feature.notification.api.content.Notification

data class CommandNotCreated<out TNotification : Notification>(
    val message: String,
) : Failure<TNotification> {
    override val command: NotificationCommand<out TNotification>? = null
}
