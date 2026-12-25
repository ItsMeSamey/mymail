package app.smallthings.email.feature.notification.api.receiver

import app.smallthings.email.feature.notification.api.NotificationId
import app.smallthings.email.feature.notification.api.content.InAppNotification
import app.smallthings.email.feature.notification.api.content.Notification
import app.smallthings.email.feature.notification.api.content.SystemNotification
import kotlinx.coroutines.flow.StateFlow

/**
 * Abstraction for components that present and manage a specific kind of notification.
 *
 * Implementations are responsible for rendering notifications (e.g., system tray notifications,
 * in-app notifications) and for dismissing them when requested. The generic type parameter
 * allows an implementation to declare which [Notification] sub-type it can handle.
 *
 * Type parameters:
 * @param TNotification The specific subtype of [Notification] this notifier can display. The
 * contravariant `in` variance allows a notifier for a base type to also accept its subtypes.
 */
interface NotificationNotifier<in TNotification : Notification> {
    /**
     * Displays a notification and associates with an [id][NotificationId].
     *
     * @param notification The domain model describing what to present to the user.
     * @return A stable identifier that correlates to this notification instance across updates
     * and dismissal. Often maps to a system notification ID when using platform notifications.
     */
    suspend fun show(notification: TNotification): NotificationId

    /**
     * Dismisses the notification previously shown with [id].
     *
     * If no notification is currently displayed for [id], implementations should treat this as a
     * no-op.
     *
     * @param id The identifier of the notification to dismiss.
     */
    suspend fun dismiss(id: NotificationId)

    /**
     * Disposes of any resources used by the notifier.
     *
     * This should be called when the notifier is no longer needed to prevent memory leaks.
     */
    fun dispose()
}

/**
 * A stream of notifications of a specific type.
 *
 * @param TNotification The specific type of [Notification] this stream handles.
 */
interface NotificationStream<TNotification : Notification> {
    val notifications: StateFlow<Set<TNotification>>
}

/**
 * A [NotificationStream] for system notifications.
 *
 * This stream provides a [StateFlow] of the current set of [SystemNotification]s that should be displayed
 * by the operating system's notification service.
 */
interface SystemNotificationStream : NotificationStream<SystemNotification>

/**
 * A specialized [NotificationStream] for handling in-app notifications.
 *
 * This stream provides a [StateFlow] of [InAppNotification]s, which are meant to be
 * displayed within the application's UI, such as in a banner or a snackbar.
 */
interface InAppNotificationStream : NotificationStream<InAppNotification>
