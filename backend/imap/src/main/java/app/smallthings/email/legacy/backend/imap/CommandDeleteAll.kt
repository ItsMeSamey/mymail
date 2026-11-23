package app.smallthings.email.legacy.backend.imap

import app.smallthings.email.legacy.mail.store.imap.ImapStore
import app.smallthings.email.legacy.mail.store.imap.OpenMode
import app.smallthings.email.core.common.exception.MessagingException

internal class CommandDeleteAll(private val imapStore: ImapStore) {

    @Throws(MessagingException::class)
    fun deleteAll(folderServerId: String) {
        val remoteFolder = imapStore.getFolder(folderServerId)
        try {
            remoteFolder.open(OpenMode.READ_WRITE)

            remoteFolder.deleteAllMessages()
        } finally {
            remoteFolder.close()
        }
    }
}
