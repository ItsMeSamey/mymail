package app.smallthings.email.legacy.backend.pop3

import app.smallthings.email.legacy.backend.api.BackendFolder
import app.smallthings.email.legacy.backend.api.BackendStorage
import app.smallthings.email.legacy.backend.api.FolderDownloadPlan
import app.smallthings.email.legacy.backend.api.LocalSyncMessages
import app.smallthings.email.legacy.backend.api.PollBodies
import app.smallthings.email.legacy.backend.api.SyncConfig
import app.smallthings.email.legacy.backend.api.SyncListener
import app.smallthings.email.legacy.backend.api.pollMailbox
import app.smallthings.email.legacy.backend.api.propagateInterruption
import app.smallthings.email.legacy.mail.FetchProfile
import app.smallthings.email.legacy.mail.MessageDownloadState
import app.smallthings.email.legacy.mail.MessageRetrievalListener
import app.smallthings.email.legacy.mail.store.pop3.Pop3Folder
import app.smallthings.email.legacy.mail.store.pop3.Pop3Message
import app.smallthings.email.legacy.mail.store.pop3.Pop3Store
import java.util.Date
import kotlinx.coroutines.runBlocking
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.legacy.logging.Log

private const val TAG = "Pop3Sync"

internal class Pop3Sync(
    private val accountName: String,
    private val backendStorage: BackendStorage,
    private val remoteStore: Pop3Store,
) {

    fun sync(folder: String, syncConfig: SyncConfig, listener: SyncListener) {
        Log.i(TAG, "Synchronizing folder %s:%s", accountName, folder)
        var remote: Pop3Folder? = null
        backendStorage.pollMailbox(folder, listener, release = { remote?.close() }) { backendFolder ->
            val localMessages = LocalSyncMessages(backendFolder, syncConfig)
            val remoteFolder = remoteStore.getFolder(folder).also { remote = it }
            remoteFolder.open()
            listener.syncAuthenticationSuccess()

            val messages = localMessages.headers(
                folder, remoteFolder.messageCount, listener,
                fetch = { start, end -> remoteFolder.getMessages(start, end, null) },
                probeEarlier = { start -> remoteFolder.areMoreMessagesAvailable(start) },
            )
            downloadMessages(syncConfig, remoteFolder, backendFolder, messages, listener)
        }
    }

    @Suppress("TooGenericExceptionCaught", "LongMethod")
    @Throws(MessagingException::class)
    private fun downloadMessages(
        syncConfig: SyncConfig,
        remoteFolder: Pop3Folder,
        backendFolder: BackendFolder,
        inputMessages: List<Pop3Message>,
        listener: SyncListener,
    ) {
        val started = System.currentTimeMillis()
        val folder = remoteFolder.serverId
        val maxSize = syncConfig.maximumAutoDownloadMessageSize
        val watermark = Date(backendFolder.getFolderExtraNumber(FolderDownloadPlan.POP_WATERMARK) ?: 0L)
        fun isOld(message: Pop3Message) = message.olderThan(watermark)

        val pending = ArrayList<Pop3Message>()
        var refreshCount = 0
        FolderDownloadPlan.pop3(inputMessages, backendFolder, pending::add, onRefresh = { refreshCount++ },
            onSave = { message, state ->
                val uid = message.uid
                runBlocking { backendFolder.saveMessage(message, state) }
                listener.syncNewMessage(folder, uid, isOld(message))
            },
        )
        val pass = PollBodies<Pop3Message>(
            folder, syncConfig, listener, pending.size + refreshCount, pop3 = true, isOld = ::isOld,
        )

        if (pending.isNotEmpty()) {
            val limit = backendFolder.visibleLimit
            val window = if (limit in 1 until pending.size) pending.subList(0, limit) else pending
            val profile = FetchProfile().apply { add(FetchProfile.Item.ENVELOPE) }
            remoteFolder.fetch(window, profile, MessageRetrievalListener { pass.envelope(it) }, maxSize)
            pending.clear()
        }
        if (pass.small.isNotEmpty()) {
            val profile = FetchProfile().apply { add(FetchProfile.Item.BODY) }
            remoteFolder.fetch(pass.small, profile, MessageRetrievalListener { message ->
                try {
                    runBlocking { backendFolder.saveMessage(message, MessageDownloadState.FULL) }
                    pass.saved(message, seen = message.isSet(Flag.SEEN))
                } catch (e: Exception) {
                    e.propagateInterruption()
                    Log.e(TAG, e, "SYNC: fetch small messages")
                }
            }, -1)
            pass.small.clear()
        }
        if (pass.large.isNotEmpty()) {
            val structure = FetchProfile().apply { add(FetchProfile.Item.STRUCTURE) }
            remoteFolder.fetch(pass.large, structure, null, maxSize)
            val sane = FetchProfile().apply { add(FetchProfile.Item.BODY_SANE) }
            for (message in pass.large) {
                remoteFolder.fetch(listOf(message), sane, null, maxSize)
                // RETR fallback can complete a response larger than the TOP limit.
                val state = pass.popState(message)
                runBlocking { backendFolder.saveMessage(message, state) }
                pass.saved(message, seen = Flag.SEEN in backendFolder.getMessageFlags(message.uid))
            }
        }

        FolderDownloadPlan.finishPop(backendFolder, started)
    }
}
