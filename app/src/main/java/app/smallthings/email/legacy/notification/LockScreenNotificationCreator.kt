package app.smallthings.email.legacy.notification

import androidx.core.app.NotificationCompat

internal class LockScreenNotificationCreator(
    private val notificationHelper: NotificationHelper,
    private val resourceProvider: NotificationResourceProvider,
) {
    fun configureLockScreenNotification(
        builder: NotificationCompat.Builder,
        baseNotificationData: BaseNotificationData,
    ) {
        // Android decides whether the private content or this count-only version is visible.
        // Build independently: never copy sender, account, picture, style, ticker, or actions.
        val count = baseNotificationData.newMessagesCount
        val publicNotification = notificationHelper.createNotificationBuilder(
            baseNotificationData.accountId,
            NotificationChannelManager.ChannelType.MESSAGES,
            baseNotificationData.messagesNotificationChannelVersion,
        )
            .setSmallIcon(resourceProvider.iconNewMail)
            .setNumber(count)
            .setContentTitle(resourceProvider.newMessagesTitle(count))
            .setCategory(NotificationCompat.CATEGORY_EMAIL)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setSilent(true)
            .build()

        builder.setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        builder.setPublicVersion(publicNotification)
    }
}
