package app.smallthings.email.legacy.notification

import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.feature.account.AccountId

internal class FakeNewMessageStateStore : NewMessageStateStore {
    val newMessageStates = mutableMapOf<MessageReference, Boolean>()
    val clearedAccountIds = mutableListOf<AccountId>()

    override fun setNewMessageState(accountId: AccountId, messageReference: MessageReference, newMessage: Boolean) {
        newMessageStates[messageReference] = newMessage
    }

    override fun clearNewMessageState(accountId: AccountId) {
        clearedAccountIds.add(accountId)
    }
}
