package app.smallthings.email.legacy.notification

import app.smallthings.email.legacy.mailstore.NotificationMessage
import app.smallthings.email.feature.account.AccountId

internal class FakeNotificationMessageProvider : NotificationMessageProvider {
    private val notificationMessages = mutableMapOf<AccountId, MutableList<NotificationMessage>>()

    fun add(accountId: AccountId, notificationMessage: NotificationMessage) {
        notificationMessages.getOrPut(accountId) { mutableListOf() }.add(notificationMessage)
    }

    override fun getNotificationMessages(accountId: AccountId): List<NotificationMessage> {
        return notificationMessages[accountId].orEmpty().toList()
    }
}
