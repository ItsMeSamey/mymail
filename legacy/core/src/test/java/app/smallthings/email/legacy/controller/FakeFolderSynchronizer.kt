package app.smallthings.email.legacy.controller

import app.smallthings.email.compat.legacy.message.controller.MessagingListener
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.FolderId

class FakeFolderSynchronizer : FolderSynchronizer {
    val synchronizedFolders = mutableListOf<Pair<AccountId, FolderId>>()
    val sentPendingMessages = mutableListOf<AccountId>()

    override fun synchronizeFolder(accountId: AccountId, folderId: FolderId, listener: MessagingListener?) {
        synchronizedFolders += accountId to folderId
    }

    override fun sendPendingMessages(accountId: AccountId, listener: MessagingListener?) {
        sentPendingMessages += accountId
    }
}
