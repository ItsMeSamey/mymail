package app.smallthings.email.legacy.backend.pop3

import app.smallthings.email.legacy.backend.api.BackendStorage
import app.smallthings.email.legacy.mail.FetchProfile.Item.BODY
import app.smallthings.email.legacy.mail.FetchProfile.Item.FLAGS
import app.smallthings.email.legacy.mail.MessageDownloadState
import app.smallthings.email.legacy.mail.helper.fetchProfileOf
import app.smallthings.email.legacy.mail.store.pop3.Pop3Store

internal class CommandDownloadMessage(private val backendStorage: BackendStorage, private val pop3Store: Pop3Store) {

    suspend fun downloadCompleteMessage(folderServerId: String, messageServerId: String) {
        val folder = pop3Store.getFolder(folderServerId)
        try {
            folder.open()

            val message = folder.getMessage(messageServerId)
            folder.fetch(listOf(message), fetchProfileOf(FLAGS, BODY), null, 0)

            val backendFolder = backendStorage.getFolder(folderServerId)
            backendFolder.saveMessage(message, MessageDownloadState.FULL)
        } finally {
            folder.close()
        }
    }
}
