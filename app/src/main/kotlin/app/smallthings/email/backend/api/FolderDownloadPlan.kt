package app.smallthings.email.legacy.backend.api

import app.smallthings.email.backend.MailNativeLibrary
import app.smallthings.email.core.common.exception.rootCauseMessage
import app.smallthings.email.legacy.logging.Log
import app.smallthings.email.legacy.mail.AuthenticationFailedException
import java.util.concurrent.CancellationException
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.core.common.mail.LocalDownloadFlags
import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mail.MessageDownloadState
import app.smallthings.email.legacy.mail.store.imap.ImapMessage
import app.smallthings.email.legacy.mail.store.pop3.Pop3Message

internal fun Exception.propagateInterruption() {
    if (this is InterruptedException) Thread.currentThread().interrupt()
    if (this is CancellationException || this is InterruptedException) throw this
}

/** One publication fence and one cleanup path for both inbound protocols. */
internal inline fun BackendStorage.pollMailbox(
    folder: String,
    listener: SyncListener,
    release: () -> Unit,
    receive: (BackendFolder) -> Unit,
) {
    var local: BackendFolder? = null
    var failure: Throwable? = null
    try {
        local = getFolder(folder)
        listener.syncStarted(folder)
        receive(local)
        listener.folderStatusChanged(folder)
        local.recordSync(System.currentTimeMillis(), null)
        listener.syncFinished(folder)
    } catch (e: AuthenticationFailedException) {
        failure = e
        listener.syncFailed(folder, "Authentication failure", e)
    } catch (e: Exception) {
        failure = e
        e.propagateInterruption()
        val detail = e.rootCauseMessage.orEmpty()
        try {
            local?.recordSync(System.currentTimeMillis(), detail)
        } catch (record: Exception) {
            record.propagateInterruption()
            Log.e("MailboxPoll", record, "Could not record folder status")
        }
        listener.syncFailed(folder, detail, e)
    } finally {
        try {
            release()
        } catch (e: Exception) {
            e.propagateInterruption()
            val primary = failure ?: throw e
            if (primary !== e) primary.addSuppressed(e)
        }
    }
}

/** Applies the portable planner's ordered actions to the protocol adapter's message objects. */
internal object FolderDownloadPlan {
    private const val REMOTE_DELETED = 8
    private const val REMOTE_PARTIAL = 16
    private const val REMOTE_FULL = 32

    private const val SKIP = 0
    private const val FETCH = 1
    private const val REFRESH_FLAGS = 2
    private const val SAVE_PARTIAL = 3
    private const val SAVE_FULL = 4

    private external fun actions(pop3: Boolean, rows: ByteArray)
    private external fun imapOrderV3(rows: LongArray, kind: Int, count: Int)
    private external fun windowV1(count: Int, configured: Int, defaultLimit: Int): Int
    private external fun pageV1(start: Int, unknown: Boolean, removed: Boolean): Int
    private external fun pollActionsV1(): ByteArray
    private external fun epochV1(known: Boolean, previous: Long, current: Long, count: Int): Int
    private external fun advancePopV1(previous: Long, oldest: Long, started: Long): Boolean

    const val HIGHEST_UID = "imapHighestKnownUid"
    const val POP_WATERMARK = "latestOldMessageSeenTime"

    fun bindEpoch(folder: BackendFolder, id: String, current: Long?, count: Int): Long {
        MailNativeLibrary.load()
        val previous = folder.getFolderExtraNumber(IMAP_UID_VALIDITY)
        val value = current ?: 0L
        when (epochV1(previous != null, previous ?: 0L, value, count)) {
            0 -> throw MessagingException("Server did not report a valid UIDVALIDITY")
            1 -> Unit
            2 -> folder.setFolderExtraNumber(IMAP_UID_VALIDITY, value)
            3 -> {
                // Publish the new generation last: a failed reset must be retried.
                folder.clearAllMessages()
                folder.setFolderExtraNumber(HIGHEST_UID, 0L)
                folder.setFolderExtraNumber(IMAP_UID_VALIDITY, value)
                return 0L
            }
            4 -> throw Exception("Message count $count for folder $id")
            else -> error("Unknown mailbox epoch action")
        }
        return folder.getFolderExtraNumber(HIGHEST_UID) ?: 0L
    }

    fun finishPop(folder: BackendFolder, started: Long) {
        val oldest = folder.getOldestMessageDate()?.time ?: return
        val previous = folder.getFolderExtraNumber(POP_WATERMARK) ?: 0L
        if (advancePopV1(previous, oldest, started)) folder.setFolderExtraNumber(POP_WATERMARK, oldest)
    }

    private val pollActions by lazy {
        MailNativeLibrary.load()
        pollActionsV1().also { check(it.size == 24) }
    }

