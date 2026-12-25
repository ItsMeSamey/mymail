package app.smallthings.email.legacy.backend.imap

import app.smallthings.email.backend.MailBackend
import app.smallthings.email.backend.Receive
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.feature.mail.folder.api.FolderPathDelimiter
import app.smallthings.email.legacy.backend.api.Backend
import app.smallthings.email.legacy.backend.api.BackendPusher
import app.smallthings.email.legacy.backend.api.BackendPusherCallback
import app.smallthings.email.legacy.backend.api.BackendStorage
import app.smallthings.email.legacy.backend.api.FolderDownloadPlan
import app.smallthings.email.legacy.backend.api.ImapTransferJournal
import app.smallthings.email.legacy.backend.api.MailboxSearchResult
import app.smallthings.email.legacy.backend.api.SyncConfig
import app.smallthings.email.legacy.backend.api.SyncListener
import app.smallthings.email.legacy.logging.Log
import app.smallthings.email.legacy.mail.BodyFactory
import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mail.Part
import app.smallthings.email.legacy.mail.power.PowerManager
import app.smallthings.email.legacy.mail.store.imap.IdleRefreshManager
import app.smallthings.email.legacy.mail.store.imap.IdleRefreshTimer
import app.smallthings.email.legacy.mail.store.imap.ImapFolder
import app.smallthings.email.legacy.mail.store.imap.ImapStore
import app.smallthings.email.legacy.mail.store.imap.OpenMode
import app.smallthings.email.legacy.mail.transport.smtp.SmtpTransport
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/** Stable mail_backend::imap::fetch task numbers, not Android enum ordinals. */
internal object Selected {
    const val DOWNLOAD = 1
    const val SEARCH = 2
    const val FIND_DRAFT = 3
    const val PART = 4
    const val FIND = 5
    const val APPEND = 6
    const val DELETE_DRAFT = 7
    const val DELETE_ALL = 8
    const val FLAGS = 9
    const val MARK_ALL = 10
    const val EXPUNGE = 11
    const val DELETE = 12
}

// Keep one selection and one finally per operation, including failed opens.
// Transfer journals retain their separate two-mailbox acquisition order.
internal inline fun <T> ImapStore.selected(
    serverId: String, task: Int, expected: Long? = null, operation: ImapFolder.() -> T,
): T {
    val action = MailBackend.fetchStep(Receive.SELECT, task, if (expected != null) 1 else 0)
    val folder = getFolder(serverId)
    try {
        when (action) {
            1 -> folder.open(OpenMode.READ_ONLY)
            2 -> folder.open(OpenMode.READ_WRITE)
            3 -> {
                folder.open(OpenMode.READ_WRITE)
                folder.checkReplayUidValidity(expected)
            }
            else -> error("Invalid mailbox selection")
        }
        return folder.operation()
    } finally {
        folder.close()
    }
}

/** The monitor protects alarm ownership. Callbacks always run outside it. */
class BackendIdleRefreshManager(private val alarmManager: SystemAlarmManager) : IdleRefreshManager {
    private class Alarm(val time: Long)
    private val timers = ArrayList<Timer>()
    // The first two cells are Rust cadence state, followed by one deadline per callback.
    private var queue = LongArray(10)
    private var alarm: Alarm? = null

    @Synchronized
    override fun startTimer(timeout: Long, callback: () -> Unit): IdleRefreshTimer {
        require(timeout > 0)
        if (timers.size == queue.size - 2) queue = queue.copyOf(queue.size * 2)
        val minimum = queue[0]
        val sampledAt = queue[1]
        val next = plan(timeout)
        require(next > 0) { "Timeout must exceed one minute and fit elapsed time" }
        try {
            arm(next)
        } catch (failure: RuntimeException) {
            // The staged deadline is outside timers.size until Android accepts.
            queue[0] = minimum
            queue[1] = sampledAt
            throw failure
        }
        return Timer(callback).also { timers.add(it) }
    }

    private fun plan(op: Long) = MailBackend.idle(
        queue, timers.size, alarm?.time ?: 0L, if (op < 0) 0L else alarmManager.now(), op,
    )

    private fun arm(next: Long) {
        if ((alarm?.time ?: 0L) == next) return
        if (next == 0L) {
            alarm = null
            alarmManager.cancelAlarm()
        } else {
            val ticket = Alarm(next)
            alarmManager.setAlarm(next) { deliver(ticket) }
            alarm = ticket
        }
    }

