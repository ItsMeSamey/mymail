package app.smallthings.email.legacy.backend.imap

import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.legacy.mail.store.imap.SectionReceiptListener
import app.smallthings.email.legacy.backend.api.BackendStorage
import app.smallthings.email.backend.MailBackend
import app.smallthings.email.backend.Receive
import app.smallthings.email.legacy.backend.api.IMAP_UID_VALIDITY
import app.smallthings.email.legacy.backend.api.SearchPage
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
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

internal class CommandDownloadMessage(private val backendStorage: BackendStorage, private val imapStore: ImapStore) {

    suspend fun downloadSearchPage(page: SearchPage) {
        if (page.isEmpty()) return
        page.checkCurrent()
        imapStore.selected(page.serverId, Selected.DOWNLOAD) {
            val folder = this
            val local = backendStorage.getFolder(page.serverId)
            val headers = fetchProfileOf(FLAGS, ENVELOPE)
            val structure = fetchProfileOf(STRUCTURE)
            var offset = 0
            while (offset < page.size) {
                currentCoroutineContext().ensureActive()
                page.checkCurrent()
                val count = MailBackend.searchWindow(
                    page.size - offset, page.epoch, folder.getUidValidity(), local.getFolderExtraNumber(IMAP_UID_VALIDITY),
                )
                val ids = page.subList(offset, offset + count).distinct()
                val messages = ids.map { uid ->
                    if (MailBackend.fetchStep(Receive.SEARCH_UID, 0, head = uid) != 1) {
                        throw MessagingException("Invalid search UID")
                    }
                    folder.getMessage(uid)
                }
                // RealImapFolder requires separate header and structure fetches.
                val envelopes = this@CommandDownloadMessage.fetch(folder, messages, headers)
                currentCoroutineContext().ensureActive()
                page.checkCurrent()
                val parts = this@CommandDownloadMessage.fetch(folder, messages, structure)
                currentCoroutineContext().ensureActive()
                page.checkCurrent()
                val ready = MailBackend.searchWindow(
                    ids.size, page.epoch, folder.getUidValidity(), local.getFolderExtraNumber(IMAP_UID_VALIDITY),
                    envelopes, parts,
                )
                if (ready > 0) local.insertSearchResults(page.withIds(ids.subList(0, ready)), messages.subList(0, ready))
                if (ready != ids.size) throw MessagingException("Requested message was unavailable")
                offset += count
            }
        }
    }

    suspend fun downloadCompleteMessage(folderServerId: String, messageServerId: String, expectedUidValidity: Long? = null, publish: ((app.smallthings.email.legacy.mail.Message) -> Unit)? = null) {
        imapStore.selected(folderServerId, Selected.DOWNLOAD) {
            val message = getMessage(messageServerId)
            val ownedFiles = if (publish != null) message.fetchedBodyFiles() else null
            ownedFiles.use {
                if (expectedUidValidity != null && getUidValidity() != expectedUidValidity) {
                    throw MessagingException("Mailbox identity changed")
                }
                val receipt = this@CommandDownloadMessage.fetch(this, listOf(message), fetchProfileOf(FLAGS, BODY))
                when (MailBackend.fetchStep(Receive.CACHE, receipt, if (publish != null) 1 else 0)) {
                    1 -> backendStorage.getFolder(folderServerId).saveMessage(message, MessageDownloadState.FULL)
                    2 -> checkNotNull(publish).invoke(message)
                    else -> throw MessagingException("Requested message was unavailable")
                }
            }
        }
    }

    private suspend fun fetch(folder: ImapFolder, rows: List<ImapMessage>, profile: FetchProfile): Int {
        var received = 0
        folder.fetch(rows, profile, object : SectionReceiptListener {
            override suspend fun onFetchResponse(message: ImapMessage, isFirstResponse: Boolean) {
                val index = rows.indexOfFirst { it === message }
                if (index >= 0) received = received or (1 shl index)
            }
        }, maxDownloadSize = 0)
        return received
    }
}
