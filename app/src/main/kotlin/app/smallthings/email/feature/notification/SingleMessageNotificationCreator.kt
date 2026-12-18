package app.smallthings.email.legacy.notification

import android.app.Application
import androidx.core.app.NotificationCompat
import androidx.core.graphics.drawable.IconCompat
import app.smallthings.email.legacy.notification.NotificationChannelManager.ChannelType
import app.smallthings.email.legacy.logging.Log
import app.smallthings.email.core.preference.notification.NotificationPreferenceManager
import androidx.core.app.NotificationCompat.Builder as NotificationBuilder

private const val TAG = "SingleMessageNotificationCreator"

internal class SingleMessageNotificationCreator(
    private val notificationHelper: NotificationHelper,
    private val actionCreator: NotificationActionCreator,
    private val resourceProvider: NotificationResourceProvider,
    private val lockScreenNotificationCreator: LockScreenNotificationCreator,
    private val notificationPreferenceManager: NotificationPreferenceManager,
    private val application: Application,
) {
    fun createSingleNotification(
        baseNotificationData: BaseNotificationData,
        singleNotificationData: SingleNotificationData,
        isGroupSummary: Boolean = false,
    ) {
        val accountId = baseNotificationData.accountId
        val notificationId = singleNotificationData.notificationId
        val content = singleNotificationData.content

        val notification = notificationHelper.createNotificationBuilder(
            accountId,
            ChannelType.MESSAGES,
            baseNotificationData.messagesNotificationChannelVersion,
        )
            .setCategory(NotificationCompat.CATEGORY_EMAIL)
            .setGroup(baseNotificationData.groupKey)
            .setGroupSummary(isGroupSummary)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_SUMMARY)
            .setSmallIcon(resourceProvider.iconNewMail)
            .setAvatar(singleNotificationData.content)
            .setColor(baseNotificationData.color)
            .setWhen(singleNotificationData.timestamp)
            .setTicker(content.summary)
            .setContentTitle(content.sender.personal)
            .setContentText(content.subject)
            .setSubText(baseNotificationData.accountName)
            .setBigText(content.preview)
            .setContentIntent(actionCreator.createViewMessagePendingIntent(content.messageReference))
            .setDeleteIntent(actionCreator.createDismissMessagePendingIntent(content.messageReference))
            .addMailActions(singleNotificationData, resourceProvider, actionCreator)
            .setAppearance(singleNotificationData.isSilent, baseNotificationData.appearance)
            .setLockScreenNotification(baseNotificationData)
            .build()

        if (isGroupSummary) {
            Log.v(
                TAG,
                "Creating single summary notification (silent=%b): %s",
                singleNotificationData.isSilent,
                notification,
            )
        }
        notificationHelper.notify(accountId, notificationId, notification)
    }

    private fun NotificationBuilder.setAvatar(content: NotificationContent) = apply {
        resourceProvider.avatar(content.sender)?.let {
            setLargeIcon(IconCompat.createWithAdaptiveBitmap(it).toIcon(application))
        }
    }

    private fun NotificationBuilder.setBigText(text: CharSequence) = apply {
        setStyle(NotificationCompat.BigTextStyle().bigText(text))
    }

    private fun NotificationBuilder.setLockScreenNotification(
        notificationData: BaseNotificationData,
    ) = apply {
        lockScreenNotificationCreator.configureLockScreenNotification(this, notificationData.copy(newMessagesCount = 1))
    }
}
