package app.smallthings.email.legacy.backend.imap

import app.smallthings.email.legacy.backend.api.BackendFolder
import app.smallthings.email.legacy.backend.api.BackendStorage
import app.smallthings.email.legacy.backend.api.FolderDownloadPlan
import app.smallthings.email.legacy.backend.api.LocalSyncMessages
import app.smallthings.email.legacy.backend.api.PollBodies
import app.smallthings.email.legacy.backend.api.SyncConfig
import app.smallthings.email.legacy.backend.api.SyncConfig.ExpungePolicy
import app.smallthings.email.legacy.backend.api.SyncListener
import app.smallthings.email.legacy.backend.api.pollMailbox
import app.smallthings.email.legacy.backend.api.propagateInterruption
import app.smallthings.email.legacy.mail.DefaultBodyFactory
import app.smallthings.email.backend.MailBackend
import app.smallthings.email.backend.Receive
import app.smallthings.email.legacy.mail.FetchProfile.Item
import app.smallthings.email.legacy.mail.helper.fetchProfileOf
import app.smallthings.email.legacy.mail.MessageDownloadState
import app.smallthings.email.legacy.mail.internet.MessageExtractor
import app.smallthings.email.legacy.mail.store.imap.FetchListener
import app.smallthings.email.legacy.mail.store.imap.ImapFolder
import app.smallthings.email.legacy.mail.store.imap.ImapMessage
import app.smallthings.email.legacy.mail.store.imap.ImapStore
import app.smallthings.email.legacy.mail.store.imap.OpenMode
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.legacy.logging.Log

private const val TAG = "ImapSync"

