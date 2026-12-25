package app.smallthings.email.legacy.controller

import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.compat.legacy.message.controller.MessagingListener
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.legacy.backend.api.Backend
import app.smallthings.email.legacy.backend.api.SearchPage
import app.smallthings.email.legacy.mailstore.OutboxDeliveryStatus
import app.smallthings.email.legacy.mailstore.OutboxDraftMoveResult
import app.smallthings.email.legacy.mailstore.OutboxFilingResult
import java.util.concurrent.Future
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking

/**
 * A wrapper around [MessagingController] that takes care of loading the account by [AccountId] and
 * provides some convenience methods.
 */
@Suppress("TooManyFunctions")
class MessagingControllerWrapper(
    private val messagingController: MessagingController,
) {
    internal fun observeInboxSync(accounts: Set<AccountId>, folders: Set<Long>, displayed: InboxSyncStatus.Mailbox?) =
        messagingController.inboxSyncStatus.observe(accounts, folders, displayed)

    fun loadMoreMessages(accountId: AccountId, folderId: Long) {
        messagingController.loadMoreMessages(accountId, folderId)
    }

    fun loadSearchResults(
        accountId: AccountId,
        folderId: Long,
        page: SearchPage,
        listener: MessagingListener,
    ) {
        messagingController.loadSearchResults(accountId, folderId, page, listener)
    }

    fun clearNewMessages(accountId: AccountId) {
        messagingController.clearNewMessages(accountId)
    }

    fun searchRemoteMessages(
        accountId: AccountId,
        folderId: Long,
        query: String?,
        requiredFlags: Set<Flag>?,
        forbiddenFlags: Set<Flag>?,
        listener: MessagingListener,
    ): Future<*>? = messagingController.searchRemoteMessages(
        accountId,
        folderId,
        query,
        requiredFlags,
        forbiddenFlags,
        listener,
    )

    fun expunge(id: AccountId, folderId: Long) {
        messagingController.expunge(id, folderId)
    }

    fun sendPendingMessages(accountId: AccountId, listener: MessagingListener?) {
        messagingController.sendPendingMessages(accountId, listener)
    }

    fun setFlagForThreads(accountId: AccountId, threadIds: List<Long>, flag: Flag, newState: Boolean) {
        messagingController.setFlagForThreads(accountId, threadIds, flag, newState)
    }

    fun setFlag(accountId: AccountId, messageIds: List<Long>, flag: Flag, newState: Boolean) {
        messagingController.setFlag(accountId, messageIds, flag, newState)
    }

    fun isMoveCapable(accountId: AccountId): Boolean {
        return messagingController.isMoveCapable(accountId)
    }

    fun isCopyCapable(accountId: AccountId): Boolean {
        return messagingController.isCopyCapable(accountId)
    }

    fun moveMessagesInThread(
        id: AccountId,
        folderId: Long,
        messages: List<MessageReference>,
        destinationFolderId: Long,
    ) {
        messagingController.moveMessagesInThread(
            id,
            folderId,
            messages,
            destinationFolderId,
        )
    }

    fun moveMessages(
        id: AccountId,
        folderId: Long,
        messages: List<MessageReference>,
        destinationFolderId: Long,
    ) {
        messagingController.moveMessages(
            id,
            folderId,
            messages,
            destinationFolderId,
        )
    }

    fun copyMessagesInThread(
        id: AccountId,
        folderId: Long,
        messages: List<MessageReference>,
        destinationFolderId: Long,
    ) {
        messagingController.copyMessagesInThread(
            id,
            folderId,
            messages,
            destinationFolderId,
        )
    }

    fun copyMessages(
        id: AccountId,
        folderId: Long,
        messages: List<MessageReference>,
        destinationFolderId: Long,
    ) {
        messagingController.copyMessages(
            id,
            folderId,
            messages,
            destinationFolderId,
        )
    }

    fun moveToDraftsFolder(
        id: AccountId,
        folderId: Long,
        messages: List<MessageReference>,
        confirmUnconfirmed: Boolean = false,
        onResult: (OutboxDraftMoveResult) -> Unit = {},
    ) {
        messagingController.moveToDraftsFolder(id, folderId, messages, confirmUnconfirmed, onResult)
    }

    fun getOutboxDeliveryStatus(reference: MessageReference): OutboxDeliveryStatus? =
        messagingController.getOutboxDeliveryStatus(reference)

    fun retryAcceptedOutboxFiling(reference: MessageReference, onResult: (OutboxFilingResult) -> Unit) {
        messagingController.retryAcceptedOutboxFiling(reference, onResult)
    }

    fun emptySpam(id: AccountId, folderId: Long, folderServerId: String, mailboxScope: IncomingMailboxScope) {
        messagingController.emptySpam(id, folderId, folderServerId, mailboxScope, null)
    }

    fun emptyTrash(id: AccountId, folderId: Long, folderServerId: String, mailboxScope: IncomingMailboxScope) {
        messagingController.emptyTrash(id, folderId, folderServerId, mailboxScope, null)
    }

    fun checkMail(
        id: AccountId?,
        ignoreLastCheckedTime: Boolean,
        useManualWakeLock: Boolean,
        notify: Boolean,
        listener: MessagingListener?,
    ) {
        messagingController.checkMail(
            id,
            ignoreLastCheckedTime,
            useManualWakeLock,
            notify,
            listener,
        )
    }

    fun supportsExpunge(accountId: AccountId): Boolean {
        return messagingController.supportsExpunge(accountId)
    }

    fun isPushCapable(accountId: AccountId): Boolean {
        return messagingController.isPushCapable(accountId)
    }

    fun markAllMessagesRead(accountId: AccountId, folderId: Long) {
        messagingController.markAllMessagesRead(accountId, folderId)
    }

    fun checkAuthenticationProblem(accountId: AccountId) {
        messagingController.checkAuthenticationProblem(accountId)
    }

    fun isMoveCapable(message: MessageReference) = messagingController.isMoveCapable(message)
    fun isCopyCapable(message: MessageReference) = messagingController.isCopyCapable(message)

    fun deleteThreads(messages: List<MessageReference>) = messagingController.deleteThreads(messages)

    fun deleteMessages(messages: List<MessageReference>) = messagingController.deleteMessages(messages)
    fun archiveThreads(messages: List<MessageReference>) = messagingController.archiveThreads(messages)
    fun archiveMessages(messages: List<MessageReference>) = messagingController.archiveMessages(messages)
}

