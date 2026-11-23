package app.smallthings.email.legacy.notification

import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.feature.account.AccountId

/**
 * Stores whether messages are new, i.e. whether they still have a new message notification.
 */
internal interface NewMessageStateStore {
    fun setNewMessageState(accountId: AccountId, messageReference: MessageReference, newMessage: Boolean)

    fun clearNewMessageState(accountId: AccountId)
}
