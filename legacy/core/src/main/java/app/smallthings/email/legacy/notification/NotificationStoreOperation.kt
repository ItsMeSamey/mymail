package app.smallthings.email.legacy.notification

import app.smallthings.email.compat.legacy.message.controller.MessageReference

sealed interface NotificationStoreOperation {
    data class Add(
        val messageReference: MessageReference,
        val notificationId: Int,
        val timestamp: Long,
    ) : NotificationStoreOperation

    data class Remove(val messageReference: MessageReference) : NotificationStoreOperation

    data class ChangeToInactive(val messageReference: MessageReference) : NotificationStoreOperation

    data class ChangeToActive(
        val messageReference: MessageReference,
        val notificationId: Int,
    ) : NotificationStoreOperation
}
