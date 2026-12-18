package app.smallthings.email.legacy.notification

import java.util.concurrent.ConcurrentHashMap
import app.smallthings.email.core.android.account.AccountDefaultsProvider.Companion.UNASSIGNED_ACCOUNT_NUMBER
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.notification.api.NotificationId

/**
 * Registry for managing and allocating unique notification IDs for specific account-related notifications.
 *
 * This interface provides methods to either retrieve an existing notification ID or allocate a new one
 * for a given combination of account ID and notification kind. It ensures unique notification IDs are
 * assigned for each account and notification type.
 */
internal interface AccountNotificationIdRegistry {
    fun getOrAllocate(accountId: AccountId, kind: AccountNotificationKind): NotificationId

    fun getOrAllocate(accountId: AccountId, kind: AccountNotificationKind, index: Int): NotificationId

    /**
     * Returns the IDs of all new mail notifications of the account, or an empty list when its account number is
     * unknown, e.g. for an account removed before the app was restarted.
     */
    fun getAllNewMailNotificationIds(accountId: AccountId): List<NotificationId>
}

internal class DefaultAccountNotificationIdRegistry(
    private val accountManager: LegacyAccountManager,
) : AccountNotificationIdRegistry {
    // Notifications of a removed account must still be cancellable, so remember the last known account numbers
    private val lastKnownAccountNumbers = ConcurrentHashMap<AccountId, Int>()

    override fun getOrAllocate(
        accountId: AccountId,
        kind: AccountNotificationKind,
    ): NotificationId = allocate(accountId, NotificationIds.offset(kind, null))

    override fun getOrAllocate(
        accountId: AccountId,
        kind: AccountNotificationKind,
        index: Int,
    ): NotificationId {
        require(kind == AccountNotificationKind.SingleMessage) { "Only SingleMessage notifications have an index" }
        return allocate(accountId, NotificationIds.offset(kind, index))
    }

    override fun getAllNewMailNotificationIds(accountId: AccountId): List<NotificationId> {
        val accountNumber = findAccountNumber(accountId) ?: return emptyList()
        return NotificationIds.getAllMessageNotificationIds(accountNumber).map(::NotificationId)
    }

    private fun allocate(accountId: AccountId, offset: Int): NotificationId =
        NotificationId(NotificationIds.signedId(getAccountNumber(accountId), offset))

    private fun getAccountNumber(accountId: AccountId): Int {
        return requireNotNull(findAccountNumber(accountId)) { "Account not found" }
    }

    private fun findAccountNumber(accountId: AccountId): Int? {
        val account = accountManager.findById(accountId) ?: return lastKnownAccountNumbers[accountId]
        require(account.accountNumber != UNASSIGNED_ACCOUNT_NUMBER) { "Account number not assigned" }
        lastKnownAccountNumbers[accountId] = account.accountNumber
        return account.accountNumber
    }
}
