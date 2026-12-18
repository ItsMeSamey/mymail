package app.smallthings.email.legacy.storage.notifications

import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import app.smallthings.email.legacy.notification.NotificationStore
import app.smallthings.email.legacy.notification.NotificationStoreProvider
import app.smallthings.email.feature.account.AccountId

class LegacyMailNotificationStoreProvider(private val localStoreProvider: LocalStoreProvider) : NotificationStoreProvider {
    override fun getNotificationStore(accountId: AccountId): NotificationStore {
        val localStore = localStoreProvider.getInstance(accountId)
        check(localStore.accountId == accountId)
        return LegacyMailNotificationStore(accountId, localStore.database, localStore::notifyChange)
    }
}
