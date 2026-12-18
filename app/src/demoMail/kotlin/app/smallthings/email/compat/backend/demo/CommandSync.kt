package app.smallthings.email.compat.backend.demo

import app.smallthings.email.legacy.backend.api.BackendFolder.MoreMessages
import app.smallthings.email.legacy.backend.api.BackendStorage
import app.smallthings.email.legacy.backend.api.SyncListener
import app.smallthings.email.legacy.mail.MessageDownloadState

internal class CommandSync(
    private val backendStorage: BackendStorage,
    private val demoStore: DemoStore,
) {

    suspend fun sync(folderServerId: String, listener: SyncListener) {
        listener.syncStarted(folderServerId)

        val folder = demoStore.getFolder(folderServerId)
        if (folder == null) {
            listener.syncFailed(folderServerId, "Folder $folderServerId doesn't exist", null)
            return
        }

        val backendFolder = backendStorage.getFolder(folderServerId)

        val localMessageServerIds = backendFolder.getMessageServerIds()
        if (localMessageServerIds.isNotEmpty()) {
            backendFolder.recordSync(System.currentTimeMillis(), null)
            listener.syncFinished(folderServerId)
            return
        }

        for (messageServerId in folder.messageServerIds) {
            val message = demoStore.getMessage(folderServerId, messageServerId)
            backendFolder.saveMessage(message, MessageDownloadState.FULL)
            listener.syncNewMessage(folderServerId, messageServerId, isOldMessage = false)
        }

        backendFolder.setMoreMessages(MoreMessages.FALSE)
        backendFolder.recordSync(System.currentTimeMillis(), null)

        listener.syncFinished(folderServerId)
    }
}