    private fun rearm(next: Long) {
        try {
            arm(next)
        } catch (_: RuntimeException) {
            // Exact alarm access may change while pushing. Keep the old alarm, if
            // any, and outstanding timers for reset/next start. Never poll or fire
            // reconnects prematurely; already due callbacks must still run.
            Log.w("IdleRefresh", "Unable to rearm IMAP refresh")
        }
    }

    override fun resetTimers() = deliver(null)

    private fun deliver(ticket: Alarm?) {
        val batch = synchronized(this) {
            if (ticket != null && alarm !== ticket) return
            if (ticket == null) arm(0L) else alarm = null
            if (timers.isEmpty()) return
            val next = plan(0L)
            check(next >= 0)
            val due = ArrayList<Timer>()
            var read = 2
            var write = 2
            // Compact in registration order so an earlier callback can still
            // revoke a later one. Zero is the Rust dispatch marker.
            timers.removeAll { timer ->
                val deadline = queue[read++]
                if (deadline == 0L) due.add(timer) else {
                    queue[write++] = deadline
                    false
                }
            }
            rearm(next)
            due
        }
        // Earlier callbacks may cancel a later member of this same batch.
        for (timer in batch) timer.take()?.invoke()
    }

    private inner class Timer(action: () -> Unit) : IdleRefreshTimer {
        @Volatile private var callback: (() -> Unit)? = action
        override val isWaiting: Boolean get() = callback != null

        fun take() = synchronized(this@BackendIdleRefreshManager) {
            callback.also { callback = null }
        }

        override fun cancel() {
            synchronized(this@BackendIdleRefreshManager) {
                if (callback == null) return
                val index = timers.indexOf(this)
                if (index < 0) { callback = null; return } // Already in the dispatch batch.
                val next = plan(index.toLong().inv())
                check(next >= 0)
                callback = null
                timers.removeAt(index)
                rearm(next)
            }
        }
    }
}

internal class CommandSearch(private val imapStore: ImapStore) {

    fun searchWithGeneration(folderServerId: String, query: String, fullText: Boolean): MailboxSearchResult =
        search(folderServerId, query, null, null, fullText, strict = true)

    fun search(
        folderServerId: String,
        query: String?,
        requiredFlags: Set<Flag>?,
        forbiddenFlags: Set<Flag>?,
        performFullTextSearch: Boolean,
        strict: Boolean = false,
    ): MailboxSearchResult = imapStore.selected(folderServerId, Selected.SEARCH) {
        val matches = if (strict) searchStrict(requireNotNull(query), performFullTextSearch)
            else this.search(query, requiredFlags, forbiddenFlags, performFullTextSearch)
        MailboxSearchResult(FolderDownloadPlan.newestImapIdsFirst(matches), getUidValidity())
    }
}

