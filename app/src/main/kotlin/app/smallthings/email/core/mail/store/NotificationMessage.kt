package app.smallthings.email.legacy.mailstore

data class NotificationMessage(
    val message: LocalMessage,
    val notificationId: Int?,
    val timestamp: Long,
)