@Throws(MessagingException::class)
internal fun Backend.downloadCompleteMessageBlocking(
    ioDispatcher: CoroutineDispatcher,
    folderServerId: String,
    messageServerId: String,
) {
    runBlocking(ioDispatcher) {
        downloadCompleteMessage(folderServerId, messageServerId)
    }
}

/** Local Inbox presentation only. A work receipt never confers transport authority. */
internal class InboxSyncStatus {
    data class Mailbox(val accountId: AccountId, val folderId: Long)

    data class Frame(
        val sequence: Long = 0,
        val settled: Long = 0,
        val busy: Boolean = false,
        val folderBusy: Boolean = false,
        val completed: Int = 0,
        val total: Int = 0,
    )

    private val lock = Any()
    private var sequence = 0L
    private val active = mutableSetOf<Work>()
    private val observers = mutableSetOf<Observation>()

    inner class Work internal constructor(internal val mailbox: Mailbox) {
        internal var completed = 0
        internal var total = 0
        internal var updated = 0L
        private var closed = false

        fun start() = change(this) { !closed && active.add(this) }

        fun progress(completed: Int, total: Int) = change(this, numericOnly = true) {
            if (this !in active || (this.completed == completed && this.total == total)) {
                false
            } else {
                this.completed = completed
                this.total = total
                true
            }
        }

        fun finish() = change(this, terminal = true) {
            if (closed) {
                false
            } else {
                closed = true
                active.remove(this)
                true
            }
        }
    }

    inner class Observation internal constructor(
        private val accounts: Set<AccountId>,
        private val folders: Set<Long>,
        internal val displayed: Mailbox?,
    ) {
        internal var settled = 0L
        internal val changes = MutableStateFlow(Frame())
        val frames: StateFlow<Frame> get() = changes

        internal fun includes(mailbox: Mailbox): Boolean =
            mailbox.accountId in accounts && (folders.isEmpty() || mailbox.folderId in folders)

        fun close() {
            synchronized(lock) { observers.remove(this) }
        }
    }

    fun work(mailbox: Mailbox): Work = Work(mailbox)

    fun observe(accounts: Set<AccountId>, folders: Set<Long>, displayed: Mailbox?): Observation =
        synchronized(lock) {
            Observation(accounts.toSet(), folders.toSet(), displayed).also {
                it.changes.value = frame(it)
                observers.add(it)
            }
        }

    private fun frame(observer: Observation): Frame {
        var busy = false
        var selected: Work? = null
        for (work in active) {
            if (!observer.includes(work.mailbox)) continue
            busy = true
            if (work.mailbox == observer.displayed && (selected?.updated ?: -1) < work.updated) {
                selected = work
            }
        }
        return Frame(sequence, observer.settled, busy, selected != null, selected?.completed ?: 0, selected?.total ?: 0)
    }

    private inline fun change(
        work: Work,
        terminal: Boolean = false,
        numericOnly: Boolean = false,
        mutate: () -> Boolean,
    ) {
        val pending = synchronized(lock) {
            if (!mutate()) return
            sequence++
            work.updated = sequence
            if (observers.isEmpty()) return
            observers.mapNotNull { observer ->
                if (!observer.includes(work.mailbox) || (numericOnly && observer.displayed != work.mailbox)) {
                    return@mapNotNull null
                }
                if (terminal) observer.settled = sequence
                observer to frame(observer)
            }
        }
        // Publishing can wake a collector. Never do it under the registry lock.
        // A delayed worker also must never replace a newer retained frame.
        pending.forEach { (observer, next) ->
            observer.changes.update { previous -> if (next.sequence > previous.sequence) next else previous }
        }
    }
}

/** An incomplete widget publication is never used as the next frame's diff baseline. */
internal class InboxSyncPaint {
    private var applied: InboxSyncStatus.Frame? = null
    var ownerRevision: Long = 0
        private set

    fun resetOwner(): Long {
        applied = null
        return ++ownerRevision
    }

    fun begin(): InboxSyncStatus.Frame? = applied.also { applied = null }

    fun complete(frame: InboxSyncStatus.Frame) {
        applied = frame
    }
}
