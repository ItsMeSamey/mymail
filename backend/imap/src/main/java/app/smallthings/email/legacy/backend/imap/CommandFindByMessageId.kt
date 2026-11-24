package app.smallthings.email.legacy.backend.imap

import app.smallthings.email.legacy.mail.store.imap.ImapStore
import app.smallthings.email.legacy.mail.store.imap.OpenMode

internal class CommandFindByMessageId(private val imapStore: ImapStore) {

    fun findDraftByMessageId(folderServerId: String, messageId: String): String? {
        val folder = imapStore.getFolder(folderServerId)
        try {
            folder.open(OpenMode.READ_ONLY)
            return folder.getUniqueUidFromMessageId(messageId)
        } finally {
            folder.close()
        }
    }

    fun findByMessageId(folderServerId: String, messageId: String): String? {
        val folder = imapStore.getFolder(folderServerId)
        try {
            folder.open(OpenMode.READ_WRITE)
            return folder.getUidFromMessageId(messageId)
        } finally {
            folder.close()
        }
    }
}
