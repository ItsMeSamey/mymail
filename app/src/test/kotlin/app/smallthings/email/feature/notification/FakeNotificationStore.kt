package app.smallthings.email.legacy.notification

import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.compat.legacy.message.controller.MessageReference

internal class FakeNotificationStoreProvider : NotificationStoreProvider {
    private val notificationStores = mutableMapOf<AccountId, FakeNotificationStore>()

    var lookups = 0
        private set

    override fun getNotificationStore(accountId: AccountId): FakeNotificationStore {
        lookups++
        return notificationStores.getOrPut(accountId) { FakeNotificationStore(accountId) }
    }
}

internal class FakeNotificationStore(private val account: AccountId) : NotificationStore {
    val operations = mutableListOf<NotificationStoreOperation>()
    val newMessageStates = mutableMapOf<MessageReference, Boolean>()
    val clearedAccountIds = mutableListOf<AccountId>()
    var isCleared = false
    var reject = false
    var afterCommit: (() -> Unit)? = null

    val stale = mutableSetOf<MessageReference>()
    override fun persistRemoval(updateNewMessageState: Boolean, plan: RemovalPlan): Boolean {
        return persistNotificationChanges(plan { ref, _ -> ref in stale }, updateNewMessageState)
    }

    override fun persistNotificationChanges(
        operations: List<NotificationStoreOperation>,
        updateNewMessageState: Boolean,
    ): Boolean {
        if (reject) return false
        this.operations.addAll(operations)
        if (updateNewMessageState) {
            for (op in operations) when (op) {
                is NotificationStoreOperation.Add -> newMessageStates[op.messageReference] = true
                is NotificationStoreOperation.Remove -> if (!op.stale) newMessageStates[op.messageReference] = false
                else -> Unit
            }
        }
        afterCommit?.let(NotificationPublication::committed)
        return true
    }

    override fun clearNotifications(clearNewMessageState: Boolean): Boolean {
        if (reject) return false
        isCleared = true
        if (clearNewMessageState) clearedAccountIds.add(account)
        afterCommit?.let(NotificationPublication::committed)
        return true
    }
}
