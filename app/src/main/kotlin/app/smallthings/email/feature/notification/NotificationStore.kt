package app.smallthings.email.legacy.notification

import app.smallthings.email.compat.legacy.message.controller.MessageReference

typealias RemovalPlan = ((MessageReference, Long) -> Boolean) -> List<NotificationStoreOperation>

interface NotificationStore {
    fun persistRemoval(updateNewMessageState: Boolean, plan: RemovalPlan): Boolean
    fun persistNotificationChanges(
        operations: List<NotificationStoreOperation>,
        updateNewMessageState: Boolean = false,
    ): Boolean
    fun clearNotifications(clearNewMessageState: Boolean): Boolean
}
