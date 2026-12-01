package app.smallthings.email.legacy.notification

interface NotificationStore {
    fun persistNotificationChanges(operations: List<NotificationStoreOperation>)
    fun clearNotifications()
}