    fun pollAction(row: Int, a: Boolean, b: Boolean, c: Boolean): Int {
        val index = row + (if (a) 1 else 0) + (if (b) 2 else 0) + (if (c) 4 else 0)
        return pollActions[index].toInt()
    }

    fun pollStart(count: Int, configured: Int, defaultLimit: Int): Int {
        MailNativeLibrary.load()
        return windowV1(count, configured, defaultLimit)
    }

    fun updatePage(folder: BackendFolder, start: Int, unknown: Boolean, removed: Boolean, probe: (Int) -> Boolean) {
        val more = when (pageV1(start, unknown, removed)) {
            0 -> return
            1 -> false
            2 -> probe(start)
            else -> error("Unknown mailbox page action")
        }
        folder.setMoreMessages(if (more) BackendFolder.MoreMessages.TRUE else BackendFolder.MoreMessages.FALSE)
    }

    // Saving an already retrieved POP body and notifying listeners can change the state of later
    // messages. Query each subsequent row at the original point and reuse the same native policy.
    private val popActions by lazy { policyTable(true) }
    private val imapActions by lazy { policyTable(false) }

    private fun policyTable(pop3: Boolean): ByteArray {
        MailNativeLibrary.load()
        return ByteArray(64) { it.toByte() }.also { actions(pop3, it) }
    }

    private fun remoteFacts(message: Message, pop3: Boolean): Int {
        if (message.isSet(Flag.DELETED)) return REMOTE_DELETED
        if (!pop3) return 0
        var facts = 0
        if (message.isSet(Flag.X_DOWNLOADED_PARTIAL)) facts = REMOTE_PARTIAL
        if (message.isSet(Flag.X_DOWNLOADED_FULL)) facts = facts or REMOTE_FULL
        return facts
    }

    fun imap(
        messages: List<ImapMessage>, folder: BackendFolder,
        onFetch: (ImapMessage) -> Unit, onRefresh: (ImapMessage) -> Unit,
    ) = classify(messages, folder, onFetch, onRefresh, null)

    fun pop3(
        messages: List<Pop3Message>, folder: BackendFolder,
        onFetch: (Pop3Message) -> Unit, onRefresh: (Pop3Message) -> Unit,
        onSave: (Pop3Message, MessageDownloadState) -> Unit,
    ) = classify(messages, folder, onFetch, onRefresh, onSave)

    private fun <M : Message> classify(
        messages: List<M>,
        folder: BackendFolder,
        onFetch: (M) -> Unit,
        onRefresh: (M) -> Unit,
        onSavePop3: ((M, MessageDownloadState) -> Unit)?,
    ) {
        if (messages.isEmpty()) return
        val pop3 = onSavePop3 != null
        val facts = ByteArray(messages.size) { remoteFacts(messages[it], pop3).toByte() }
        val immediateEffects = pop3 && facts.any { it.toInt() and (REMOTE_PARTIAL or REMOTE_FULL) != 0 }
        if (immediateEffects || messages.size == 1) {
            val table = if (pop3) popActions else imapActions
            for (message in messages) {
                val remote = remoteFacts(message, pop3)
                val local = when {
                    remote == REMOTE_DELETED -> null
                    !immediateEffects -> folder.getMessageFlagsOrNull(message.uid)
                    folder.isMessagePresent(message.uid) -> folder.getMessageFlags(message.uid)
                    else -> null
                }
                val stored = local?.let { LocalDownloadFlags.from(it).wire } ?: 0
                dispatch(table[remote or stored], message, onFetch, onRefresh, onSavePop3)
            }
            return
        }
        val readIds = ArrayList<String>(messages.size)
        for (i in messages.indices) {
            if (facts[i].toInt() != REMOTE_DELETED) readIds.add(messages[i].uid)
        }
        val local = if (readIds.isEmpty()) emptyArray() else folder.getDownloadFlags(readIds)
        var readIndex = 0
        for (i in messages.indices) {
            val remote = facts[i].toInt()
            if (remote != REMOTE_DELETED) {
                facts[i] = (remote or (local[readIndex++]?.wire ?: 0)).toByte()
            }
        }
        MailNativeLibrary.load()
        actions(pop3, facts)
        for (i in messages.indices) dispatch(facts[i], messages[i], onFetch, onRefresh, onSavePop3)
    }

    private fun <M : Message> dispatch(
        action: Byte, message: M, onFetch: (M) -> Unit, onRefresh: (M) -> Unit,
        onSavePop3: ((M, MessageDownloadState) -> Unit)?,
    ) {
        when (action.toInt()) {
            SKIP -> Unit
            FETCH -> onFetch(message)
            REFRESH_FLAGS -> onRefresh(message)
            SAVE_PARTIAL -> checkNotNull(onSavePop3)(message, MessageDownloadState.PARTIAL)
            SAVE_FULL -> checkNotNull(onSavePop3)(message, MessageDownloadState.FULL)
            else -> error("Invalid folder download action")
        }
    }

