package app.smallthings.email.feature.notification.testing.fake.receiver

import app.smallthings.email.feature.notification.api.NotificationId
import app.smallthings.email.feature.notification.api.NotificationRegistry
import app.smallthings.email.feature.notification.api.content.InAppNotification
import app.smallthings.email.feature.notification.api.content.Notification
import app.smallthings.email.feature.notification.api.content.SystemNotification
import app.smallthings.email.feature.notification.api.receiver.InAppNotificationStream
import app.smallthings.email.feature.notification.api.receiver.NotificationNotifier
import app.smallthings.email.feature.notification.api.receiver.NotificationStream
import app.smallthings.email.feature.notification.testing.fake.FakeNotificationRegistry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

abstract class BaseFakeNotificationNotifier<T : Notification> internal constructor(
    private val registry: NotificationRegistry = FakeNotificationRegistry(),
) : NotificationNotifier<T> {
    val shownNotifications = mutableListOf<T>()
    val dismissedNotificationIds = mutableListOf<NotificationId>()

    override suspend fun show(
        notification: T,
    ): NotificationId {
        shownNotifications += notification
        return registry.register(notification)
    }

    override suspend fun dismiss(id: NotificationId) {
        dismissedNotificationIds += id
        registry.unregister(id)
    }

    override fun dispose() = Unit
}

abstract class BaseFakeNotificationStream<TNotification : Notification>(
    initialNotifications: Set<TNotification>,
) : NotificationStream<TNotification> {
    private val _notifications = MutableStateFlow(initialNotifications)

    override val notifications: StateFlow<Set<TNotification>> = _notifications.asStateFlow()

    fun addNotification(notification: TNotification) {
        _notifications.update { it + notification }
    }

    fun removeNotification(notification: TNotification) {
        _notifications.update { it - notification }
    }
}

class FakeInAppNotificationStream(
    initialNotifications: Set<InAppNotification> = emptySet(),
) : BaseFakeNotificationStream<InAppNotification>(initialNotifications), InAppNotificationStream

open class FakeInAppNotificationNotifier(
    registry: NotificationRegistry = FakeNotificationRegistry(),
) : BaseFakeNotificationNotifier<InAppNotification>(registry)

open class FakeSystemNotificationNotifier(
    registry: NotificationRegistry = FakeNotificationRegistry(),
) : BaseFakeNotificationNotifier<SystemNotification>(registry)
