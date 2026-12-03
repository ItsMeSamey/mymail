package app.smallthings.email.legacy.backend.imap

import app.smallthings.email.legacy.mail.store.imap.ImapStore
import app.smallthings.email.legacy.mail.store.imap.OpenMode
import app.smallthings.email.legacy.logging.Log

private const val TAG = "CommandExpunge"

internal class CommandExpunge(private val imapStore: ImapStore) {

    fun expunge(folderServerId: String, uidValidity: Long? = null) {
        Log.d(TAG, "processPendingExpunge: started")

        val remoteFolder = imapStore.getFolder(folderServerId)
        try {
            remoteFolder.open(OpenMode.READ_WRITE)
            remoteFolder.checkReplayUidValidity(uidValidity)

            remoteFolder.expunge()

            Log.d(TAG, "processPendingExpunge: complete")
        } finally {
            remoteFolder.close()
        }
    }

    fun expungeMessages(folderServerId: String, messageServerIds: List<String>) {
        val remoteFolder = imapStore.getFolder(folderServerId)
        try {
            remoteFolder.open(OpenMode.READ_WRITE)

            remoteFolder.expungeUids(messageServerIds)
        } finally {
            remoteFolder.close()
        }
    }
}
