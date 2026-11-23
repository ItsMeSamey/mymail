package app.smallthings.email.feature.notification.testing.fake

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import app.smallthings.email.feature.notification.api.NotificationId
import app.smallthings.email.feature.notification.api.NotificationManager
import app.smallthings.email.feature.notification.api.command.outcome.NotificationCommandOutcome
import app.smallthings.email.feature.notification.api.content.Notification

open class FakeNotificationManager(
    private val emitOnSend: (notification: Notification) -> NotificationCommandOutcome<Notification>,
    private val emitOnDismissNotification: (notification: Notification) -> NotificationCommandOutcome<Notification>,
    private val emitOnDismissId: (id: NotificationId) -> NotificationCommandOutcome<Notification>,
) : NotificationManager {
    override fun send(notification: Notification): Flow<NotificationCommandOutcome<Notification>> = flow {
        emit(emitOnSend(notification))
    }

    override fun dismiss(id: NotificationId): Flow<NotificationCommandOutcome<Notification>> = flow {
        emit(emitOnDismissId(id))
    }

    override fun dismiss(notification: Notification): Flow<NotificationCommandOutcome<Notification>> =
        flow {
            emit(emitOnDismissNotification(notification))
        }
}
