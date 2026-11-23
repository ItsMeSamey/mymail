package app.smallthings.email.legacy.backend.imap

import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mail.store.imap.ImapStore
import app.smallthings.email.legacy.mail.store.imap.OpenMode

internal class CommandUploadMessage(private val imapStore: ImapStore) {

    fun uploadMessage(folderServerId: String, message: Message): String? {
        val folder = imapStore.getFolder(folderServerId)
        try {
            folder.open(OpenMode.READ_WRITE)

            val localUid = message.uid
            val uidMap = folder.appendMessages(listOf(message))

            return uidMap?.get(localUid)
        } finally {
            folder.close()
        }
    }
}
