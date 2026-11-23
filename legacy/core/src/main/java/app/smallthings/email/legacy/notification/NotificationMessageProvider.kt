package app.smallthings.email.legacy.notification

import app.smallthings.email.legacy.mailstore.NotificationMessage
import app.smallthings.email.feature.account.AccountId

/**
 * Provides the persisted new message notifications of an account.
 */
internal fun interface NotificationMessageProvider {
    fun getNotificationMessages(accountId: AccountId): List<NotificationMessage>
}