class ImapBackend(
    private val accountName: String,
    backendStorage: BackendStorage,
    internal val imapStore: ImapStore,
    private val powerManager: PowerManager,
    private val idleRefreshManager: IdleRefreshManager,
    private val pushConfigProvider: ImapPushConfigProvider,
    private val smtpTransport: SmtpTransport,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : Backend {
    private val imapSync = ImapSync(accountName, backendStorage, imapStore)
    private val commandRefreshFolderList = CommandRefreshFolderList(backendStorage, imapStore)
    private val commandMoveOrCopyMessages = CommandMoveOrCopyMessages(imapStore)
    private val commandSearch = CommandSearch(imapStore)
    private val commandDownloadMessage = CommandDownloadMessage(backendStorage, imapStore)

    override val supportsFlags = true
    override val supportsExpunge = true
    override val supportsMove = true
    override val supportsCopy = true
    override val supportsUpload = true
    override val supportsTrashFolder = true
    override val supportsSearchByDate = true
    override val supportsFolderSubscriptions = true
    override val isPushCapable = true

    override fun refreshFolderList(): FolderPathDelimiter? {
        return commandRefreshFolderList.refreshFolderList()
    }

    override fun sync(folderServerId: String, syncConfig: SyncConfig, listener: SyncListener) =
        runBlocking(ioDispatcher) {
            imapSync.sync(folderServerId, syncConfig, listener)
        }

    override fun downloadMessage(syncConfig: SyncConfig, folderServerId: String, messageServerId: String) =
        runBlocking(ioDispatcher) {
            imapSync.downloadMessage(syncConfig, folderServerId, messageServerId)
        }

    override fun downloadSearchPage(page: app.smallthings.email.legacy.backend.api.SearchPage) = runBlocking(ioDispatcher) {
        commandDownloadMessage.downloadSearchPage(page)
    }

    override suspend fun downloadCompleteMessage(folderServerId: String, messageServerId: String) =
        withContext(ioDispatcher) {
            commandDownloadMessage.downloadCompleteMessage(folderServerId, messageServerId)
        }

    override suspend fun fetchBoundCompleteMessage(
        folderServerId: String, messageServerId: String, imapUidValidity: Long?, publish: (Message) -> Unit,
    ) = withContext(ioDispatcher) {
        commandDownloadMessage.downloadCompleteMessage(folderServerId, messageServerId, requireNotNull(imapUidValidity), publish)
    }

    override fun setFlag(folderServerId: String, messageServerIds: List<String>, flag: Flag, newState: Boolean) {
        applyFlags(folderServerId, messageServerIds, flag, newState)
    }

    override fun forUidValidity(uidValidity: Long, journal: ImapTransferJournal?): Backend = object : Backend by this {
        override fun setFlag(folderServerId: String, messageServerIds: List<String>, flag: Flag, newState: Boolean) =
            applyFlags(folderServerId, messageServerIds, flag, newState, uidValidity)

        override fun deleteMessages(folderServerId: String, messageServerIds: List<String>) =
            removeMessages(folderServerId, messageServerIds, uidValidity)

        override fun expunge(folderServerId: String) = expungeFolder(folderServerId, uidValidity)
        override fun markAllAsRead(folderServerId: String) = markFolderRead(folderServerId, uidValidity)

        override fun copyMessages(sourceFolderServerId: String, targetFolderServerId: String, messageServerIds: List<String>) =
            commandMoveOrCopyMessages.moveOrCopyMessages(sourceFolderServerId, targetFolderServerId, messageServerIds,
                isCopy = true, uidValidity = uidValidity, journal = journal)

        override fun moveMessages(sourceFolderServerId: String, targetFolderServerId: String, messageServerIds: List<String>) =
            commandMoveOrCopyMessages.moveOrCopyMessages(sourceFolderServerId, targetFolderServerId, messageServerIds,
                isCopy = false, uidValidity = uidValidity, journal = journal)

        override fun moveMessagesAndMarkAsRead(sourceFolderServerId: String, targetFolderServerId: String, messageServerIds: List<String>) =
            commandMoveOrCopyMessages.moveOrCopyMessages(sourceFolderServerId, targetFolderServerId, messageServerIds,
                isCopy = false, uidValidity = uidValidity, markRead = true, journal = journal)
    }

    private fun applyFlags(id: String, uids: List<String>, flag: Flag, state: Boolean, epoch: Long? = null) {
        if (uids.isEmpty()) return
        imapStore.selected(id, Selected.FLAGS, epoch) {
            setFlags(uids.map(this::getMessage), setOf(flag), state)
        }
    }

    private fun markFolderRead(id: String, epoch: Long? = null) =
        imapStore.selected(id, Selected.MARK_ALL, epoch) { setFlagsForAllMessages(setOf(Flag.SEEN), true) }

    private fun expungeFolder(id: String, epoch: Long? = null) {
        Log.d("CommandExpunge", "processPendingExpunge: started")
        imapStore.selected(id, Selected.EXPUNGE, epoch) {
            expunge()
            Log.d("CommandExpunge", "processPendingExpunge: complete")
        }
    }

    private fun removeMessages(id: String, uids: List<String>, epoch: Long? = null) =
        imapStore.selected(id, Selected.DELETE, epoch) { deleteMessages(uids.map(this::getMessage)) }

    override fun markAllAsRead(folderServerId: String) = markFolderRead(folderServerId)
    override fun expunge(folderServerId: String) = expungeFolder(folderServerId)

    override fun deleteDraftIfIdentityMatches(folderServerId: String, messageId: String, expectedUid: String) =
        imapStore.selected(folderServerId, Selected.DELETE_DRAFT) { deleteDraftIfIdentityMatches(messageId, expectedUid) }

    override fun deleteMessages(folderServerId: String, messageServerIds: List<String>) =
        removeMessages(folderServerId, messageServerIds)

    override fun deleteAllMessages(folderServerId: String) =
        imapStore.selected(folderServerId, Selected.DELETE_ALL) { deleteAllMessages() }

    override fun moveMessages(sourceFolderServerId: String, targetFolderServerId: String, messageServerIds: List<String>) =
        commandMoveOrCopyMessages.moveOrCopyMessages(sourceFolderServerId, targetFolderServerId, messageServerIds, isCopy = false)

    override fun moveMessagesAndMarkAsRead(
        sourceFolderServerId: String, targetFolderServerId: String, messageServerIds: List<String>,
    ): Map<String, String>? {
        val mapping = moveMessages(sourceFolderServerId, targetFolderServerId, messageServerIds)
        if (mapping != null) setFlag(targetFolderServerId, mapping.values.toList(), Flag.SEEN, true)
        return mapping
    }

    override fun copyMessages(sourceFolderServerId: String, targetFolderServerId: String, messageServerIds: List<String>) =
        commandMoveOrCopyMessages.moveOrCopyMessages(sourceFolderServerId, targetFolderServerId, messageServerIds, isCopy = true)

    override fun search(
        folderServerId: String,
        query: String?,
        requiredFlags: Set<Flag>?,
        forbiddenFlags: Set<Flag>?,
        performFullTextSearch: Boolean,
    ): MailboxSearchResult = commandSearch.search(folderServerId, query, requiredFlags, forbiddenFlags, performFullTextSearch)

    override fun searchWithGeneration(folderServerId: String, query: String, fullText: Boolean): MailboxSearchResult =
        commandSearch.searchWithGeneration(folderServerId, query, fullText)

    override fun fetchPart(folderServerId: String, messageServerId: String, part: Part, bodyFactory: BodyFactory) =
        imapStore.selected(folderServerId, Selected.PART) { fetchPart(getMessage(messageServerId), part, bodyFactory, -1) }

    override fun findDraftByMessageId(folderServerId: String, messageId: String) =
        imapStore.selected(folderServerId, Selected.FIND_DRAFT) { getUniqueUidFromMessageId(messageId) }

    override fun findByMessageId(folderServerId: String, messageId: String) =
        imapStore.selected(folderServerId, Selected.FIND) { getUidFromMessageId(messageId) }

    override fun uploadMessage(folderServerId: String, message: Message): String? =
        imapStore.selected(folderServerId, Selected.APPEND) {
            val localUid = message.uid
            appendMessages(listOf(message))?.get(localUid)
        }

    override fun sendMessage(message: Message) {
        smtpTransport.sendMessage(message)
    }

    override fun createPusher(callback: BackendPusherCallback): BackendPusher {
        return ImapBackendPusher(imapStore, powerManager, idleRefreshManager, pushConfigProvider, callback, accountName)
    }
}

interface ImapPushConfigProvider {
    val maxPushFoldersFlow: Flow<Int>
    val idleRefreshMinutesFlow: Flow<Int>
}

interface ImapPusherCallback {
    fun onPushEvent(folderServerId: String, lifetime: Job)
    fun onPushError(folderServerId: String, exception: Exception)
    fun onPushNotSupported()
}

class SimpleSyncListener : SyncListener {
    override fun syncStarted(folderServerId: String) = Unit
    override fun syncAuthenticationSuccess() = Unit
    override fun syncHeadersStarted(folderServerId: String) = Unit
    override fun syncHeadersProgress(folderServerId: String, completed: Int, total: Int) = Unit
    override fun syncHeadersFinished(folderServerId: String, totalMessagesInMailbox: Int, numNewMessages: Int) = Unit
    override fun syncProgress(folderServerId: String, completed: Int, total: Int) = Unit
    override fun syncNewMessage(folderServerId: String, messageServerId: String, isOldMessage: Boolean) = Unit
    override fun syncRemovedMessage(folderServerId: String, messageServerId: String) = Unit
    override fun syncFlagChanged(folderServerId: String, messageServerId: String) = Unit
    override fun syncFinished(folderServerId: String) = Unit
    override fun syncFailed(folderServerId: String, message: String, exception: Exception?) = Unit
    override fun folderStatusChanged(folderServerId: String) = Unit
}

interface SystemAlarmManager {
    /** Replace atomically: a scheduling failure must leave the previous arm intact. */
    fun setAlarm(triggerTime: Long, callback: () -> Unit)
    fun cancelAlarm()
    fun now(): Long
}
