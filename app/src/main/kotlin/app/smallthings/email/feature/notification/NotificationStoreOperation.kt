package app.smallthings.email.legacy.notification

import app.smallthings.email.compat.legacy.message.controller.MessageReference

sealed interface NotificationStoreOperation {
    val messageReference: MessageReference
    val notificationId: Int?
    val timestamp: Long

    data class Add(
        override val messageReference: MessageReference,
        override val notificationId: Int,
        override val timestamp: Long,
    ) : NotificationStoreOperation

    data class Remove(
        override val messageReference: MessageReference,
        override val notificationId: Int?,
        override val timestamp: Long,
        val stale: Boolean = false,
    ) : NotificationStoreOperation

    data class ChangeToInactive(
        override val messageReference: MessageReference,
        override val notificationId: Int,
        override val timestamp: Long,
    ) : NotificationStoreOperation

    data class ChangeToActive(
        override val messageReference: MessageReference,
        override val notificationId: Int,
        override val timestamp: Long,
    ) : NotificationStoreOperation
}
