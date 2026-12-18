package app.smallthings.email.legacy.notification

import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.core.preference.LockScreenNotificationVisibility
import app.smallthings.email.feature.account.AccountId

internal class NotificationRepository(
    private val notificationStoreProvider: NotificationStoreProvider,
    private val notificationMessageProvider: NotificationMessageProvider,
    private val notificationContentCreator: NotificationContentCreator,
    private val generalSettingsManager: GeneralSettingsManager,
    private val notificationDataStore: NotificationDataStore,
    private val accountManager: LegacyAccountManager,
) {
    private val lockScreenNotificationVisibility: LockScreenNotificationVisibility
        get() = generalSettingsManager.getConfig().notification.lockScreenNotificationVisibility

    @Synchronized
    fun restoreNotifications(accountId: AccountId): NotificationData? {
        if (notificationDataStore.isAccountInitialized(accountId)) return null

        return accountManager.findById(accountId)?.let { account ->
            val activeNotifications = mutableListOf<NotificationHolder>()
            val inactiveNotifications = mutableListOf<InactiveNotificationHolder>()

            for (notificationMessage in notificationMessageProvider.getNotificationMessages(accountId)) {
                val isFromSelf = account.isAnIdentity(notificationMessage.message.from)
                val content = notificationContentCreator.createFromMessage(notificationMessage.message, isFromSelf)
                val notificationId = notificationMessage.notificationId
                if (notificationId != null) {
                    activeNotifications.add(NotificationHolder(notificationId, notificationMessage.timestamp, content))
                } else {
                    inactiveNotifications.add(InactiveNotificationHolder(notificationMessage.timestamp, content))
                }
            }

            notificationDataStore.initializeAccount(
                accountId,
                activeNotifications,
                inactiveNotifications,
                lockScreenNotificationVisibility,
            )?.takeIf { it.activeNotifications.isNotEmpty() }
        }
    }

    @Synchronized
    fun addNotification(
        accountId: AccountId,
        content: NotificationContent,
        timestamp: Long,
    ): AddNotificationResult? {
        val store = restoredStore(accountId) ?: return null

        return notificationDataStore.addNotification(accountId, content, timestamp)?.takeIf { result ->
            persist(accountId) { store.persistNotificationChanges(result.notificationStoreOperations, true) }
        }
    }

    @Synchronized
    fun removeNotifications(
        accountId: AccountId,
        clearNewMessageState: Boolean = true,
        selector: (List<MessageReference>) -> List<MessageReference>,
    ): RemoveNotificationsResult? {
        val store = restoredStore(accountId) ?: return null

        return notificationDataStore.removeNotifications(accountId, { plan ->
            persist(accountId) { store.persistRemoval(clearNewMessageState, plan) }
        }, selector)
    }

    @Synchronized
    fun clearNotifications(accountId: AccountId, clearNewMessageState: Boolean): Boolean {
        val store = notificationStoreProvider.getNotificationStore(accountId)
        notificationDataStore.clearNotifications(accountId)
        return persist(accountId) { store.clearNotifications(clearNewMessageState) }
    }

    // Opening a store can create a database. Do not resurrect a removed account
    // or open a writer for a rejected snapshot. Resolve it before mutating RAM.
    private fun restoredStore(accountId: AccountId): NotificationStore? {
        restoreNotifications(accountId)
        if (!notificationDataStore.isAccountInitialized(accountId) || accountManager.findById(accountId)?.id != accountId) {
            return null
        }
        return notificationStoreProvider.getNotificationStore(accountId)
    }

    private inline fun persist(accountId: AccountId, write: () -> Boolean): Boolean {
        var committed = false
        try {
            committed = write()
            return committed
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw e
        } finally {
            if (!committed) notificationDataStore.clearNotifications(accountId)
        }
    }
}
