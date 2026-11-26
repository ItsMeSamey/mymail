package app.smallthings.email.legacy.backend.imap

import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.legacy.mail.store.imap.FetchListener
import app.smallthings.email.legacy.backend.api.BackendStorage
import app.smallthings.email.legacy.mail.FetchProfile
import app.smallthings.email.legacy.mail.FetchProfile.Item.BODY
import app.smallthings.email.legacy.mail.FetchProfile.Item.ENVELOPE
import app.smallthings.email.legacy.mail.FetchProfile.Item.FLAGS
import app.smallthings.email.legacy.mail.FetchProfile.Item.STRUCTURE
import app.smallthings.email.legacy.mail.fetchedBodyFiles
import app.smallthings.email.legacy.mail.MessageDownloadState
import app.smallthings.email.legacy.mail.helper.fetchProfileOf
import app.smallthings.email.legacy.mail.store.imap.ImapFolder
import app.smallthings.email.legacy.mail.store.imap.ImapMessage
import app.smallthings.email.legacy.mail.store.imap.ImapStore
import app.smallthings.email.legacy.mail.store.imap.OpenMode

internal class CommandDownloadMessage(private val backendStorage: BackendStorage, private val imapStore: ImapStore) {

    suspend fun downloadMessageStructure(folderServerId: String, messageServerId: String) {
        val folder = imapStore.getFolder(folderServerId)
        try {
            folder.open(OpenMode.READ_ONLY)

            val message = folder.getMessage(messageServerId)

            // fun fact: ImapFolder.fetch can't handle getting STRUCTURE at same time as headers
            fetchMessage(folder, message, fetchProfileOf(FLAGS, ENVELOPE))
            fetchMessage(folder, message, fetchProfileOf(STRUCTURE))

            val backendFolder = backendStorage.getFolder(folderServerId)
            backendFolder.saveMessage(message, MessageDownloadState.ENVELOPE)
        } finally {
            folder.close()
        }
    }

    suspend fun downloadCompleteMessage(folderServerId: String, messageServerId: String, expectedUidValidity: Long? = null, publish: ((app.smallthings.email.legacy.mail.Message) -> Unit)? = null) {
        val folder = imapStore.getFolder(folderServerId)
        try {
            folder.open(OpenMode.READ_ONLY)

            val message = folder.getMessage(messageServerId)
            val ownedFiles = if (publish != null) message.fetchedBodyFiles() else null
            ownedFiles.use {
                if (expectedUidValidity != null && folder.getUidValidity() != expectedUidValidity) {
                    throw MessagingException("Mailbox identity changed")
                }
                fetchMessage(folder, message, fetchProfileOf(FLAGS, BODY))

                if (publish != null) {
                    publish(message)
                } else {
                    backendStorage.getFolder(folderServerId).saveMessage(message, MessageDownloadState.FULL)
                }
            }
        } finally {
            folder.close()
        }
    }

    private suspend fun fetchMessage(remoteFolder: ImapFolder, message: ImapMessage, fetchProfile: FetchProfile) {
        val maxDownloadSize = 0
        val requestedUid = message.uid
        var received = false
        val listener = object : FetchListener {
            override suspend fun onFetchResponse(message: ImapMessage, isFirstResponse: Boolean) {
                if (message.uid == requestedUid) received = true
            }
        }
        remoteFolder.fetch(
            messages = listOf(element = message),
            fetchProfile = fetchProfile,
            listener = listener,
            maxDownloadSize = maxDownloadSize,
        )
        if (!received) throw MessagingException("Requested message was unavailable")
    }
}
