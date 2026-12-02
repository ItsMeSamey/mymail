package app.smallthings.email.legacy.notification

import app.smallthings.email.feature.account.AccountId

interface NotificationStoreProvider {
    fun getNotificationStore(accountId: AccountId): NotificationStore
}
