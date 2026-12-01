package app.smallthings.email.legacy.controller

import app.smallthings.email.compat.legacy.message.controller.MessagingListener
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.FolderId

/**
 * Synchronizes single folders of an account with the server.
 */
interface FolderSynchronizer {
    /**
     * Starts a background synchronization of the folder with the given [folderId].
     */
    fun synchronizeFolder(accountId: AccountId, folderId: FolderId, listener: MessagingListener?, onFinished: (Boolean) -> Unit)

    /**
     * Starts sending the messages waiting in the account's outbox.
     */
    fun sendPendingMessages(accountId: AccountId, listener: MessagingListener?)
}
