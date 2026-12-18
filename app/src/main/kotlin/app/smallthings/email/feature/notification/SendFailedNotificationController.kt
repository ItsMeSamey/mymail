package app.smallthings.email.legacy.notification

import android.app.Notification
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.common.exception.rootCauseMessage
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.api.OutboxFolderManager
import app.smallthings.email.legacy.mailstore.OutboxDeliveryException

internal class SendFailedNotificationController(
    private val notificationHelper: NotificationHelper,
    private val actionBuilder: NotificationActionCreator,
    private val resourceProvider: NotificationResourceProvider,
    private val generalSettingsManager: GeneralSettingsManager,
    private val outboxFolderManager: OutboxFolderManager,
    private val accountManager: LegacyAccountManager,
    private val notificationIdRegistry: AccountNotificationIdRegistry,
) {
    fun showSendFailedNotification(accountId: AccountId, exception: Exception) {
        val account = accountManager.findById(accountId) ?: return
        val outboxStatus = (exception as? OutboxDeliveryException)?.status
        val title = if (outboxStatus != null) resourceProvider.outboxDeliveryTitle() else resourceProvider.sendFailedTitle()
        val text = outboxStatus?.let(resourceProvider::outboxDeliveryMessage) ?: exception.rootCauseMessage.orEmpty()

        val notificationId = getNotificationId(accountId)

        val pendingIntent = outboxFolderManager.getOutboxFolderIdSync(accountId).let { outboxFolderId ->
            if (outboxFolderId != -1L) {
                actionBuilder.createViewFolderPendingIntent(accountId, outboxFolderId)
            } else {
                actionBuilder.createViewFolderListPendingIntent(accountId)
            }
        }

        val notificationBuilder = notificationHelper
            .createNotificationBuilder(
                account.id,
                NotificationChannelManager.ChannelType.MISCELLANEOUS,
                account.messagesNotificationChannelVersion,
            )
            .setSmallIcon(resourceProvider.iconWarning)
            .setColor(account.profile.color)
            .setWhen(System.currentTimeMillis())
            .setAutoCancel(true)
            .setTicker(title)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(pendingIntent)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPublicVersion(createLockScreenNotification(account, title))
            .setCategory(NotificationCompat.CATEGORY_ERROR)
            .setErrorAppearance()

        notificationHelper.notify(notificationId, notificationBuilder.build())
    }

    fun clearSendFailedNotification(accountId: AccountId) {
        val notificationId = getNotificationId(accountId)
        notificationManager.cancel(notificationId)
    }

    private fun getNotificationId(accountId: AccountId): Int {
        return notificationIdRegistry.getOrAllocate(accountId, AccountNotificationKind.SendFailed).value
    }

    private fun createLockScreenNotification(account: LegacyAccount, title: String): Notification {
        return notificationHelper
            .createNotificationBuilder(
                account.id, NotificationChannelManager.ChannelType.MISCELLANEOUS,
                account.messagesNotificationChannelVersion,
            )
            .setSmallIcon(resourceProvider.iconWarning)
            .setColor(account.profile.color)
            .setWhen(System.currentTimeMillis())
            .setContentTitle(title)
            .build()
    }

    private val notificationManager: NotificationManagerCompat
        get() = notificationHelper.getNotificationManager()
}