internal class ImapSync(
    private val accountName: String,
    private val backendStorage: BackendStorage,
    private val imapStore: ImapStore,
) {
    suspend fun sync(folder: String, syncConfig: SyncConfig, listener: SyncListener) {
        Log.i(TAG, "Synchronizing folder %s:%s", accountName, folder)
        var remote: ImapFolder? = null
        backendStorage.pollMailbox(folder, listener, release = { remote?.close() }) { backendFolder ->
            val remoteFolder = imapStore.getFolder(folder).also { remote = it }
            if (syncConfig.expungePolicy === ExpungePolicy.ON_POLL) {
                Log.d(TAG, "SYNC: Expunging folder %s:%s", accountName, folder)
                if (!remoteFolder.isOpen || remoteFolder.mode != OpenMode.READ_WRITE) {
                    remoteFolder.open(OpenMode.READ_WRITE)
                }
                remoteFolder.expunge()
            }

            remoteFolder.open(OpenMode.READ_ONLY)

            listener.syncAuthenticationSuccess()

            val count = remoteFolder.messageCount
            val highestKnownUid = FolderDownloadPlan.bindEpoch(
                backendFolder, folder, remoteFolder.getUidValidity(), count,
            )
            val localMessages = LocalSyncMessages(backendFolder, syncConfig)
            val earliestDate = syncConfig.earliestPollDate
            var newestFirst = true
            var previousUid = Long.MAX_VALUE
            var observed = highestKnownUid
            try {
                val messages = localMessages.headers(
                    folder, count, listener,
                    fetch = { start, end -> remoteFolder.getMessages(start, end, earliestDate, null) },
                    probeEarlier = { start -> remoteFolder.areMoreMessagesAvailable(start, earliestDate) },
                ) { message, included ->
                    val uid = message.uid.toLong()
                    if (uid > observed) observed = uid
                    if (included) {
                        if (uid > previousUid) newestFirst = false
                        previousUid = uid
                    }
                }
                downloadMessages(syncConfig, remoteFolder, backendFolder, messages, newestFirst, highestKnownUid, listener)
            } catch (e: Exception) {
                if (e is java.util.concurrent.CancellationException || e is InterruptedException) observed = highestKnownUid
                throw e
            } finally {
                // Includes headers excluded by the date window, even on a failed body fetch.
                if (observed > highestKnownUid) backendFolder.setFolderExtraNumber(FolderDownloadPlan.HIGHEST_UID, observed)
            }
        }
    }

    suspend fun downloadMessage(syncConfig: SyncConfig, folderServerId: String, messageServerId: String) {
        val backendFolder = backendStorage.getFolder(folderServerId)
        imapStore.selected(folderServerId, Selected.DOWNLOAD) {
            downloadMessages(syncConfig, this, backendFolder, listOf(getMessage(messageServerId)), true, null, SimpleSyncListener())
        }
    }

    private fun receiver(deliver: suspend (ImapMessage, Boolean) -> Unit) = object : FetchListener {
        override suspend fun onFetchResponse(message: ImapMessage, isFirstResponse: Boolean) = deliver(message, isFirstResponse)
    }

    @Suppress("LongMethod")
    private suspend fun downloadMessages(
        syncConfig: SyncConfig,
        remoteFolder: ImapFolder,
        backendFolder: BackendFolder,
        inputMessages: List<ImapMessage>,
        newestFirst: Boolean,
        highestKnownUid: Long?,
        listener: SyncListener,
    ) {
        val folder = remoteFolder.serverId
        val maxSize = syncConfig.maximumAutoDownloadMessageSize
        val flags = ArrayList<ImapMessage>()
        val pending = ArrayList<ImapMessage>()
        FolderDownloadPlan.imap(inputMessages, backendFolder, pending::add, flags::add)
        val pass = PollBodies<ImapMessage>(folder, syncConfig, listener, pending.size + flags.size, pop3 = false) {
            highestKnownUid != null && it.uid?.toLongOrNull()?.let { uid -> uid <= highestKnownUid } == true
        }

        var phase = 0
        while (true) {
            val queued = (if (pending.isEmpty()) 0 else 1) or (if (pass.small.isEmpty()) 0 else 2) or
                (if (pass.large.isEmpty()) 0 else 4) or (if (flags.isEmpty()) 0 else 8)
            phase = MailBackend.fetchStep(Receive.POLL, phase, queued)
            when (phase) {
                0 -> break
                1 -> {
                    val ordered = FolderDownloadPlan.newestImapFirst(pending, backendFolder.visibleLimit, newestFirst)
                    val profile = fetchProfileOf(Item.FLAGS, Item.ENVELOPE)
                    remoteFolder.fetch(ordered, profile, receiver { message, first -> pass.envelope(message, first) }, maxSize)
                    pending.clear()
                }
                2 -> {
                    remoteFolder.fetch(pass.small, fetchProfileOf(Item.BODY), receiver { message, first ->
                        try {
                            backendFolder.saveMessage(message, MessageDownloadState.FULL)
                            pass.saved(message, first)
                        } catch (e: Exception) {
                            e.propagateInterruption()
                            Log.e(TAG, e, "SYNC: fetch small messages")
                        }
                    }, -1)
                    pass.small.clear()
                }
                3 -> {
                    remoteFolder.fetch(pass.large, fetchProfileOf(Item.STRUCTURE), null, maxSize)
                    for (message in pass.large) {
                        if (message.body == null) {
                            remoteFolder.fetch(listOf(message), fetchProfileOf(Item.BODY_SANE), null, maxSize)
                        } else {
                            val factory = DefaultBodyFactory()
                            for (part in MessageExtractor.collectTextParts(message)) {
                                remoteFolder.fetchPart(message, part, factory, maxSize)
                            }
                        }
                        backendFolder.saveMessage(message, MessageDownloadState.PARTIAL)
                        pass.saved(message)
                    }
                    pass.large.clear()
                }
                4 -> {
                    val generation = remoteFolder.getUidValidity()
                    val live = if (flags.none { it.isSet(Flag.DELETED) }) flags else flags.filterNot { it.isSet(Flag.DELETED) }
                    if (live.isNotEmpty()) remoteFolder.fetch(live, fetchProfileOf(Item.FLAGS), null, maxSize)
                    FolderDownloadPlan.refreshFlags(backendFolder, folder, syncConfig, generation, flags) { uid, changed ->
                        if (changed) listener.syncFlagChanged(folder, uid)
                        pass.progress()
                    }
                }
                else -> error("Invalid IMAP sync action")
            }
        }
        Log.d(TAG, "SYNC: Synced remote messages for folder %s, %d new messages", folder, pass.downloaded)
    }
}
