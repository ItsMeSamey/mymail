package app.smallthings.email.legacy.notification

import android.app.Notification
import androidx.core.app.NotificationCompat
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.feature.account.AccountId

internal class ServerErrorNotificationController(
    private val notificationHelper: NotificationHelper,
    private val actionCreator: NotificationActionCreator,
    private val resourceProvider: NotificationResourceProvider,
    private val accountManager: LegacyAccountManager,
    private val notificationIdRegistry: AccountNotificationIdRegistry,
) {
    fun showCertificateErrorNotification(accountId: AccountId, incoming: Boolean) {
        val account = accountManager.findById(accountId) ?: return

        val id = notificationIdRegistry.getOrAllocate(accountId, certificateKind(incoming)).value
        post(
            account, incoming, id,
            title = resourceProvider.certificateErrorTitle(account.profile.name),
            text = resourceProvider.certificateErrorBody(),
            publicTitle = resourceProvider.certificateErrorTitle(),
        )
    }

    fun showAuthenticationErrorNotification(accountId: AccountId, incoming: Boolean) {
        val account = accountManager.findById(accountId) ?: return
        val id = notificationIdRegistry.getOrAllocate(accountId, authenticationKind(incoming)).value
        val title = resourceProvider.authenticationErrorTitle()
        post(account, incoming, id, title, resourceProvider.authenticationErrorBody(account.profile.name), publicTitle = title)
    }

    fun clearCertificateErrorNotifications(accountId: AccountId, incoming: Boolean) {
        clear(accountId, certificateKind(incoming))
    }

    fun clearAuthenticationErrorNotification(accountId: AccountId, incoming: Boolean) {
        clear(accountId, authenticationKind(incoming))
    }

    private fun certificateKind(incoming: Boolean) =
        if (incoming) AccountNotificationKind.CertificateErrorIncoming else AccountNotificationKind.CertificateErrorOutgoing

    private fun authenticationKind(incoming: Boolean) =
        if (incoming) AccountNotificationKind.AuthenticationErrorIncoming else AccountNotificationKind.AuthenticationErrorOutgoing

    private fun clear(accountId: AccountId, kind: AccountNotificationKind) {
        val id = notificationIdRegistry.getOrAllocate(accountId, kind).value
        notificationHelper.getNotificationManager().cancel(id)
    }

    private fun post(
        account: LegacyAccount,
        incoming: Boolean,
        notificationId: Int,
        title: String,
        text: String,
        publicTitle: String,
    ) {
        val editServerSettingsPendingIntent = if (incoming) {
            actionCreator.getEditIncomingServerSettingsIntent(account)
        } else {
            actionCreator.getEditOutgoingServerSettingsIntent(account)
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
            .setContentIntent(editServerSettingsPendingIntent)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPublicVersion(createLockScreenNotification(account, publicTitle))
            .setCategory(NotificationCompat.CATEGORY_ERROR)
            .setErrorAppearance()

        notificationHelper.notify(notificationId, notificationBuilder.build())
    }

    private fun createLockScreenNotification(account: LegacyAccount, title: String): Notification {
        return notificationHelper
            .createNotificationBuilder(
                account.id,
                NotificationChannelManager.ChannelType.MISCELLANEOUS,
                account.messagesNotificationChannelVersion,
            )
            .setSmallIcon(resourceProvider.iconWarning)
            .setColor(account.profile.color)
            .setWhen(System.currentTimeMillis())
            .setContentTitle(title)
            .build()
    }
}