    private external fun flagPageV2(rows: LongArray, generation: Long, mask: Int, delete: Boolean): Int

    fun planFlags(rows: LongArray, generation: Long, mask: Int, delete: Boolean): Boolean {
        MailNativeLibrary.load()
        return when (flagPageV2(rows, generation, mask, delete)) {
            0 -> false
            1 -> true
            else -> throw MessagingException("Flag mailbox changed")
        }
    }

    fun refreshFlags(
        folder: BackendFolder, serverId: String, config: SyncConfig, generation: Long?, messages: List<ImapMessage>,
        publish: (String, Boolean) -> Unit,
    ) {
        if (generation == null) throw MessagingException("Missing flag mailbox generation")
        val mask = PollFlags.bits(config.syncFlags::contains)
        val unique = HashSet<String>()
        var start = 0
        while (start < messages.size) {
            unique.clear()
            var end = start
            // A repeated UID reads its predecessor's committed state in the next page.
            while (end < messages.size && end - start < PollFlags.LIMIT && unique.add(messages[end].uid)) end++
            val ids = Array<String>(end - start) { messages[start + it].uid }
            val remote = ByteArray(ids.size) { PollFlags.bits(messages[start + it]::isSet).toByte() }
            val page = PollFlags(serverId, generation, ids, remote, mask, config.syncRemoteDeletions)
            folder.applyPollFlags(page)
            for (index in ids.indices) publish(ids[index], page.changed[index])
            start = end
        }
    }

    fun newestImapFirst(
        messages: List<ImapMessage>, limit: Int = 0, newestFirst: Boolean = false,
    ): List<ImapMessage> = newestImapFirst(messages, limit, newestFirst) { it.uid?.toLongOrNull() }

    fun newestImapIdsFirst(uids: List<String>): List<String> =
        if (uids is OrderedSearchIds) uids
        else newestImapFirst(uids, limit = 0, newestFirst = false) { it.toLongOrNull() }

    /** Owns the populated prefix. Materialize decimal strings only when a caller reads an ID. */
    private class OrderedSearchIds(private val rows: LongArray, override val size: Int) : AbstractList<String>(), RandomAccess {
        override fun get(index: Int): String {
            if (index !in 0 until size) throw IndexOutOfBoundsException()
            return rows[index].toString()
        }
    }

    fun orderSearch(rows: LongArray, count: Int): List<String> {
        if (count > 1) {
            MailNativeLibrary.load()
            imapOrderV3(rows, 2, count)
        }
        return OrderedSearchIds(rows, count)
    }

    private fun <T> newestImapFirst(
        rows: List<T>, limit: Int, newestFirst: Boolean, uidOf: (T) -> Long?,
    ): List<T> {
        val count = if (limit > 0) minOf(limit, rows.size) else rows.size
        // RealImapFolder already emits newest first. Filtering the input retains that order.
        if (newestFirst || rows.size < 2) return if (count == rows.size) rows else rows.subList(0, count)
        // A folder search can already have been ordered by this planner. Check one UID per
        // row before allocating a native buffer, retaining the original order for equal UIDs.
        var previousUid = 0xffff_ffffL
        val alreadyOrdered = rows.all { row ->
            val uid = uidOf(row) ?: return@all false
            if (uid !in 1..previousUid) return@all false
            previousUid = uid
            true
        }
        if (alreadyOrdered) return if (count == rows.size) rows else rows.subList(0, count)

        MailNativeLibrary.load()
        val packed = LongArray(rows.size)
        for (i in rows.indices) {
            val uid = uidOf(rows[i])
            if (uid == null || uid !in 1..0xffff_ffffL) {
                // Keep the platform's signed/Unicode number parser. Use a separate presence bit
                // in the ordinal: no Long value can be reserved as a missing UID.
                val wide = LongArray(Math.multiplyExact(rows.size, 2))
                for (j in rows.indices) {
                    val value = uidOf(rows[j])
                    wide[2 * j] = value ?: 0L
                    wide[2 * j + 1] = if (value == null) Long.MIN_VALUE or j.toLong() else j.toLong()
                }
                imapOrderV3(wide, 1, wide.size)
                return List(count) { rows[wide[2 * it + 1].toInt()] }
            }
            packed[i] = (uid shl 32) or i.toLong()
        }
        imapOrderV3(packed, 0, packed.size)
        return List(count) { rows[packed[it].toInt()] }
    }
}
