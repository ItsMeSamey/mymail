package app.smallthings.email.legacy.backend.imap

import app.smallthings.email.legacy.mail.store.imap.ImapStore
import app.smallthings.email.legacy.mail.store.imap.OpenMode
import app.smallthings.email.core.common.mail.Flag

internal class CommandMarkAllAsRead(private val imapStore: ImapStore) {

    fun markAllAsRead(folderServerId: String, uidValidity: Long? = null) {
        val remoteFolder = imapStore.getFolder(folderServerId)
        try {
            remoteFolder.open(OpenMode.READ_WRITE)
            remoteFolder.checkReplayUidValidity(uidValidity)

            remoteFolder.setFlagsForAllMessages(setOf(Flag.SEEN), true)
        } finally {
            remoteFolder.close()
        }
    }
}
