package app.smallthings.email.legacy.notification

import app.smallthings.email.compat.legacy.mailstore.MessageStoreManager
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.feature.account.AccountId

internal class MessageStoreNewMessageStateStore(
    private val messageStoreManager: MessageStoreManager,
) : NewMessageStateStore {
    override fun setNewMessageState(accountId: AccountId, messageReference: MessageReference, newMessage: Boolean) {
        messageStoreManager.getMessageStore(accountId).setNewMessageState(
            folderId = messageReference.folderId,
            messageServerId = messageReference.uid,
            newMessage = newMessage,
        )
    }

    override fun clearNewMessageState(accountId: AccountId) {
        messageStoreManager.getMessageStore(accountId).clearNewMessageState()
    }
}
