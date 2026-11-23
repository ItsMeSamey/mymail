package app.smallthings.email.legacy.backend.imap

import app.smallthings.email.legacy.mail.BodyFactory
import app.smallthings.email.legacy.mail.Part
import app.smallthings.email.legacy.mail.store.imap.ImapStore
import app.smallthings.email.legacy.mail.store.imap.OpenMode

internal class CommandFetchMessage(private val imapStore: ImapStore) {

    fun fetchPart(folderServerId: String, messageServerId: String, part: Part, bodyFactory: BodyFactory) {
        val folder = imapStore.getFolder(folderServerId)
        try {
            folder.open(OpenMode.READ_WRITE)

            val message = folder.getMessage(messageServerId)
            folder.fetchPart(message = message, part = part, bodyFactory = bodyFactory, maxDownloadSize = -1)
        } finally {
            folder.close()
        }
    }
}
