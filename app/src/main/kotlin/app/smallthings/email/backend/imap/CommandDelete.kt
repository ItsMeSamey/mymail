package app.smallthings.email.legacy.backend.imap

import app.smallthings.email.legacy.mail.store.imap.ImapStore
import app.smallthings.email.legacy.mail.store.imap.OpenMode
import app.smallthings.email.core.common.exception.MessagingException

internal class CommandDelete(private val imapStore: ImapStore) {

    @Throws(MessagingException::class)
    fun deleteDraftIfIdentityMatches(folderServerId: String, messageId: String, expectedUid: String) {
        val remoteFolder = imapStore.getFolder(folderServerId)
        try {
            remoteFolder.open(OpenMode.READ_WRITE)
            remoteFolder.deleteDraftIfIdentityMatches(messageId, expectedUid)
        } finally {
            remoteFolder.close()
        }
    }

    @Throws(MessagingException::class)
    fun deleteMessages(folderServerId: String, messageServerIds: List<String>, uidValidity: Long? = null) {
        val remoteFolder = imapStore.getFolder(folderServerId)
        try {
            remoteFolder.open(OpenMode.READ_WRITE)
            remoteFolder.checkReplayUidValidity(uidValidity)

            val messages = messageServerIds.map { uid -> remoteFolder.getMessage(uid) }

            remoteFolder.deleteMessages(messages)
        } finally {
            remoteFolder.close()
        }
    }
}
