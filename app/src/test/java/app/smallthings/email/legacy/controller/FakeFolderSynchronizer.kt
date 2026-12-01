package app.smallthings.email.legacy.controller

import app.smallthings.email.compat.legacy.message.controller.MessagingListener
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.FolderId

class FakeFolderSynchronizer : FolderSynchronizer {
    val synchronizedFolders = mutableListOf<Pair<AccountId, FolderId>>()
    val completions = mutableListOf<(Boolean) -> Unit>()
    val sentPendingMessages = mutableListOf<AccountId>()

    override fun synchronizeFolder(accountId: AccountId, folderId: FolderId, listener: MessagingListener?, onFinished: (Boolean) -> Unit) {
        completions += onFinished
        synchronizedFolders += accountId to folderId
    }

    override fun sendPendingMessages(accountId: AccountId, listener: MessagingListener?) {
        sentPendingMessages += accountId
    }
}
