package app.smallthings.email.legacy.notification

import android.app.Notification

interface BackgroundWorkNotificationController {
    val notificationId: Int

    fun createNotification(text: String): Notification
}
