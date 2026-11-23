package app.smallthings.email.legacy.notification

import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import app.smallthings.email.legacy.mailstore.NotificationMessage
import app.smallthings.email.feature.account.AccountId

internal class LocalStoreNotificationMessageProvider(
    private val localStoreProvider: LocalStoreProvider,
) : NotificationMessageProvider {
    override fun getNotificationMessages(accountId: AccountId): List<NotificationMessage> {
        return localStoreProvider.getInstance(accountId).notificationMessages
    }
}
